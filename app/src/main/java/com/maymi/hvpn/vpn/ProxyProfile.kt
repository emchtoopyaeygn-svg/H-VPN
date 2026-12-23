package com.maymi.hvpn.vpn

import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import java.nio.charset.StandardCharsets

/**
 * Converts common share-link formats into a sing-box profile.
 * This validates and prepares profiles; it does not itself start libbox.
 */
data class ProxyProfile(
    val name: String,
    val protocol: String,
    val server: String,
    val port: Int,
    val singBoxConfig: String
) {
    companion object {
        fun parse(rawInput: String): ProxyProfile {
            val raw = rawInput.trim()
            require(raw.isNotEmpty()) { "Paste a VLESS or VMess link first." }
            return when {
                raw.startsWith("vless://", ignoreCase = true) -> parseVless(raw)
                raw.startsWith("vmess://", ignoreCase = true) -> parseVmess(raw)
                else -> throw IllegalArgumentException("Only vless:// and vmess:// links are supported here.")
            }
        }

        private fun parseVless(raw: String): ProxyProfile {
            val uri = Uri.parse(raw)
            val uuid = uri.userInfo?.substringBefore(':')
                ?: throw IllegalArgumentException("VLESS link has no UUID.")
            val server = uri.host ?: throw IllegalArgumentException("VLESS link has no server address.")
            val port = uri.port.takeIf { it in 1..65535 }
                ?: throw IllegalArgumentException("VLESS link has an invalid port.")
            val security = uri.getQueryParameter("security") ?: "none"
            val network = uri.getQueryParameter("type")
                ?: uri.getQueryParameter("network") ?: "tcp"
            require(network == "tcp" || network == "ws") {
                "This build currently supports VLESS TCP and WebSocket transports only."
            }
            require(security == "none" || security == "tls" || security == "reality") {
                "Unsupported VLESS security mode: $security"
            }
            val name = uri.encodedFragment?.let { Uri.decode(it) }?.takeIf { it.isNotBlank() } ?: server

            val outbound = JSONObject()
                .put("type", "vless")
                .put("tag", "proxy")
                .put("server", server)
                .put("server_port", port)
                .put("uuid", uuid)

            uri.getQueryParameter("flow")?.takeIf { it.isNotBlank() }?.let {
                outbound.put("flow", it)
            }

            if (security != "none") {
                val tls = JSONObject()
                    .put("enabled", true)
                    .put("server_name", uri.getQueryParameter("sni") ?: uri.getQueryParameter("host") ?: server)
                uri.getQueryParameter("fp")?.takeIf { it.isNotBlank() }?.let {
                    tls.put("utls", JSONObject().put("enabled", true).put("fingerprint", it))
                }
                if (security == "reality") {
                    val publicKey = uri.getQueryParameter("pbk")
                        ?: uri.getQueryParameter("publicKey")
                        ?: throw IllegalArgumentException("Reality link is missing pbk/publicKey.")
                    val shortId = uri.getQueryParameter("sid") ?: uri.getQueryParameter("shortId") ?: ""
                    tls.put("reality", JSONObject().put("enabled", true)
                        .put("public_key", publicKey).put("short_id", shortId))
                }
                outbound.put("tls", tls)
            }

            if (network == "ws") {
                val headers = JSONObject()
                uri.getQueryParameter("host")?.takeIf { it.isNotBlank() }?.let { headers.put("Host", it) }
                val transport = JSONObject().put("type", "ws")
                    .put("path", uri.getQueryParameter("path") ?: "/")
                if (headers.length() > 0) transport.put("headers", headers)
                outbound.put("transport", transport)
            }
            return ProxyProfile(name, "VLESS", server, port, baseConfig(outbound))
        }

        private fun parseVmess(raw: String): ProxyProfile {
            val encoded = raw.substringAfter("://").trim()
            val decoded = decodeBase64(encoded)
            val source = JSONObject(decoded)
            val server = source.optString("add").takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("VMess link has no server address.")
            val port = source.optString("port").toIntOrNull()
                ?.takeIf { it in 1..65535 }
                ?: throw IllegalArgumentException("VMess link has an invalid port.")
            val uuid = source.optString("id").takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("VMess link has no UUID.")
            val name = source.optString("ps").takeIf { it.isNotBlank() } ?: server
            val network = source.optString("net", "tcp")
            require(network == "tcp" || network == "ws") {
                "This build currently supports VMess TCP and WebSocket transports only."
            }
            val outbound = JSONObject()
                .put("type", "vmess")
                .put("tag", "proxy")
                .put("server", server)
                .put("server_port", port)
                .put("uuid", uuid)
                .put("security", source.optString("scy").ifBlank { "auto" })
                .put("alter_id", source.optInt("aid", 0))

            if (source.optString("tls").equals("tls", true)) {
                val tls = JSONObject().put("enabled", true)
                val sni = source.optString("sni").ifBlank { source.optString("host") }
                if (sni.isNotBlank()) tls.put("server_name", sni)
                outbound.put("tls", tls)
            }
            if (network == "ws") {
                val headers = JSONObject()
                source.optString("host").takeIf { it.isNotBlank() }?.let { headers.put("Host", it) }
                val transport = JSONObject().put("type", "ws")
                    .put("path", source.optString("path", "/").ifBlank { "/" })
                if (headers.length() > 0) transport.put("headers", headers)
                outbound.put("transport", transport)
            }
            return ProxyProfile(name, "VMess", server, port, baseConfig(outbound))
        }

        private fun baseConfig(outbound: JSONObject): String {
            val inbound = JSONObject()
                .put("type", "tun")
                .put("tag", "tun-in")
                .put("interface_name", "tun0")
                .put("address", org.json.JSONArray()
                    .put("172.19.0.1/30")
                    .put("fdfe:dcba:9876::1/126"))
                .put("auto_route", true)
                .put("strict_route", true)
                .put("stack", "system")
            return JSONObject()
                .put("log", JSONObject().put("level", "warn"))
                .put("inbounds", org.json.JSONArray().put(inbound))
                .put("outbounds", org.json.JSONArray()
                    .put(outbound)
                    .put(JSONObject().put("type", "direct").put("tag", "direct")))
                .put("route", JSONObject().put("auto_detect_interface", true).put("final", "proxy"))
                .toString(2)
        }

        private fun decodeBase64(value: String): String {
            val normalized = value.replace("\\s".toRegex(), "")
            val bytes = try {
                Base64.decode(normalized, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            } catch (_: IllegalArgumentException) {
                Base64.decode(normalized, Base64.DEFAULT)
            }
            return String(bytes, StandardCharsets.UTF_8)
        }
    }
}
