package com.voidlysmart

import android.content.Context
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
    listOf(record.country, record.latitude, record.longitude, record.capturedAtMillis)
        .joinToString("|")

internal fun decodeOrigin(text: String?): OriginRecord? {
    val parts = text?.split('|') ?: return null
    if (parts.size != 4) return null
    val lat = parts[1].toDoubleOrNull() ?: return null
    val lon = parts[2].toDoubleOrNull() ?: return null
    val at = parts[3].toLongOrNull() ?: return null
    if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
    return OriginRecord(parts[0], lat, lon, at)
}

internal object TraceOrigin {
    private const val PREFS = "trace_origin"
    private const val KEY = "pre_connect_origin"

    fun stored(context: Context): OriginRecord? = decodeOrigin(
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
    )

    /**
     * Captures the pre-connect origin. Call ONLY while the VPN is off;
     * bounded timeout, any failure keeps the previous stored origin.
     */
    fun capture(context: Context): OriginRecord? = runCatching {
        val conn = URL("https://1.1.1.1/cdn-cgi/trace")
            .openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = 1800
            conn.readTimeout = 1800
            conn.setRequestProperty("User-Agent", "VoidlySmart")
            if (conn.responseCode != 200) return null
            val text = conn.inputStream.bounded(8192).decodeToString()
            val (ip, country) = parseCloudflareTrace(text) ?: return null
            if (Session.current.value.phase == Phase.Connected) return null
            val location = TraceGeo.locate(context, ip)?.takeIf { it.granularity == TraceLocationGranularity.CITY }
                ?: TraceGeo.locateCountry(context, country) ?: return null
            val record = OriginRecord(
                country, location.latitude, location.longitude,
                System.currentTimeMillis(), location.city.takeIf { location.granularity == TraceLocationGranularity.CITY }
            )
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY, encodeOrigin(record)).apply()
            TraceDebugLog.log("origin captured country=$country (pre-connect, approximate)")
            record
        } finally {
            conn.disconnect()
        }
    }.getOrNull()
}
