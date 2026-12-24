package com.voidlysmart

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import java.net.HttpURLConnection
import java.net.URL

/**
 * Pre-connect origin (owner decision 2026-12-19, Windows parity: the
 * Windows "Map origin via Cloudflare before connecting" toggle).
 *
 * Before the tunnel starts, one HTTPS request to Cloudflare's trace
 * endpoint returns the public IP and its country; only the country and
 * its approximate centroid are stored locally (never the IP, no
 * credentials, no device IDs). Failure leaves the origin unknown; it is
 * never fabricated from the first hop.
 */
internal data class OriginRecord(
    val country: String,
    val latitude: Double,
    val longitude: Double,
    val capturedAtMillis: Long,
    val city: String? = null
)

/** Known anycast addresses: GeoIP country is meaningless for these. */
internal fun isAnycastAddress(address: String?): Boolean =
    address?.trim()?.lowercase() in setOf(
        "1.1.1.1", "1.0.0.1",
        "2606:4700:4700::1111", "2606:4700:4700::1001"
    )

/** Parses Cloudflare /cdn-cgi/trace key=value lines; returns (ip, country). */
internal fun parseCloudflareTrace(text: String): Pair<String, String>? {
    val fields = text.lineSequence().mapNotNull { line ->
        val i = line.indexOf('=')
        if (i <= 0) null else line.substring(0, i).trim() to line.substring(i + 1).trim()
    }.toMap()
    val ip = fields["ip"]?.takeIf { it.isNotBlank() } ?: return null
    val loc = fields["loc"]?.takeIf { it.length == 2 } ?: return null
    return ip to loc.uppercase()
}

internal fun encodeOrigin(record: OriginRecord): String =
    listOf(record.country, record.latitude, record.longitude, record.capturedAtMillis,
        record.city?.replace('|', ' ') ?: "")
        .joinToString("|")

internal fun decodeOrigin(text: String?): OriginRecord? {
    val parts = text?.split('|') ?: return null
    if (parts.size !in 4..5) return null
    val lat = parts[1].toDoubleOrNull() ?: return null
    val lon = parts[2].toDoubleOrNull() ?: return null
    val at = parts[3].toLongOrNull() ?: return null
    if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
    return OriginRecord(parts[0], lat, lon, at, parts.getOrNull(4)?.takeIf { it.isNotBlank() })
}

internal fun ConnectivityManager.directNetwork(): Network? {
    val net = activeNetwork ?: return null
    val caps = getNetworkCapabilities(net) ?: return null
    return net.takeIf {
        !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}

internal fun originCity(country: String, localCountry: String?, location: TraceLocation?): TraceLocation? =
    location?.takeIf { it.granularity == TraceLocationGranularity.CITY && country == localCountry }

internal object TraceOrigin {
    private data class Sample(val network: Network, val at: Long, val origin: OriginRecord)
    @Volatile private var recent: Sample? = null

    private const val PREFS = "trace_origin"
    private const val KEY = "pre_connect_origin"

    fun stored(context: Context): OriginRecord? = decodeOrigin(
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
    )

    /**
     * Captures the pre-connect origin. Call ONLY while the VPN is off;
     * bounded timeout, any failure keeps the previous stored origin.
     */
    fun capture(context: Context, expected: Network? = null): OriginRecord? = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val network = cm.directNetwork() ?: return null
        if ((expected != null && network != expected) || Session.current.value.phase == Phase.Connected) return null
        recent?.takeIf { it.network == network && SystemClock.elapsedRealtime() - it.at in 0L..300_000L }
            ?.let { return it.origin }
        val conn = network.openConnection(URL("https://1.1.1.1/cdn-cgi/trace")) as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = 1800
            conn.readTimeout = 1800
            conn.setRequestProperty("User-Agent", "VoidlySmart")
            if (conn.responseCode != 200) return null
            val text = conn.inputStream.bounded(8192).decodeToString()
            val (ip, country) = parseCloudflareTrace(text) ?: return null
            if (Session.current.value.phase == Phase.Connected || cm.directNetwork() != network) return null
            val location = originCity(country, Countries.lookup(context, ip, ""), TraceGeo.locate(context, ip))
                ?: TraceGeo.locateCountry(context, country) ?: return null
            val record = OriginRecord(
                country, location.latitude, location.longitude,
                System.currentTimeMillis(), location.city.takeIf { location.granularity == TraceLocationGranularity.CITY }
            )
            recent = Sample(network, SystemClock.elapsedRealtime(), record)
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY, encodeOrigin(record)).apply()
            TraceDebugLog.log("origin captured country=$country (pre-connect, approximate)")
            record
        } finally {
            conn.disconnect()
        }
    }.getOrNull()
}
