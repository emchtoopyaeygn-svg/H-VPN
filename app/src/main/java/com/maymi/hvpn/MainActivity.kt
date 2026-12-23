package com.maymi.hvpn

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.maymi.hvpn.vpn.HVpnService

class MainActivity : Activity() {
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(9, 13, 22)
        window.navigationBarColor = android.graphics.Color.rgb(9, 13, 22)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(32, 48, 32, 48)
            setBackgroundColor(android.graphics.Color.rgb(9, 13, 22))
        }
        val title = TextView(this).apply {
            text = "H-VPN"; textSize = 30f
            setTextColor(android.graphics.Color.WHITE); gravity = Gravity.CENTER
        }
        status = TextView(this).apply {
            text = "DISCONNECTED"; textSize = 14f
            setTextColor(android.graphics.Color.rgb(148, 163, 184))
            gravity = Gravity.CENTER; setPadding(0, 24, 0, 32)
        }
        val connect = Button(this).apply {
            text = "CONNECT"
            setOnClickListener {
                val request = VpnService.prepare(this@MainActivity)
                if (request != null) {
                    @Suppress("DEPRECATION")
                    startActivityForResult(request, REQUEST_VPN_PERMISSION)
                } else startVpnService()
            }
        }
        root.addView(title, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        root.addView(status, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        root.addView(connect, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        setContentView(root)
    }

    @Deprecated("Deprecated by Android; retained for broad device compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_VPN_PERMISSION && resultCode == RESULT_OK) startVpnService()
    }

    private fun startVpnService() {
        val intent = Intent(this, HVpnService::class.java).apply {
            action = HVpnService.ACTION_CONNECT
        }
        status.text = "PERMISSION GRANTED · PROVIDER SETUP REQUIRED"
        startService(intent)
    }

    companion object { private const val REQUEST_VPN_PERMISSION = 4107 }
}
