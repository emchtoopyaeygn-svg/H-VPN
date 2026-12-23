package com.maymi.hvpn.vpn

import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import android.util.Log
import io.nekohasekai.libbox.BridgeOptions
import io.nekohasekai.libbox.BridgeSession
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NeighborUpdateListener
import io.nekohasekai.libbox.NetworkInterface as LibboxNetworkInterface
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.Notification
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.PlatformUser
import io.nekohasekai.libbox.RoutePrefix
import io.nekohasekai.libbox.RoutePrefixIterator
import io.nekohasekai.libbox.ShellSession
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface as AndroidNetworkInterface

internal class HvpStringIterator(private val values: List<String>) : StringIterator {
    private var index = 0
    override fun hasNext(): Boolean = index < values.size
    override fun len(): Int = values.size
    override fun next(): String = values[index++]
}

private fun RoutePrefixIterator.toList(): List<RoutePrefix> {
    val result = ArrayList<RoutePrefix>()
    while (hasNext()) result += next()
    return result
}

/** Android bridge for the libbox 1.14.10 gomobile API. */
class HVpnPlatformInterface(private val vpn: VpnService) : PlatformInterface {
    @Volatile private var tunDescriptor: ParcelFileDescriptor? = null
    @Volatile private var interfaceListener: InterfaceUpdateListener? = null
    @Volatile private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val connectivity: ConnectivityManager
        get() = vpn.getSystemService(ConnectivityManager::class.java)

    fun closeTun() {
        runCatching { tunDescriptor?.close() }
        tunDescriptor = null
    }

    override fun localDNSTransport(): LocalDNSTransport? = null
    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun autoDetectInterfaceControl(fd: Int) {
        check(vpn.protect(fd)) { "VpnService.protect($fd) failed; refusing to risk a VPN routing loop." }
    }

    override fun openTun(options: TunOptions): Int {
        check(VpnService.prepare(vpn) == null) { "Android VPN permission has not been granted." }
        closeTun()
        val builder = vpn.Builder().setSession("H-VPN").setMtu(options.mtu)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)

        for (address in options.inet4Address.toList()) builder.addAddress(address.address(), address.prefix())
        for (address in options.inet6Address.toList()) builder.addAddress(address.address(), address.prefix())

        if (options.autoRoute) {
            if (options.dnsMode.value != Libbox.DNSModeDisabled) {
                while (options.dnsServerAddress.hasNext()) builder.addDnsServer(options.dnsServerAddress.next())
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val v4 = options.inet4RouteAddress.toList()
                if (v4.isNotEmpty()) v4.forEach { builder.addRoute(IpPrefix(InetAddress.getByName(it.address()), it.prefix())) }
                else if (options.inet4Address.toList().isNotEmpty()) builder.addRoute("0.0.0.0", 0)

                val v6 = options.inet6RouteAddress.toList()
                if (v6.isNotEmpty()) v6.forEach { builder.addRoute(IpPrefix(InetAddress.getByName(it.address()), it.prefix())) }
                else if (options.inet6Address.toList().isNotEmpty()) builder.addRoute("::", 0)

                options.inet4RouteExcludeAddress.toList().forEach {
                    builder.excludeRoute(IpPrefix(InetAddress.getByName(it.address()), it.prefix()))
                }
                options.inet6RouteExcludeAddress.toList().forEach {
                    builder.excludeRoute(IpPrefix(InetAddress.getByName(it.address()), it.prefix()))
                }
            } else {
                options.inet4RouteRange.toList().forEach { builder.addRoute(it.address(), it.prefix()) }
                options.inet6RouteRange.toList().forEach { builder.addRoute(it.address(), it.prefix()) }
            }
        }

        while (options.includePackage.hasNext()) {
            val pkg = options.includePackage.next()
            runCatching { builder.addAllowedApplication(pkg) }
                .onFailure { Log.w(TAG, "Skipping unavailable allowed package $pkg", it) }
        }
        while (options.excludePackage.hasNext()) {
            val pkg = options.excludePackage.next()
            runCatching { builder.addDisallowedApplication(pkg) }
                .onFailure { Log.w(TAG, "Skipping unavailable excluded package $pkg", it) }
        }

        if (options.isHTTPProxyEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val bypass = ArrayList<String>()
            while (options.httpProxyBypassDomain.hasNext()) bypass += options.httpProxyBypassDomain.next()
            builder.setHttpProxy(android.net.ProxyInfo.buildDirectProxy(
                options.httpProxyServer, options.httpProxyServerPort, bypass
            ))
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
            connectivity.getConnectionOwnerUid(
                ipProtocol,
                InetSocketAddress(sourceAddress, sourcePort),
                InetSocketAddress(destinationAddress, destinationPort)
            )
        } else -1
        val packages = if (uid >= 0) vpn.packageManager.getPackagesForUid(uid)?.toList().orEmpty() else emptyList()
        return ConnectionOwner().apply {
            userId = uid
            userName = packages.firstOrNull() ?: ""
            processPath = ""
            setAndroidPackageNames(HvpStringIterator(packages))
        }
    }

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener?) {
        interfaceListener = listener
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || listener == null || networkCallback != null) return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = updateDefaultInterface(network, false)
            override fun onLost(network: Network) {
                interfaceListener?.updateDefaultInterface("", -1, false, false)
            }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) updateDefaultInterface(network, false)
            }
        }
        networkCallback = callback
        runCatching { connectivity.registerDefaultNetworkCallback(callback) }
            .onFailure { Log.w(TAG, "Unable to monitor default network", it); networkCallback = null }
        connectivity.activeNetwork?.let { updateDefaultInterface(it, false) }
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener?) {
        val callback = networkCallback
        networkCallback = null
        if (callback != null) runCatching { connectivity.unregisterNetworkCallback(callback) }
        if (interfaceListener === listener || listener == null) interfaceListener = null
    }

    private fun updateDefaultInterface(network: Network, expensive: Boolean) {
        val caps = connectivity.getNetworkCapabilities(network) ?: return
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return
        val name = connectivity.getLinkProperties(network)?.interfaceName ?: return
        val index = runCatching { AndroidNetworkInterface.getByName(name)?.index ?: -1 }.getOrDefault(-1)
        if (index >= 0) interfaceListener?.updateDefaultInterface(name, index, false, expensive)
    }

    override fun getInterfaces(): NetworkInterfaceIterator {
        val values = ArrayList<LibboxNetworkInterface>()
        for (network in connectivity.allNetworks) {
            val caps = connectivity.getNetworkCapabilities(network) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            val properties = connectivity.getLinkProperties(network) ?: continue
            val name = properties.interfaceName ?: continue
            val ni = runCatching { AndroidNetworkInterface.getByName(name) }.getOrNull() ?: continue
            val item = LibboxNetworkInterface().apply {
                index = ni.index
                mtu = runCatching { ni.mtu }.getOrDefault(0)
                this.name = name
                addresses = HvpStringIterator(ni.interfaceAddresses.map {
                    val address = if (it.address() is Inet6Address) it.address().hostAddress else it.address().hostAddress
                    "$address/${it.networkPrefixLength}"
                })
                var flags = 0
                if (runCatching { ni.isUp }.getOrDefault(false)) flags = flags or OsConstants.IFF_UP or OsConstants.IFF_RUNNING
                if (ni.isLoopback) flags = flags or OsConstants.IFF_LOOPBACK
                if (ni.isPointToPoint) flags = flags or OsConstants.IFF_POINTOPOINT
                if (runCatching { ni.supportsMulticast() }.getOrDefault(false)) flags = flags or OsConstants.IFF_MULTICAST
                this.flags = flags
                type = when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Libbox.InterfaceTypeWIFI
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Libbox.InterfaceTypeCellular
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Libbox.InterfaceTypeEthernet
                    else -> Libbox.InterfaceTypeOther
                }
                dnsServer = HvpStringIterator(properties.dnsServers.mapNotNull { it.hostAddress })
                gateway = HvpStringIterator(properties.routes.mapNotNull { route ->
                    route.gateway?.takeUnless { it.isAnyLocalAddress }?.hostAddress
                })
                metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            }
            values += item
        }
        return object : NetworkInterfaceIterator {
            private var index = 0
            override fun hasNext(): Boolean = index < values.size
            override fun next(): LibboxNetworkInterface = values[index++]
        }
    }

    override fun underNetworkExtension(): Boolean = false
    override fun underAppStore(): Boolean = false
    override fun includeAllNetworks(): Boolean = false
    override fun readWIFIState(): WIFIState = Libbox.newWIFIState("", "")
    override fun clearDNSCache() = Unit
    override fun sendNotification(notification: Notification) = Unit
    override fun cancelNotification(identifier: String, typeID: Int) = Unit
    override fun startNeighborMonitor(listener: NeighborUpdateListener?) = Unit
    override fun closeNeighborMonitor(listener: NeighborUpdateListener?) = Unit
    override fun registerMyInterface(name: String) = Unit
    override fun usePlatformShell(): Boolean = false
    override fun checkPlatformShell() { error("Shell access is not supported by H-VPN.") }
    override fun openShellSession(user: PlatformUser, command: String, environ: StringIterator, term: String, rows: Int, cols: Int): ShellSession =
        error("Shell access is not supported by H-VPN.")
    override fun lookupUser(username: String): PlatformUser = error("User lookup is not supported by H-VPN.")
    override fun lookupSFTPServer(): String = error("SFTP is not supported by H-VPN.")
    override fun readSystemSSHHostKey(): String = error("SSH host keys are not supported by H-VPN.")
    override fun tailscaleHostname(): String = Build.MODEL ?: "Android"
    override fun usePlatformBridge(): Boolean = false
    override fun createBridge(options: BridgeOptions): BridgeSession = error("Bridge mode is not supported by H-VPN.")

    companion object { private const val TAG = "HVpnPlatform" }
}
