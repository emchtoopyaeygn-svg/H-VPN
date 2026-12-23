package com.maymi.hvpn.vpn

import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Parses VLESS / VMess share links and creates a sing-box 1.14.x compatible
 * client configuration. The DNS server is DoH and is dialed through "proxy";
 * DNS packets from applications are hijacked into sing-box's DNS module.
 *
 * This class only generates configuration. It does not start libbox or create
 * the Android TUN descriptor.
 */
object SingBoxConfigGenerator {
    data class ParsedProfile(
        val name: String,
        val protocol: String,
        val server: String,
        val port: Int,
        val configJson: String,
        val isSocialBoostOnly: Boolean
    )

    @JvmStatic
    @JvmOverloads
    fun generate(
        rawLink: String,
        mtu: Int = 1500,
        isSocialBoostOnly: Boolean = false
    ): String = parse(rawLink, mtu, isSocialBoostOnly).configJson

    /**
     * Replaces only the proxy outbound's dial address with a scanned literal IP.
     * The original tls.server_name and transport.headers.Host values are preserved,
     * so TLS certificate validation/SNI and WebSocket virtual-host routing keep
     * using the profile's original domain.
     */
    @JvmStatic
    fun withCleanIp(configJson: String, cleanIp: String): String {
        val ip = cleanIp.trim().removePrefix("[").removeSuffix("]")
        require(
            ip.matches(Regex("^[0-9.]+$")) || ip.matches(Regex("^[0-9a-fA-F:.%]+$"))
        ) { "Clean IP must be an IPv4 or IPv6 literal." }
        val address = try { java.net.InetAddress.getByName(ip) } catch (e: Exception) {
            throw IllegalArgumentException("Invalid clean IP address.", e)
        }
        require(
            (ip.contains(':') && address.address.size == 16) ||
                (!ip.contains(':') && address.address.size == 4 &&
                    ip.split('.').size == 4 &&
                    ip.split('.').all { it.toIntOrNull()?.let { n -> n in 0..255 } == true })
        ) { "Clean IP must be an IPv4 or IPv6 literal." }

        val root = JSONObject(configJson)
        val outbounds = root.optJSONArray("outbounds")
            ?: throw IllegalArgumentException("Sing-box config has no outbounds array.")
        var found = false
        for (index in 0 until outbounds.length()) {
            val outbound = outbounds.optJSONObject(index) ?: continue
            if (outbound.optString("tag") == "proxy") {
                outbound.put("server", address.hostAddress.substringBefore('%'))
                found = true
                break
            }
        }
        require(found) { "Sing-box config has no outbound tagged 'proxy'." }
        return root.toString(2)
    }

    @JvmStatic
    @JvmOverloads
    fun parse(
        rawLink: String,
        mtu: Int = 1500,
        isSocialBoostOnly: Boolean = false
    ): ParsedProfile {
        require(mtu in 1280..9000) { "MTU must be between 1280 and 9000." }
        val raw = rawLink.trim()
        require(raw.isNotEmpty()) { "Paste a VLESS or VMess link first." }
        val parsed = when {
            raw.startsWith("vless://", true) -> parseVless(raw)
            raw.startsWith("vmess://", true) -> parseVmess(raw)
            else -> throw IllegalArgumentException("Only vless:// and vmess:// links are supported.")
        }
        return ParsedProfile(
            name = parsed.name,
            protocol = parsed.protocol,
            server = parsed.server,
            port = parsed.port,
            configJson = buildConfig(parsed.outbound, mtu),
            isSocialBoostOnly = isSocialBoostOnly
        )
    }

    private data class OutboundProfile(
        val name: String,
        val protocol: String,
        val server: String,
        val port: Int,
        val outbound: JSONObject
    )

    private fun parseVless(raw: String): OutboundProfile {
        val uri = URI(raw)
        val userInfo = uri.rawUserInfo?.let(::decodeComponent)
            ?: throw IllegalArgumentException("VLESS link has no UUID.")
        val uuid = userInfo.substringBefore(':').trim()
        requireUuid(uuid, "VLESS")
        val server = uri.host?.trim()?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("VLESS link has no valid server host.")
        val port = uri.port.takeIf { it in 1..65535 }
            ?: throw IllegalArgumentException("VLESS link has an invalid port.")
        val query = parseQuery(uri.rawQuery)
        val security = query["security"].orEmpty().ifBlank { "none" }.lowercase()
        require(security in setOf("none", "tls", "reality")) {
            "Unsupported VLESS security mode: $security"
        }
        val network = (query["type"] ?: query["network"] ?: "tcp").lowercase()
        require(network in setOf("tcp", "ws", "grpc")) {
            "Unsupported VLESS transport: $network (supported: tcp, ws, grpc)."
        }
        require(security != "reality" || network == "tcp" || network == "grpc" || network == "ws") {
            "Unsupported Reality transport."
        }

        val outbound = JSONObject()
            .put("type", "vless")
            .put("tag", "proxy")
            .put("server", server)
            .put("server_port", port)
            .put("uuid", uuid)
            .put("domain_resolver", "cloudflare-doh")

        query["flow"]?.takeIf { it.isNotBlank() }?.let { outbound.put("flow", it) }

        if (security == "tls" || security == "reality") {
            val serverName = (query["sni"] ?: query["host"] ?: server).trim()
            val tls = JSONObject()
                .put("enabled", true)
                .put("server_name", serverName)
            query["alpn"]?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)
                ?.takeIf { it.isNotEmpty() }?.let { tls.put("alpn", JSONArray(it)) }
            query["fp"]?.takeIf { it.isNotBlank() }?.let {
                tls.put("utls", JSONObject().put("enabled", true).put("fingerprint", it))
            }
            if (security == "reality") {
                val publicKey = (query["pbk"] ?: query["publicKey"])?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Reality link is missing pbk/publicKey.")
                val shortId = query["sid"] ?: query["shortId"] ?: ""
                tls.put("reality", JSONObject()
                    .put("enabled", true)
                    .put("public_key", publicKey)
                    .put("short_id", shortId))
            }
            outbound.put("tls", tls)
        }

        when (network) {
            "ws" -> {
                val transport = JSONObject()
                    .put("type", "ws")
                    .put("path", query["path"]?.takeIf { it.isNotBlank() } ?: "/")
                val host = query["host"]?.takeIf { it.isNotBlank() }
                if (host != null) transport.put("headers", JSONObject().put("Host", host))
                outbound.put("transport", transport)
            }
            "grpc" -> {
                val serviceName = (query["serviceName"] ?: query["service_name"]
                    ?: query["path"]?.trim('/')).orEmpty()
                val transport = JSONObject().put("type", "grpc")
                if (serviceName.isNotBlank()) transport.put("service_name", serviceName)
                outbound.put("transport", transport)
            }
        }

        val name = uri.rawFragment?.let(::decodeComponent)?.takeIf { it.isNotBlank() } ?: server
        return OutboundProfile(name, "VLESS", server, port, outbound)
    }

    private fun parseVmess(raw: String): OutboundProfile {
        val encoded = raw.substringAfter("://").substringBefore('#').trim()
        require(encoded.isNotBlank()) { "VMess link has no encoded payload." }
        val jsonText = decodeBase64(encoded)
        val source = try { JSONObject(jsonText) } catch (e: Exception) {
            throw IllegalArgumentException("VMess payload is not valid JSON.", e)
        }
        val server = source.optString("add").trim()
            .takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("VMess link has no server.")
        val port = source.optString("port").toIntOrNull()
            ?.takeIf { it in 1..65535 } ?: throw IllegalArgumentException("VMess link has an invalid port.")
        val uuid = source.optString("id").trim()
            .takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("VMess link has no UUID.")
        requireUuid(uuid, "VMess")
        val network = source.optString("net", "tcp").lowercase().ifBlank { "tcp" }
        require(network in setOf("tcp", "ws", "grpc")) {
            "Unsupported VMess transport: $network (supported: tcp, ws, grpc)."
        }

        val outbound = JSONObject()
            .put("type", "vmess")
            .put("tag", "proxy")
            .put("server", server)
            .put("server_port", port)
            .put("uuid", uuid)
            .put("security", source.optString("scy").ifBlank { "auto" })
            .put("alter_id", source.optInt("aid", 0))
            .put("domain_resolver", "cloudflare-doh")

        val tlsEnabled = source.optString("tls").equals("tls", true) ||
            source.optString("tls").equals("true", true)
        if (tlsEnabled) {
            val tls = JSONObject().put("enabled", true)
            val sni = source.optString("sni").ifBlank { source.optString("host") }
            if (sni.isNotBlank()) tls.put("server_name", sni)
            val fingerprint = source.optString("fp")
            if (fingerprint.isNotBlank()) {
                tls.put("utls", JSONObject().put("enabled", true).put("fingerprint", fingerprint))
            }
            outbound.put("tls", tls)
        }

        when (network) {
            "ws" -> {
                val transport = JSONObject()
                    .put("type", "ws")
                    .put("path", source.optString("path").ifBlank { "/" })
                val host = source.optString("host")
                if (host.isNotBlank()) transport.put("headers", JSONObject().put("Host", host))
                outbound.put("transport", transport)
            }
            "grpc" -> {
                val serviceName = source.optString("path").trim('/')
                val transport = JSONObject().put("type", "grpc")
                if (serviceName.isNotBlank()) transport.put("service_name", serviceName)
                outbound.put("transport", transport)
            }
        }

        val name = source.optString("ps").takeIf { it.isNotBlank() } ?: server
        return OutboundProfile(name, "VMess", server, port, outbound)
    }

    private fun buildConfig(proxy: JSONObject, mtu: Int): String {
        val dns = JSONObject()
            .put("servers", JSONArray()
                .put(JSONObject()
                    .put("type", "https")
                    .put("tag", "cloudflare-doh")
                    .put("server", "1.1.1.1")
                    .put("server_port", 443)
                    .put("path", "/dns-query")
                    .put("tls", JSONObject()
                        .put("enabled", true)
                        .put("server_name", "cloudflare-dns.com"))
                    .put("detour", "direct"))
                .put(JSONObject()
                    .put("type", "https")
                    .put("tag", "google-doh")
                    .put("server", "8.8.8.8")
                    .put("server_port", 443)
                    .put("path", "/dns-query")
                    .put("tls", JSONObject()
                        .put("enabled", true)
                        .put("server_name", "dns.google"))
                    .put("detour", "direct")))
            .put("rules", JSONArray()
                .put(JSONObject().put("action", "route").put("server", "cloudflare-doh")))
            .put("final", "cloudflare-doh")

        val tun = JSONObject()
            .put("type", "tun")
            .put("tag", "tun-in")
            .put("interface_name", "tun0")
            .put("address", JSONArray()
                .put("172.19.0.1/30")
                .put("fdfe:dcba:9876::1/126"))
            .put("mtu", mtu)
            .put("auto_route", true)
            .put("strict_route", true)
            .put("stack", "system")
            .put("sniff", true)

        val outbounds = JSONArray()
            .put(proxy)
            .put(JSONObject().put("type", "direct").put("tag", "direct"))
            .put(JSONObject().put("type", "block").put("tag", "block"))
            .put(JSONObject().put("type", "dns").put("tag", "dns-out"))

        val route = JSONObject()
            .put("rules", JSONArray()
                .put(JSONObject().put("action", "sniff"))
                .put(JSONObject().put("protocol", "dns").put("action", "hijack-dns")))
            .put("auto_detect_interface", true)
            .put("final", "proxy")

        return JSONObject()
            .put("log", JSONObject().put("level", "info"))
            .put("dns", dns)
            .put("inbounds", JSONArray().put(tun))
            .put("outbounds", outbounds)
            .put("route", route)
            .toString(2)
    }

    private fun requireUuid(value: String, protocol: String) {
        val uuidPattern = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
        require(uuidPattern.matches(value)) { "$protocol link has an invalid UUID." }
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        return rawQuery.split('&').mapNotNull { part ->
            if (part.isEmpty()) return@mapNotNull null
            val key = part.substringBefore('=')
            val value = part.substringAfter('=', "")
            decodeComponent(key) to decodeComponent(value)
        }.toMap()
    }

    private fun decodeComponent(value: String): String =
        URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8.name())

    private fun decodeBase64(value: String): String {
        val normalized = value.replace("\\s".toRegex(), "")
        val bytes = try {
            Base64.decode(normalized, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        } catch (_: IllegalArgumentException) {
            try {
                Base64.decode(normalized, Base64.DEFAULT)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("VMess payload is not valid Base64.", e)
            }
        }
        return String(bytes, StandardCharsets.UTF_8)
    }
}
