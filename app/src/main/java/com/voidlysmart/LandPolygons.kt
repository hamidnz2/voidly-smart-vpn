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
