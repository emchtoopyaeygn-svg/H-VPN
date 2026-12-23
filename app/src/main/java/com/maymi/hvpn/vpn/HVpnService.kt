package com.maymi.hvpn.vpn

import android.net.VpnService
import android.content.Intent
import android.os.IBinder
import android.util.Log

/** VPN lifecycle entry point. A real tunnel requires a valid peer config and reachable endpoint. */
class HVpnService : VpnService() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CONNECT -> {
                Log.i(TAG, "Connect requested; no verified provider configuration is installed.")
                // Do not establish a dummy tunnel or report a false Connected state.
                stopSelf(startId)
            }
            ACTION_DISCONNECT -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = super.onBind(intent)

    companion object {
        const val ACTION_CONNECT = "com.maymi.hvpn.action.CONNECT"
        const val ACTION_DISCONNECT = "com.maymi.hvpn.action.DISCONNECT"
        private const val TAG = "HVpnService"
    }
}
