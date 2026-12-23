package com.maymi.hvpn.vpn

import android.net.IpPrefix
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import io.nekohasekai.libbox.BridgeOptions
import io.nekohasekai.libbox.BridgeSession
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.InterfaceUpdateListenerRef
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NeighborUpdateListenerRef
import io.nekohasekai.libbox.NetworkInterface as LibboxNetworkInterface
import io.nekohasekai.libbox.Notification
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.PlatformUser
import io.nekohasekai.libbox.ShellSession
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * Android bridge required by libbox 1.14.10.
 * All core outbound sockets are protected from re-entering the VPN TUN.
 */
class HVpnPlatformInterface(private val vpn: VpnService) : PlatformInterface {
    @Volatile private var tunDescriptor: ParcelFileDescriptor? = null

    fun closeTun() {
        runCatching { tunDescriptor?.close() }
        tunDescriptor = null
    }

    override fun localDNSTransport(): LocalDNSTransport? = null

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun autoDetectInterfaceControl(fd: Int) {
        check(vpn.protect(fd)) { "VpnService.protect($fd) failed; refusing to risk VPN routing loop." }
    }

    override fun openTun(options: TunOptions): Int {
        check(VpnService.prepare(vpn) == null) { "Android VPN permission has not been granted." }
        closeTun()
        val builder = vpn.Builder().setSession("H-VPN").setMtu(options.mtu)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)

        for (address in options.inet4Address) builder.addAddress(address.address, address.prefix)
        for (address in options.inet6Address) builder.addAddress(address.address, address.prefix)

        if (options.autoRoute) {
            if (options.dnsMode != io.nekohasekai.libbox.DNSModeDisabled) {
                for (dns in options.dnsServerAddress) builder.addDnsServer(dns)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                for (route in options.inet4RouteAddress) {
                    builder.addRoute(IpPrefix(InetAddress.getByName(route.address), route.prefix))
                }
                for (route in options.inet6RouteAddress) {
                    builder.addRoute(IpPrefix(InetAddress.getByName(route.address), route.prefix))
                }
                for (route in options.inet4RouteExcludeAddress) {
                    builder.excludeRoute(IpPrefix(InetAddress.getByName(route.address), route.prefix))
                }
                for (route in options.inet6RouteExcludeAddress) {
                    builder.excludeRoute(IpPrefix(InetAddress.getByName(route.address), route.prefix))
                }
            } else {
                for (route in options.inet4RouteRange) builder.addRoute(route.address, route.prefix)
                for (route in options.inet6RouteRange) builder.addRoute(route.address, route.prefix)
            }
            for (pkg in options.includePackage) runCatching { builder.addAllowedApplication(pkg) }
                .onFailure { Log.w(TAG, "Skipping unavailable allowed package $pkg", it) }
            for (pkg in options.excludePackage) runCatching { builder.addDisallowedApplication(pkg) }
                .onFailure { Log.w(TAG, "Skipping unavailable excluded package $pkg", it) }
        }

        val descriptor = builder.establish()
            ?: error("Android refused to establish the VPN interface.")
        tunDescriptor = descriptor
        Log.i(TAG, "Android TUN established (fd=${descriptor.fd}, mtu=${options.mtu}).")
        return descriptor.fd
    }

    override fun findConnectionOwner(
        ipProtocol: Int,
        sourceAddress: String,
        sourcePort: Int,
        destinationAddress: String,
        destinationPort: Int
    ): ConnectionOwner {
        val uid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val cm = vpn.getSystemService(android.net.ConnectivityManager::class.java)
            cm.getConnectionOwnerUid(
                ipProtocol,
                InetSocketAddress(sourceAddress, sourcePort),
                InetSocketAddress(destinationAddress, destinationPort)
            )
        } else {
            -1
        }
        val packages = if (uid >= 0) vpn.packageManager.getPackagesForUid(uid)?.toList().orEmpty() else emptyList()
        return ConnectionOwner(
            userId = uid,
            userName = packages.firstOrNull() ?: "",
            processPath = "",
            processPaths = emptyList(),
            androidPackageNames = packages
        )
    }

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListenerRef?) = Unit
    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListenerRef?) { listener?.close() }
    override fun getInterfaces(): List<LibboxNetworkInterface> = emptyList()
    override fun underNetworkExtension(): Boolean = false
    override fun underAppStore(): Boolean = false
    override fun includeAllNetworks(): Boolean = false
    override fun readWIFIState(): WIFIState = WIFIState("", "")
    override fun clearDNSCache() = Unit
    override fun sendNotification(notification: Notification) = Unit
    override fun cancelNotification(identifier: String, typeID: Int) = Unit
    override fun startNeighborMonitor(listener: NeighborUpdateListenerRef?) = Unit
    override fun closeNeighborMonitor(listener: NeighborUpdateListenerRef?) { listener?.close() }
    override fun registerMyInterface(name: String) = Unit
    override fun usePlatformShell(): Boolean = false
    override fun checkPlatformShell() { error("Shell access is not supported by H-VPN.") }
    override fun openShellSession(user: PlatformUser, command: String, environ: List<String>, term: String, rows: Int, cols: Int): ShellSession =
        error("Shell access is not supported by H-VPN.")
    override fun lookupUser(username: String): PlatformUser = error("User lookup is not supported by H-VPN.")
    override fun lookupSFTPServer(): String = error("SFTP is not supported by H-VPN.")
    override fun readSystemSSHHostKey(): String = error("SSH host keys are not supported by H-VPN.")
    override fun tailscaleHostname(): String = Build.MODEL ?: "Android"
    override fun usePlatformBridge(): Boolean = false
    override fun createBridge(options: BridgeOptions): BridgeSession = error("Bridge mode is not supported by H-VPN.")

    companion object { private const val TAG = "HVpnPlatform" }
}
