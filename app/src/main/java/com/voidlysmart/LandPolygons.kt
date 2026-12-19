package com.voidlysmart

import kotlin.math.cos
import kotlin.math.sin

/**
 * Natural Earth 110m land polygons (public domain, see
 * assets/LAND-LICENSE.txt) for the traceroute globe. No TeleGeography cable
 * data is included, per the coordination decisions.
 *
 * A ring is a list of (longitude, latitude) pairs.
 */
internal fun parseLandRings(text: String): List<List<Pair<Double, Double>>> =
    text.lineSequence()
        .filter { it.isNotBlank() }
        .map { line ->
            line.split(' ').mapNotNull { token ->
                val parts = token.split(',')
                if (parts.size != 2) {
                    null
                } else {
                    val lon = parts[0].toDoubleOrNull()
                    val lat = parts[1].toDoubleOrNull()
                    if (lon == null || lat == null) null else lon to lat
                }
            }
        }
        .filter { it.size >= 3 }
        .toList()

/** Point in camera space: x right, y up, z toward the viewer. */
internal data class CameraPoint(val x: Double, val y: Double, val z: Double)

internal fun toCameraPoint(
    longitude: Double,
    latitude: Double,
    centerLat: Double,
    centerLon: Double
): CameraPoint {
    val lat = Math.toRadians(latitude)
    val dLon = Math.toRadians(longitude - centerLon)
    val lat0 = Math.toRadians(centerLat)
    return CameraPoint(
        x = cos(lat) * sin(dLon),
        y = cos(lat0) * sin(lat) - sin(lat0) * cos(lat) * cos(dLon),
        z = sin(lat0) * sin(lat) + cos(lat0) * cos(lat) * cos(dLon)
    )
}

/**
 * Sutherland–Hodgman clip of a polygon against the visible hemisphere
 * (z >= 0), so landmasses end cleanly at the globe limb instead of
 * wrapping across the disc.
 */
internal fun clipToVisibleHemisphere(polygon: List<CameraPoint>): List<CameraPoint> {
    if (polygon.isEmpty()) return emptyList()
    val output = mutableListOf<CameraPoint>()
    var previous = polygon.last()
    for (current in polygon) {
        val currentInside = current.z >= 0
        val previousInside = previous.z >= 0
        if (currentInside != previousInside) {
            val t = previous.z / (previous.z - current.z)
            output.add(
                CameraPoint(
                    x = previous.x + (current.x - previous.x) * t,
                    y = previous.y + (current.y - previous.y) * t,
                    z = 0.0
                )
            )
        }
        if (currentInside) output.add(current)
        previous = current
    }
    return output
}

/**
 * Camera fit for a found route: centre on the mean direction of the located
 * hops and zoom so the whole path fits the disc. Returns
 * (centerLat, centerLon, zoom), or null with fewer than two points.
 */
internal fun fitRouteCamera(
    locations: List<Pair<Double, Double>>
): Triple<Double, Double, Float>? {
    if (locations.isEmpty()) return null
    val distinct = locations.distinctBy {
        Math.round(it.first * 20) to Math.round(it.second * 20)
    }
    if (distinct.size == 1) {
        // Single mapped point/cluster: centre it at a modest zoom instead
        // of over-zooming a zero-length route (owner device test).
        val (lat, lon) = distinct.single()
        return Triple(lat.coerceIn(-55.0, 55.0), lon, 1.6f)
    }
    var x = 0.0
    var y = 0.0
    var z = 0.0
    for ((lat, lon) in locations) {
        val la = Math.toRadians(lat)
        val lo = Math.toRadians(lon)
        x += cos(la) * cos(lo)
        y += cos(la) * sin(lo)
        z += sin(la)
    }
    val norm = kotlin.math.sqrt(x * x + y * y + z * z)
    if (norm < 1e-9) return null
    x /= norm; y /= norm; z /= norm
    val centerLat = Math.toDegrees(kotlin.math.asin(z))
    val centerLon = Math.toDegrees(kotlin.math.atan2(y, x))
    var maxAngle = 0.0
    for ((lat, lon) in locations) {
        val la = Math.toRadians(lat)
        val lo = Math.toRadians(lon)
        val dot = (x * cos(la) * cos(lo) + y * cos(la) * sin(lo) + z * sin(la))
            .coerceIn(-1.0, 1.0)
        maxAngle = maxOf(maxAngle, kotlin.math.acos(dot))
    }
    val padded = maxAngle + Math.toRadians(8.0)
    // Cap zoom: same-country centroid clusters must not fill the screen,
    // and never frame a polar camera for a temperate route.
    val zoom = (0.92 / sin(padded)).toFloat().coerceIn(0.9f, 3.2f)
    return Triple(centerLat.coerceIn(-60.0, 60.0), centerLon, zoom)
}
