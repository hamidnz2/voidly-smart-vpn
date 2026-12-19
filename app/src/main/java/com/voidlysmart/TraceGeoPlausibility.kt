package com.voidlysmart

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** GeoIP coordinates describe approximate city placement, never verified router locations. */
internal object TraceGeoPlausibility {
    private const val EARTH_RADIUS_KM = 6_371.0
    private const val MAX_DISTANCE_PER_RTT_MILLIS_KM = 150.0
    private const val FIXED_DISTANCE_ALLOWANCE_KM = 200.0
    private val gttAmsterdamPattern = Regex("\\.cr\\d+-ams\\d+\\.", RegexOption.IGNORE_CASE)

    /** Windows policy: discard a city GeoIP farther than minRTT*150 + 200 km from the probe. */
    fun isPlausible(
        probe: TraceLocation,
        candidate: TraceLocation,
        minimumRttMillis: Double?
    ): Boolean {
        if (minimumRttMillis == null) return true // Windows does not filter when no RTT sample exists.
        if (!minimumRttMillis.isFinite() || minimumRttMillis < 0.0) return false
        val maximumDistanceKm = minimumRttMillis * MAX_DISTANCE_PER_RTT_MILLIS_KM +
            FIXED_DISTANCE_ALLOWANCE_KM
        return distanceKm(probe, candidate) <= maximumDistanceKm
    }

    /**
     * Apply Remote-only rules to a candidate offline GeoIP result. Pass null when no approved
     * offline DB-IP asset is available; this helper never downloads or looks up an address.
     */
    fun remoteHopLocation(
        address: String,
        resolvedHostname: String?,
        cityGeoIp: TraceLocation?,
        probe: TraceLocation?,
        minimumRttMillis: Double?
    ): TraceLocation? {
        if (address == "1.1.1.1") return null

        val plausibleGeo = cityGeoIp?.takeIf { candidate ->
            probe == null || isPlausible(probe, candidate, minimumRttMillis)
        }
        val hostname = resolvedHostname.orEmpty()
        if (hostname.endsWith(".gtt.net", ignoreCase = true) &&
            gttAmsterdamPattern.containsMatchIn(hostname)
        ) {
            return TraceLocation(
                city = "Amsterdam (rDNS)",
                latitude = 52.37,
                longitude = 4.90,
                quality = TraceLocationQuality.APPROXIMATE,
                granularity = TraceLocationGranularity.CITY
            )
        }
        return plausibleGeo
    }

    private fun distanceKm(first: TraceLocation, second: TraceLocation): Double {
        val lat1 = Math.toRadians(first.latitude)
        val lat2 = Math.toRadians(second.latitude)
        val deltaLat = lat2 - lat1
        val deltaLon = Math.toRadians(second.longitude - first.longitude)
        val a = sin(deltaLat / 2.0) * sin(deltaLat / 2.0) +
            cos(lat1) * cos(lat2) * sin(deltaLon / 2.0) * sin(deltaLon / 2.0)
        return EARTH_RADIUS_KM * 2.0 * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }
}
