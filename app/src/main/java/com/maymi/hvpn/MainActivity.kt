package com.maymi.hvpn

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import androidx.core.content.ContextCompat
import com.maymi.hvpn.vpn.HVpnService
import android.net.VpnService
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.text.InputType
import android.widget.TextView
import com.maymi.hvpn.vpn.StoredTunnel
import com.maymi.hvpn.vpn.ProxyProfile
import com.maymi.hvpn.vpn.AutoConfigUpdater
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var configLabel: TextView
    private lateinit var powerOrb: PowerOrbView
    private lateinit var backend: GoBackend
    private val worker = Executors.newSingleThreadExecutor()
    private val tunnel = StoredTunnel()

    private val prefs by lazy { getSharedPreferences("hvpn", MODE_PRIVATE) }
    private val configText: String? get() = prefs.getString(KEY_CONFIG, null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        backend = GoBackend(applicationContext)
        AutoConfigUpdater.schedule(applicationContext)
        window.statusBarColor = android.graphics.Color.rgb(9, 13, 22)
        window.navigationBarColor = android.graphics.Color.rgb(9, 13, 22)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(32, 40, 32, 40)
            setBackgroundColor(android.graphics.Color.rgb(9, 13, 22))
        }
        val title = TextView(this).apply {
            text = "H-VPN"
            textSize = 30f
            setTextColor(android.graphics.Color.WHITE)
            gravity = Gravity.CENTER
        }
        powerOrb = PowerOrbView(this).apply {
            setState(PowerOrbView.State.DISCONNECTED)
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                requestVpnPermissionAndConnect()
            }
        }
        status = TextView(this).apply {
            text = "DISCONNECTED"
            textSize = 14f
            setTextColor(android.graphics.Color.rgb(148, 163, 184))
            gravity = Gravity.CENTER
            setPadding(18, 12, 18, 12)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.rgb(24, 34, 49))
                setStroke(1, android.graphics.Color.rgb(63, 78, 99))
                cornerRadius = 24f
            }
        }
        configLabel = TextView(this).apply {
            textSize = 12f
            setTextColor(android.graphics.Color.rgb(148, 163, 184))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 24)
        }
        val importProxy = Button(this).apply {
            text = "IMPORT VLESS / VMESS / EDtunnel"
            setOnClickListener { showProxyImportDialog() }
        }
        val import = Button(this).apply {
            text = "IMPORT WIREGUARD CONFIG"
            setOnClickListener {
                val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                @Suppress("DEPRECATION")
                startActivityForResult(pick, REQUEST_IMPORT)
            }
        }
        val socialBoost = Button(this).apply {
            text = if (prefs.getBoolean(KEY_SOCIAL_BOOST, false)) "SOCIAL BOOST: ON" else "SOCIAL BOOST: OFF"
            setOnClickListener {
                val enabled = !prefs.getBoolean(KEY_SOCIAL_BOOST, false)
                prefs.edit().putBoolean(KEY_SOCIAL_BOOST, enabled).apply()
                text = if (enabled) "SOCIAL BOOST: ON" else "SOCIAL BOOST: OFF"
                status.text = if (enabled) "ONLY SUPPORTED SOCIAL APPS USE VPN" else "ALL APPS USE VPN"
            }
        }
        val connect = Button(this).apply {
            text = "CONNECT"
            setOnClickListener { requestVpnPermissionAndConnect() }
        }
        val disconnect = Button(this).apply {
            text = "DISCONNECT"
            setOnClickListener { disconnectTunnel() }
        }
        root.addView(title, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        root.addView(powerOrb, (150 * resources.displayMetrics.density).toInt(), (150 * resources.displayMetrics.density).toInt())
        root.addView(status, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        root.addView(configLabel, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        root.addView(importProxy, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        root.addView(import, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        root.addView(socialBoost, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        root.addView(connect, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        root.addView(disconnect, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        setContentView(root)
        refreshConfigLabel()
    }

    @Deprecated("Deprecated by Android; retained for broad device compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQUEST_IMPORT -> {
                val uri = data?.data ?: return
                try {
                    val text = contentResolver.openInputStream(uri)?.use { input ->
                        BufferedReader(InputStreamReader(input, Charsets.UTF_8)).readText()
                    } ?: throw IllegalStateException("Cannot read selected file")
                    Config.parse(BufferedReader(text.reader()))
                    prefs.edit().putString(KEY_CONFIG, text).apply()
                    refreshConfigLabel()
                    status.text = "CONFIG IMPORTED · READY"
                } catch (e: Exception) {
                    status.text = "CONFIG ERROR: ${e.message ?: "INVALID FILE"}"
                }
            }
            REQUEST_VPN_PERMISSION -> connectSelectedTunnel()
        }
    }

    override fun onResume() { super.onResume(); if (::configLabel.isInitialized) refreshConfigLabel() }

    private fun refreshConfigLabel() {
        val wireGuardState = if (configText.isNullOrBlank()) {
            "WireGuard: not imported"
        } else {
            "WireGuard: profile saved"
        }
        val proxyState = prefs.getString(KEY_PROXY_CONFIG, null)?.let {
            "VLESS / VMess: profile saved (libbox)"
        } ?: "VLESS / VMess: not imported"
        val communityCount = prefs.getInt("community_profile_count", 0)
        val lastRefresh = prefs.getLong("community_profiles_updated_at", 0L)
        val communityState = if (communityCount > 0) "Free community pool: $communityCount profiles cached" else "Free community pool: waiting for first sync"
        configLabel.text = "$wireGuardState\n$proxyState\n$communityState"
    }

    private fun showProxyImportDialog() {
        val editor = EditText(this).apply {
            hint = "Paste vless://, vmess://, or https://…/sub/UUID"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            maxLines = 7
            setPadding(28, 20, 28, 20)
            setTextColor(android.graphics.Color.WHITE)
            setHintTextColor(android.graphics.Color.GRAY)
        }
        AlertDialog.Builder(this)
            .setTitle("Import proxy link")
            .setMessage("Import a VLESS / VMess link or an EDtunnel HTTPS subscription URL. The selected profile is stored locally on this device.")
            .setView(editor)
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("IMPORT") { _, _ ->
                val input = editor.text.toString()
                status.text = "IMPORTING PROFILE…"
                worker.execute {
                    try {
                        val profile = ProxyProfile.parseInput(input)
                        runOnUiThread {
                            prefs.edit()
                                .putString(KEY_PROXY_CONFIG, profile.singBoxConfig)
                                .putString(KEY_PROXY_NAME, profile.name)
                                .putString(KEY_PROXY_PROTOCOL, profile.protocol)
                                .putString(KEY_PROXY_SERVER, profile.server)
                                .putString(KEY_PROXY_SUBSCRIPTION, input.takeIf { it.trim().startsWith("https://", true) })
                                .apply()
                            refreshConfigLabel()
                            status.text = "${profile.protocol} PROFILE SAVED · READY"
                        }
                    } catch (e: Exception) {
                        runOnUiThread {
                            status.text = "IMPORT FAILED · ${e.message ?: "INVALID LINK"}"
                        }
                    }
                }
            }
            .show()
    }

    private fun requestVpnPermissionAndConnect() {
        val proxyConfig = prefs.getString(KEY_PROXY_CONFIG, null)
        if (proxyConfig.isNullOrBlank() && configText.isNullOrBlank()) {
            status.text = "IMPORT A VALID CONFIG FIRST"
            return
        }
        val request = VpnService.prepare(this)
        if (request != null) {
            @Suppress("DEPRECATION")
            startActivityForResult(request, REQUEST_VPN_PERMISSION)
        } else {
            connectSelectedTunnel()
        }
    }

    private fun connectSelectedTunnel() {
        val proxyConfig = prefs.getString(KEY_PROXY_CONFIG, null)
        if (!proxyConfig.isNullOrBlank()) {
            status.text = "STARTING LIBBOX…"
            powerOrb.setState(PowerOrbView.State.CONNECTING)
            val intent = Intent(this, HVpnService::class.java).apply {
                action = HVpnService.ACTION_CONNECT
                putExtra(HVpnService.EXTRA_CONFIG, proxyConfig)
                putExtra(HVpnService.EXTRA_SOCIAL_BOOST_ONLY, prefs.getBoolean(KEY_SOCIAL_BOOST, false))
            }
            try {
                ContextCompat.startForegroundService(this, intent)
                status.text = "LIBBOX STARTING…"
            } catch (e: Exception) {
                status.text = "START FAILED · ${e.message ?: "TRY AGAIN"}"
                powerOrb.setState(PowerOrbView.State.DISCONNECTED)
            }
        } else {
            connectTunnel()
        }
    }

    private fun connectTunnel() {
        val saved = configText ?: return
        status.text = "CONNECTING…"
        powerOrb.setState(PowerOrbView.State.CONNECTING)
        worker.execute {
            try {
                val config = Config.parse(BufferedReader(saved.reader()))
                backend.setState(tunnel, Tunnel.State.UP, config)
                runOnUiThread {
                    status.text = "CONNECTED"
                    powerOrb.setState(PowerOrbView.State.CONNECTED)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    status.text = "CONNECTION FAILED · ${e.message ?: "CHECK CONFIG"}"
                    powerOrb.setState(PowerOrbView.State.DISCONNECTED)
                }
            }
        }
    }

    private fun disconnectTunnel() {
        val proxyConfig = prefs.getString(KEY_PROXY_CONFIG, null)
        if (!proxyConfig.isNullOrBlank()) {
            try {
                startService(Intent(this, HVpnService::class.java).setAction(HVpnService.ACTION_DISCONNECT))
            } catch (e: Exception) {
                status.text = "DISCONNECT REQUEST FAILED · ${e.message ?: "TRY AGAIN"}"
            }
        }
        if (configText.isNullOrBlank()) {
            status.text = "DISCONNECTED"
            powerOrb.setState(PowerOrbView.State.DISCONNECTED)
            return
        }
        status.text = "DISCONNECTING…"
        worker.execute {
            try {
                backend.setState(tunnel, Tunnel.State.DOWN, null)
                runOnUiThread {
                    status.text = "DISCONNECTED"
                    powerOrb.setState(PowerOrbView.State.DISCONNECTED)
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "DISCONNECT FAILED · ${e.message ?: "TRY AGAIN"}" }
            }
        }
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_IMPORT = 4106
        private const val REQUEST_VPN_PERMISSION = 4107
        private const val KEY_CONFIG = "wireguard_config"
        private const val KEY_PROXY_CONFIG = "proxy_singbox_config"
        private const val KEY_PROXY_NAME = "proxy_name"
        private const val KEY_PROXY_PROTOCOL = "proxy_protocol"
        private const val KEY_PROXY_SERVER = "proxy_server"
        private const val KEY_PROXY_SUBSCRIPTION = "proxy_subscription_url"
        private const val KEY_SOCIAL_BOOST = "social_boost_only"
    }
}
