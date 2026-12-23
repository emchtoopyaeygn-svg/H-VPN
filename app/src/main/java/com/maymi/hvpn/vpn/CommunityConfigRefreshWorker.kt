package com.maymi.hvpn.vpn

import android.content.Context
import android.util.Base64
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Refreshes public VLESS/VMess community feeds over HTTPS.
 * Profiles are syntax-checked and cached; they are NOT trusted, connected, or guaranteed
 * to remain active. The app must not treat a feed refresh as proof of server availability.
 */
class CommunityConfigRefreshWorker(
    context: Context,
    params: WorkerParameters
) : Worker(context, params) {

    override fun doWork(): Result {
        val collected = LinkedHashMap<String, ProxyProfile>()
        var fetchedAnyFeed = false

        for (feed in FEEDS) {
            try {
                val body = download(feed)
                fetchedAnyFeed = true
                val candidates = decodeSubscription(body)
                for (candidate in candidates) {
                    try {
                        val profile = ProxyProfile.parse(candidate)
                        val key = "${profile.protocol}|${profile.server.lowercase()}|${profile.port}"
                        if (!collected.containsKey(key)) collected[key] = profile
                    } catch (_: Exception) {
                        // Ignore unsupported or malformed entries from public feeds.
                    }
                    if (collected.size >= MAX_PROFILES) break
                }
            } catch (_: Exception) {
                // Continue to the fallback feed; WorkManager retries if all feeds fail.
            }
            if (collected.size >= MAX_PROFILES) break
        }

        if (!fetchedAnyFeed || collected.isEmpty()) {
            return Result.retry()
        }

        val array = JSONArray()
        collected.values.forEach { profile ->
            array.put(JSONObject()
                .put("name", profile.name)
                .put("protocol", profile.protocol)
                .put("server", profile.server)
                .put("port", profile.port)
                .put("sing_box_config", profile.singBoxConfig))
        }

        applicationContext.getSharedPreferences("hvpn", Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PROFILES, array.toString())
            .putInt(KEY_COUNT, collected.size)
            .putLong(KEY_UPDATED_AT, System.currentTimeMillis())
            .putString(KEY_SOURCE, "public community feeds")
            .apply()

        return Result.success()
    }

    private fun download(address: String): String {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12_000
            readTimeout = 18_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "H-VPN-Android/1.0")
            setRequestProperty("Accept", "text/plain")
        }
        try {
            require(connection.url.protocol.equals("https", true)) { "Feed redirected to a non-HTTPS address" }
            require(connection.responseCode in 200..299) {
                "Feed returned HTTP ${connection.responseCode}"
            }
            val length = connection.contentLengthLong
            require(length <= MAX_BYTES) { "Feed is too large" }
            val bytes = connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= MAX_BYTES) { "Feed is too large" }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            return String(bytes, Charsets.UTF_8)
        } finally {
            connection.disconnect()
        }
    }

    private fun decodeSubscription(body: String): List<String> {
        val text = body.trim()
        val decoded = try {
            String(Base64.decode(
                text.replace("\\s".toRegex(), ""),
                Base64.DEFAULT
            ), Charsets.UTF_8)
        } catch (_: Exception) {
            text
        }
        val source = if (decoded.contains("://")) decoded else text
        return source.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("vless://", true) || it.startsWith("vmess://", true) }
            .distinct()
            .take(MAX_PROFILES * 4)
            .toList()
    }

    companion object {
        const val KEY_PROFILES = "community_profiles_json"
        const val KEY_COUNT = "community_profile_count"
        const val KEY_UPDATED_AT = "community_profiles_updated_at"
        const val KEY_SOURCE = "community_profiles_source"
        private const val MAX_BYTES = 2 * 1024 * 1024
        private const val MAX_PROFILES = 80

        // Public community-maintained lists. Their operators and nodes are not vetted by H-VPN.
        private val FEEDS = listOf(
            "https://raw.githubusercontent.com/imnocrew/vpn-configs/master/top100-vless.txt",
            "https://raw.githubusercontent.com/imnocrew/vpn-configs/master/top200.txt"
        )
    }
}
