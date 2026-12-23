package com.maymi.hvpn.vpn

import android.util.Base64
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * Backwards-compatible profile model used by the existing import UI.
 * Also accepts EDtunnel VLESS subscription URLs, whose response is Base64
 * encoded newline-separated share links.
 */
data class ProxyProfile(
    val name: String,
    val protocol: String,
    val server: String,
    val port: Int,
    val singBoxConfig: String
) {
    companion object {
        @JvmStatic
        fun parse(rawInput: String): ProxyProfile {
            val parsed = SingBoxConfigGenerator.parse(rawInput)
            return ProxyProfile(
                name = parsed.name,
                protocol = parsed.protocol,
                server = parsed.server,
                port = parsed.port,
                singBoxConfig = parsed.configJson
            )
        }

        /** Fetch and select a compatible VLESS/VMess entry from an HTTPS subscription. */
        @JvmStatic
        fun parseInput(rawInput: String): ProxyProfile {
            val input = rawInput.trim()
            require(input.isNotEmpty()) { "Paste a proxy link or subscription URL." }
            if (!input.startsWith("https://", ignoreCase = true)) return parse(input)
            return parse(selectSubscriptionLink(fetchSubscription(input)))
        }

        private fun fetchSubscription(address: String): String {
            val uri = URI(address)
            require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank()) {
                "Subscription must use a valid HTTPS URL."
            }
            require(uri.path.orEmpty().contains("/sub/")) {
                "Use the EDtunnel subscription URL ending in /sub/UUID."
            }
            val connection = (URL(address).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15000
                readTimeout = 20000
                instanceFollowRedirects = false
                setRequestProperty("Accept", "text/plain")
                setRequestProperty("User-Agent", "H-VPN-Android")
            }
            try {
                val code = connection.responseCode
                require(code in 200..299) { "Subscription server returned HTTP $code." }
                val bytes = connection.inputStream.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= 1_048_576) { "Subscription is too large (maximum 1 MB)." }
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
                val body = String(bytes, StandardCharsets.UTF_8).trim()
                require(body.isNotEmpty()) { "Subscription response is empty." }
                val decoded = runCatching {
                    String(Base64.decode(body, Base64.DEFAULT), StandardCharsets.UTF_8)
                }.getOrNull()
                return decoded?.takeIf { it.contains("vless://") || it.contains("vmess://") } ?: body
            } finally {
                connection.disconnect()
            }
        }

        private fun selectSubscriptionLink(content: String): String {
            val links = content.lineSequence()
                .map { it.trim() }
                .filter { it.startsWith("vless://", true) || it.startsWith("vmess://", true) }
                .toList()
            require(links.isNotEmpty()) {
                "No VLESS or VMess links were found in this subscription. Trojan-only subscriptions are not supported."
            }

            // EDtunnel lists many alternate IP/port entries. Prefer its normal
            // TLS + WebSocket endpoint on port 443 before trying alternate IPs.
            return links.firstOrNull { link ->
                runCatching {
                    val uri = URI(link)
                    val params = uri.rawQuery.orEmpty().split('&')
                        .mapNotNull { part ->
                            val key = part.substringBefore('=')
                            val value = part.substringAfter('=', "")
                            key to value
                        }.toMap()
                    link.startsWith("vless://", true) &&
                        uri.port == 443 &&
                        params["security"].equals("tls", true) &&
                        params["type"].equals("ws", true)
                }.getOrDefault(false)
            } ?: links.firstOrNull { it.startsWith("vless://", true) } ?: links.first()
        }
    }
}
