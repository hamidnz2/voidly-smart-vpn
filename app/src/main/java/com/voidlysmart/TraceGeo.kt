package com.voidlysmart

import android.content.Context
import java.util.Locale

/**
 * Offline hop geolocation for the globe.
 *
 * Country comes from the app's bundled country4/country6 tables (the same
 * offline data the server list uses); the plotted point is that country's
 * centroid from assets/country-centroids.txt (ODbL, see
 * CENTROIDS-LICENSE.txt). It is explicitly approximate country-level
 * positioning, never presented as the hop's real location. Private,
 * loopback and unknown addresses stay unlocated.
 */
internal fun parseCentroids(text: String): Map<String, Pair<Double, Double>> =
    text.lineSequence().mapNotNull { line ->
        val parts = line.trim().split(' ')
        if (parts.size != 3) {
            null
        } else {
            val lat = parts[1].toDoubleOrNull()
            val lon = parts[2].toDoubleOrNull()
            if (lat == null || lon == null) null else parts[0] to (lat to lon)
        }
    }.toMap()

internal object TraceGeo {
    @Volatile
    private var centroids: Map<String, Pair<Double, Double>>? = null

    @Synchronized
    private fun centroids(context: Context): Map<String, Pair<Double, Double>> =
        centroids ?: runCatching {
            context.assets.open("country-centroids.txt").bufferedReader().use {
                parseCentroids(it.readText())
            }
        }.getOrDefault(emptyMap()).also { centroids = it }

    /** Preloads the offline tables off the main thread. */
    fun warmUp(context: Context) {
        centroids(context)
        Countries.warmUp(context)
    }

    fun locate(context: Context, address: String): TraceLocation? {
        // Anycast (1.1.1.1 etc.): country GeoIP points at a registration
        // centroid (e.g. Australia), not the answering node. Unknown.
        if (isAnycastAddress(address)) return null
        val code = Countries.lookup(context, address, "") ?: return null
        return locateCountry(context, code)
    }

    /** Approximate country centroid for a known country code, or null. */
    fun locateCountry(context: Context, code: String): TraceLocation? {
        val (lat, lon) = centroids(context)[code.uppercase()] ?: return null
        val name = Locale.Builder().setRegion(code).build()
            .getDisplayCountry(Locale.ENGLISH)
            .ifBlank { code }
        return TraceLocation(city = name, latitude = lat, longitude = lon)
    }
}
