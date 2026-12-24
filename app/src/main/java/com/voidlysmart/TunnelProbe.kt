package com.voidlysmart

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.InetSocketAddress
import java.net.Socket

// A completed probe with no reply is different from a pending first measurement.
data class TunnelProbe(val ms: Long?, val lastSuccess: Long? = ms) {
    val retryAfterMs get() = if (ms == null) 10_000L else 30_000L
    val displayMs get() = ms ?: lastSuccess
    val label get() = if (ms == null) R.string.last_probe else R.string.ms
}

// The caller owns a separate history for each engine attempt, including failover.
internal fun TunnelProbe?.recordProbe(sample: Long?) =
    TunnelProbe(sample, sample ?: this?.lastSuccess)

internal fun measureTcp(socket: Socket, target: InetSocketAddress): Long = socket.use {
    val start = System.nanoTime()
    it.connect(target, 1800)
    ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1)
}

internal fun ConnectivityManager.probeTunnel(): Long? {
    try {
        val network = activeNetwork ?: return null
        if (getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != true)
            return null
        val resolvers = getLinkProperties(network)?.dnsServers.orEmpty()
        for (ip in resolvers.take(4)) {
            try {
                val ms = measureTcp(network.socketFactory.createSocket(), InetSocketAddress(ip, 53))
                return ms
            } catch (_: java.io.IOException) { continue }
        }
    } catch (_: Exception) { /* Network changed or inaccessible. */ }
    return null
}

// Never fall back to the physical network if split routing excludes this app.
internal fun ConnectivityManager.vpnExitIp(): String? = try {
    val vpn = activeNetwork
    val caps = vpn?.let { getNetworkCapabilities(it) }
    if (vpn == null || caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != true ||
        (android.os.Build.VERSION.SDK_INT >= 30 && caps.ownerUid != android.os.Process.myUid())) {
        null
    } else {
        val conn = vpn.openConnection(java.net.URL("https://1.1.1.1/cdn-cgi/trace")) as javax.net.ssl.HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 3000
            conn.readTimeout = 3000
            conn.useCaches = false
            if (conn.responseCode != 200) null else {
                val ip = parseCloudflareTrace(conn.inputStream.bounded(8192).decodeToString())?.first
                ip?.takeIf { RemoteTraceroute.isPublicIpv4(it) && activeNetwork == vpn &&
                    getNetworkCapabilities(vpn)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
            }
        } finally { conn.disconnect() }
    }
} catch (_: Exception) { null }
