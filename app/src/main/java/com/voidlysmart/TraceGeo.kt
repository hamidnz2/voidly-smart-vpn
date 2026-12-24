package com.voidlysmart

import android.content.Context
import java.util.Locale
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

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
    // Optional December 2026 Windows index. Verify the entire file before mapping it.
    private const val CITY_SIZE = 50_062_058L
    private const val CITY_SHA = "fe0da630f6d24e89da268e543d429bc981892aeb263cd69e7d554e181f424271"
    private const val NAME = "GeoIPv4.bin"
    @Volatile private var cities: TraceGeoIndex? = null
    val enabled get() = cities != null

    internal fun verifyIndex(input: InputStream, output: java.io.OutputStream? = null) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(65536)
        var total = 0L
        while (true) {
            val count = input.read(buf)
            if (count < 0) break
            total += count
            require(total <= CITY_SIZE)
            digest.update(buf, 0, count)
            output?.write(buf, 0, count)
        }
        require(total == CITY_SIZE && digest.digest().joinToString("") { "%02x".format(it) } == CITY_SHA)
    }

    @Synchronized fun install(context: Context, input: InputStream) {
        val temp = File.createTempFile("cities", ".tmp", context.filesDir)
        try {
            temp.outputStream().use { verifyIndex(input, it) }
            val index = TraceGeoIndex.map(temp)
            check(temp.renameTo(File(context.filesDir, NAME)))
            cities = index
        } finally { temp.delete() }
    }

    @Synchronized private fun loadCities(context: Context) {
        val file = File(context.filesDir, NAME)
        if (cities != null) return
        if (!file.isFile) {
            try {
                context.assets.open(NAME).use { install(context, it) }
            } catch (_: Exception) { /* Default builds use country tables until an import. */ }
            return
        }
        try {
            file.inputStream().use { verifyIndex(it) }
            cities = TraceGeoIndex.map(file)
        } catch (_: Exception) { /* Country lookup still works without this optional file. */ }
    }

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
        loadCities(context)
    }

    fun locate(context: Context, address: String): TraceLocation? {
        // Anycast (1.1.1.1 etc.): country GeoIP points at a registration
        // centroid (e.g. Australia), not the answering node. Unknown.
        if (isAnycastAddress(address)) return null
        // Private/CGNAT/local/reserved responders have no public location.
        if (ipScope(address) != IpScope.PUBLIC) return null
        cities?.find(address)?.let { return it }
        val code = Countries.lookup(context, address, "") ?: return null
        return locateCountry(context, code)
    }

    /** Approximate country centroid for a known country code, or null. */
    fun locateCountry(context: Context, code: String): TraceLocation? {
        val (lat, lon) = centroids(context)[code.uppercase()] ?: return null
        val name = Locale.Builder().setRegion(code).build()
            .getDisplayCountry(Locale.ENGLISH)
            .ifBlank { code }
        return TraceLocation(city = name, latitude = lat, longitude = lon,
            granularity = TraceLocationGranularity.COUNTRY)
    }
}
