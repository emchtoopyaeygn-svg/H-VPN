package com.maymi.hvpn.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.maymi.hvpn.BuildConfig
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.SetupOptions
import io.nekohasekai.libbox.SystemProxyStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground VPN service backed by sing-box/libbox 1.14.10.
 * The existing WireGuard backend remains separate and unchanged.
 */
class HVpnService : VpnService(), CommandServerHandler {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var platform: HVpnPlatformInterface
    @Volatile private var commandServer: CommandServer? = null
    @Volatile private var activeConfig: String? = null

    override fun onCreate() {
        super.onCreate()
        platform = HVpnPlatformInterface(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CONNECT -> {
                val config = intent.getStringExtra(EXTRA_CONFIG)
                if (config.isNullOrBlank()) {
                    Log.e(TAG, "Connect refused: missing sing-box configuration.")
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                val socialBoostOnly = intent.getBooleanExtra(EXTRA_SOCIAL_BOOST_ONLY, false)
                startForeground(NOTIFICATION_ID, buildNotification("Starting secure tunnel…"))
                serviceScope.launch {
                    runCatching { startLibbox(config, socialBoostOnly) }
                        .onSuccess {
                            Log.i(TAG, "libbox service started.")
                            updateNotification("VPN connected")
                        }
                        .onFailure { error ->
                            Log.e(TAG, "libbox startup failed", error)
                            stopLibbox()
                            updateNotification("Connection failed: ${error.message ?: "unknown error"}")
                            stopSelf(startId)
                        }
                }
            }
            ACTION_DISCONNECT -> serviceScope.launch {
                stopLibbox()
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun startLibbox(config: String, socialBoostOnly: Boolean) {
        check(VpnService.prepare(this) == null) { "Android VPN permission has not been granted." }
        if (!libboxSetupComplete) {
            synchronized(LIBBOX_SETUP_LOCK) {
                if (!libboxSetupComplete) {
                    val working = getExternalFilesDir(null) ?: filesDir
                    working.mkdirs()
                    val options = SetupOptions().apply {
                        basePath = filesDir.absolutePath
                        workingPath = working.absolutePath
                        tempPath = cacheDir.absolutePath
                        fixAndroidStack = true
                        commandServerListenPort = 0
                        commandServerSecret = ""
                        logMaxLines = 1000L
                        debug = BuildConfig.DEBUG
                        crashReportSource = "H-VPN"
                        appVersion = BuildConfig.VERSION_CODE.toString()
                        appMarketingVersion = BuildConfig.VERSION_NAME
                        oomKillerEnabled = false
                        oomKillerDisabled = true
                        oomMemoryLimit = 0L
                        powerReportEnabled = false
                        platformMetadata = "Android ${Build.VERSION.SDK_INT} / ${Build.MODEL}"
                    }
                    Libbox.setup(options)
                    libboxSetupComplete = true
                }
            }
        }
        Libbox.parseConfig(config)
        if (commandServer == null) {
            commandServer = checkNotNull(Libbox.newCommandServer(this, platform))
            commandServer!!.start()
        }

        activeConfig = config
        val included = if (socialBoostOnly) getInstalledSocialPackages(this) else emptyList()
        if (socialBoostOnly) {
            check(included.isNotEmpty()) { "Social Boost is enabled, but no supported social app is installed." }
        }
        val excluded = if (socialBoostOnly) emptyList() else listOf(packageName)
        val override = OverrideOptions().apply {
            autoRedirect = false
            includePackage = HvpStringIterator(included)
            excludePackage = HvpStringIterator(excluded)
        }
        commandServer!!.startOrReloadService(config, override)
    }

    private fun stopLibbox() {
        val server = commandServer
        commandServer = null
        activeConfig = null
        if (server != null) {
            runCatching { server.closeService() }
                .onFailure { Log.w(TAG, "Error closing libbox service", it) }
            runCatching { server.close() }
                .onFailure { Log.w(TAG, "Error closing libbox command server", it) }
        }
        if (::platform.isInitialized) {
            platform.closeTun()
            platform.closeDefaultInterfaceMonitor(null)
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun serviceStop() {
        stopLibbox()
        stopSelf()
    }

    override fun serviceReload() {
        val config = activeConfig ?: return
        serviceScope.launch {
            runCatching {
                val override = OverrideOptions().apply {
                    autoRedirect = false
                    includePackage = HvpStringIterator(emptyList())
                    excludePackage = HvpStringIterator(listOf(packageName))
                }
                commandServer?.startOrReloadService(config, override)
            }.onFailure { Log.e(TAG, "libbox reload failed", it) }
        }
    }

    override fun getSystemProxyStatus(): SystemProxyStatus = SystemProxyStatus().apply {
        available = false
        enabled = false
    }

    override fun setSystemProxyEnabled(enabled: Boolean) = Unit
    override fun triggerNativeCrash() = Unit
    override fun writeDebugMessage(message: String) { Log.d(TAG, "libbox: $message") }
    override fun connectSSHAgent(): Int = -1

    override fun onRevoke() {
        serviceScope.launch { stopLibbox(); stopSelf() }
        super.onRevoke()
    }

    override fun onDestroy() {
        stopLibbox()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = super.onBind(intent)

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "H-VPN connection", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(message: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle("H-VPN")
            .setContentText(message)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    private fun updateNotification(message: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(message))
    }

    /** Retained helper for callers that need to inspect package availability. */
    fun applyApplicationRouting(builder: VpnService.Builder, isSocialBoostOnly: Boolean): List<String> {
        return if (isSocialBoostOnly) {
            val installed = getInstalledSocialPackages(this)
            require(installed.isNotEmpty()) { "No supported social apps are installed." }
            installed.forEach { builder.addAllowedApplication(it) }
            installed
        } else {
            builder.addDisallowedApplication(packageName)
            listOf(packageName)
        }
    }

    companion object {
        const val ACTION_CONNECT = "com.maymi.hvpn.action.CONNECT"
        const val ACTION_DISCONNECT = "com.maymi.hvpn.action.DISCONNECT"
        const val EXTRA_SOCIAL_BOOST_ONLY = "com.maymi.hvpn.extra.SOCIAL_BOOST_ONLY"
        const val EXTRA_CONFIG = "com.maymi.hvpn.extra.CONFIG"
        private const val TAG = "HVpnService"
        private const val CHANNEL_ID = "hvpn_tunnel"
        private const val NOTIFICATION_ID = 7301
        private val LIBBOX_SETUP_LOCK = Any()
        @Volatile private var libboxSetupComplete = false

        val SOCIAL_APP_PACKAGES = listOf(
            "com.facebook.katana",
            "com.facebook.orca",
            "com.zhiliaoapp.musically",
            "org.telegram.messenger",
            "com.google.android.youtube",
            "com.instagram.android",
            "com.viber.voip"
        )

        @JvmStatic
        fun getInstalledSocialPackages(context: Context): List<String> {
            val pm = context.packageManager
            return SOCIAL_APP_PACKAGES.filter { name ->
                try {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(name, 0)
                    true
                } catch (_: PackageManager.NameNotFoundException) {
                    false
                }
            }
        }
    }
}
