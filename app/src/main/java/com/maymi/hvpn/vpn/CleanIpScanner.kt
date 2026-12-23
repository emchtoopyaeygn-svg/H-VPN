package com.maymi.hvpn.vpn

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Measures TCP-connect + authenticated TLS-handshake latency against candidate
 * Cloudflare/CDN edge IPs. Connects to the literal IP (never DNS-resolves it),
 * but sends the original hostname as SNI and verifies the certificate against it.
 *
 * A candidate is "working" only if both TCP and TLS complete successfully.
 */
class CleanIpScanner(
    private val concurrency: Int = DEFAULT_CONCURRENCY,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val maxExpandedAddresses: Int = DEFAULT_MAX_EXPANDED_ADDRESSES,
    private val sslSocketFactory: SSLSocketFactory =
        SSLSocketFactory.getDefault() as SSLSocketFactory
) {
    data class Result(
        val ip: String,
        /** Elapsed time for TCP connect plus TLS handshake. */
        val latencyMs: Long
    )

    init {
        require(concurrency in 1..256) { "concurrency must be between 1 and 256" }
        require(timeoutMs in 100L..30_000L) { "timeoutMs must be between 100 and 30000" }
        require(maxExpandedAddresses in 1..65_536) {
            "maxExpandedAddresses must be between 1 and 65536"
        }
    }

    /**
     * Accepts individual IPv4/IPv6 literals and IPv4/IPv6 CIDRs.
     * Large CIDRs are rejected rather than unexpectedly scanning huge networks.
     */
    suspend fun scan(
        candidates: List<String>,
        targetServerName: String,
        port: Int = DEFAULT_PORT
    ): List<Result> {
        require(candidates.isNotEmpty()) { "At least one candidate IP or CIDR is required." }
        require(port in 1..65535) { "port must be between 1 and 65535" }
        val sniHost = targetServerName.trim().removePrefix("[").removeSuffix("]")
        require(sniHost.isNotBlank() && !isIpLiteral(sniHost)) {
            "targetServerName must be the original domain name used for TLS/SNI."
        }

        val ips = expandCandidates(candidates).distinct()
        require(ips.isNotEmpty()) { "No candidate IP addresses were supplied." }

        val semaphore = Semaphore(concurrency)
        return coroutineScope {
            ips.map { ip ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        probe(ip, sniHost, port)
                    }
                }
            }.awaitAll()
                .filterNotNull()
                .sortedWith(compareBy<Result> { it.latencyMs }.thenBy { it.ip })
        }
    }

    /** Returns the fastest authenticated TLS-working candidate, or null. */
    suspend fun findBestIp(
        candidates: List<String>,
        targetServerName: String,
        port: Int = DEFAULT_PORT
    ): String? = scan(candidates, targetServerName, port).firstOrNull()?.ip

    /** Returns the fastest result including its measured latency. */
    suspend fun findBestResult(
        candidates: List<String>,
        targetServerName: String,
        port: Int = DEFAULT_PORT
    ): Result? = scan(candidates, targetServerName, port).firstOrNull()

    private suspend fun probe(ip: String, sniHost: String, port: Int): Result? {
        return try {
            withTimeoutOrNull(timeoutMs) {
                withContext(Dispatchers.IO) {
                    val startedAt = System.nanoTime()
                    val address = parseIpLiteral(ip)
                    val tcpSocket = Socket()
                    var tlsSocket: SSLSocket? = null
                    try {
                        tcpSocket.tcpNoDelay = true
                        tcpSocket.connect(
                            InetSocketAddress(address, port),
                            timeoutMs.toInt()
                        )

                        val elapsedAfterConnect = elapsedMillis(startedAt)
                        val remaining = (timeoutMs - elapsedAfterConnect).coerceAtLeast(1L)
                        tcpSocket.soTimeout = remaining.toInt()

                        tlsSocket = sslSocketFactory.createSocket(
                            tcpSocket,
                            sniHost,
                            port,
                            true
                        ) as SSLSocket
                        tlsSocket.soTimeout = remaining.toInt()

                        val parameters: SSLParameters = tlsSocket.sslParameters
                        parameters.serverNames = listOf(SNIHostName(sniHost))
                        // Enforce certificate hostname verification; do not accept
                        // a TLS endpoint merely because it completed a handshake.
                        parameters.endpointIdentificationAlgorithm = "HTTPS"
                        tlsSocket.sslParameters = parameters
                        tlsSocket.startHandshake()

                        val elapsed = elapsedMillis(startedAt)
                        if (elapsed > timeoutMs) null else Result(ip, elapsed)
                    } finally {
                        closeQuietly(tlsSocket)
                        if (tlsSocket == null) closeQuietly(tcpSocket)
                    }
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Unreachable, TLS alert, or certificate mismatch => not working.
            null
        }
    }

    private fun expandCandidates(candidates: List<String>): List<String> {
        val result = LinkedHashSet<String>()
        for (entry in candidates) {
            val value = entry.trim()
            require(value.isNotEmpty()) { "Candidate IP entries must not be blank." }
            if ('/' in value) {
                val expanded = expandCidr(value)
                require(result.size + expanded.size <= maxExpandedAddresses) {
                    "Candidate list exceeds the configured scan limit ($maxExpandedAddresses IPs)."
                }
                result.addAll(expanded)
            } else {
                result.add(parseIpLiteral(value).hostAddress.removeBrackets())
                require(result.size <= maxExpandedAddresses) {
                    "Candidate list exceeds the configured scan limit ($maxExpandedAddresses IPs)."
                }
            }
        }
        return result.toList()
    }

    private fun expandCidr(cidr: String): List<String> {
        val addressText = cidr.substringBefore('/')
        val prefix = cidr.substringAfter('/', "").toIntOrNull()
            ?: throw IllegalArgumentException("Invalid CIDR prefix: $cidr")
        val address = parseIpLiteral(addressText)
        val bytes = address.address
        val totalBits = bytes.size * 8
        require(prefix in 0..totalBits) { "Invalid CIDR prefix: $cidr" }

        val hostBits = totalBits - prefix
        require(hostBits < 63) {
            "CIDR $cidr is too large; provide a narrower range."
        }
        val count = 1L shl hostBits
        require(count <= maxExpandedAddresses.toLong()) {
            "CIDR $cidr expands to $count addresses; limit is $maxExpandedAddresses."
        }

        val addressValue = BigInteger(1, bytes)
        val hostMask = if (hostBits == 0) BigInteger.ZERO
            else BigInteger.ONE.shiftLeft(hostBits).subtract(BigInteger.ONE)
        val network = addressValue.andNot(hostMask)
        return (0 until count).map { offset ->
            val value = network.add(BigInteger.valueOf(offset))
            val raw = value.toByteArray()
            val normalized = ByteArray(bytes.size)
            val copyStart = (raw.size - normalized.size).coerceAtLeast(0)
            val copyLength = minOf(raw.size, normalized.size)
            System.arraycopy(raw, copyStart, normalized, normalized.size - copyLength, copyLength)
            InetAddress.getByAddress(normalized).hostAddress.removeBrackets()
        }
    }

    private fun parseIpLiteral(value: String): InetAddress {
        val host = value.trim().removePrefix("[").removeSuffix("]")
        require(isIpLiteral(host)) { "Only literal IP addresses are allowed: $value" }
        return InetAddress.getByName(host)
    }

    private fun isIpLiteral(value: String): Boolean {
        if (value.contains(':')) return value.matches(Regex("^[0-9a-fA-F:.]+$"))
        if (!value.matches(Regex("^[0-9.]+$"))) return false
        val parts = value.split('.')
        return parts.size == 4 && parts.all { it.toIntOrNull()?.let { n -> n in 0..255 } == true }
    }

    private fun elapsedMillis(startNanos: Long): Long =
        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

    private fun String.removeBrackets(): String = substringBefore('%')

    private fun closeQuietly(closeable: Closeable?) {
        try { closeable?.close() } catch (_: Exception) { /* best effort */ }
    }

    companion object {
        const val DEFAULT_PORT = 443
        const val DEFAULT_TIMEOUT_MS = 1_500L
        const val DEFAULT_CONCURRENCY = 20
        const val DEFAULT_MAX_EXPANDED_ADDRESSES = 4_096
    }
}
