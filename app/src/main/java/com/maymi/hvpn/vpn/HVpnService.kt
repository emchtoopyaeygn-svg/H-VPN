package com.maymi.hvpn.vpn

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.IBinder
import android.util.Log

/**
 * VPN lifecycle entry point and Android per-app routing policy.
 *
 * Call applyApplicationRouting() on a fresh Builder before establish().
 * Android's allowed/disallowed package lists are mutually exclusive and
 * cannot be changed after the VPN interface has been established.
 */
class HVpnService : VpnService() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CONNECT -> {
                val socialBoostOnly = intent.getBooleanExtra(EXTRA_SOCIAL_BOOST_ONLY, false)
                Log.i(TAG, "Connect requested (socialBoostOnly=$socialBoostOnly); tunnel engine startup is not wired yet.")
                // Keep the current service honest: do not establish a dummy tunnel.
                stopSelf(startId)
            }
            ACTION_DISCONNECT -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = super.onBind(intent)

    /**
     * Applies the selected per-app policy to a fresh VpnService.Builder.
     * Returns the packages actually added to the builder.
     *
     * Social Boost: only installed packages in SOCIAL_APP_PACKAGES use VPN.
     * Normal mode: all apps use VPN except this app itself.
     */
    fun applyApplicationRouting(
        builder: Builder,
        isSocialBoostOnly: Boolean
    ): List<String> {
        val packageManager = packageManager
        return if (isSocialBoostOnly) {
            val installed = getInstalledSocialPackages(this)
            require(installed.isNotEmpty()) {
                "Social Boost is enabled, but none of the supported social apps are installed."
            }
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
        private const val TAG = "HVpnService"

        /** Known social-media package IDs checked by Social Boost. */
        val SOCIAL_APP_PACKAGES: List<String> = listOf(
            "com.facebook.katana",
            "com.facebook.orca",
            "com.zhiliaoapp.musically",
            "org.telegram.messenger",
            "com.google.android.youtube",
            "com.instagram.android",
            "com.viber.voip"
        )

        /**
         * Returns only packages visible to this app and currently installed.
         * The manifest declares these exact package names in <queries>.
         */
        @JvmStatic
        fun getInstalledSocialPackages(context: Context): List<String> {
            val pm = context.packageManager
            return SOCIAL_APP_PACKAGES.filter { packageName ->
                try {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(packageName, 0)
                    true
                } catch (_: PackageManager.NameNotFoundException) {
                    false
                }
            }
        }
    }
}
