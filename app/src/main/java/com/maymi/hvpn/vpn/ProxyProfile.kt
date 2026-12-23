package com.maymi.hvpn.vpn

/**
 * Backwards-compatible profile model used by the existing import UI.
 * Parsing and JSON generation are centralized in SingBoxConfigGenerator.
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
    }
}
