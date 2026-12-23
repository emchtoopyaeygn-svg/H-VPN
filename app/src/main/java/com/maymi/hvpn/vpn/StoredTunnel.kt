package com.maymi.hvpn.vpn

import com.wireguard.android.backend.Tunnel

class StoredTunnel : Tunnel {
    override fun getName(): String = "H-VPN"
    override fun onStateChange(newState: Tunnel.State) {
        // MainActivity reports state only after the backend call succeeds.
    }
}
