package com.voidlysmart

import kotlin.math.*

internal data class SurfaceSpan(val start: Float, val end: Float, val land: Boolean)

/**
 * Intersect a straight map leg with the same even-odd rings used by HomeMap.
 * In coordinates along the leg, each crossing flips the surface. Adjacent
 * countries share edges, so coincident crossings cancel rather than creating
 * spurious coastal markers. Fractions are independent of camera position.
 */
internal class RouteSurface(rings: List<List<Pair<Double, Double>>>) {
    private class Ring(val points: List<Pair<Double, Double>>) {
        val west = points.minOf { it.first }
        val east = points.maxOf { it.first }
        val south = points.minOf { it.second }
        val north = points.maxOf { it.second }
    }
    private val polygons = rings.map(::Ring)

    fun spans(a: TraceLocation, b: TraceLocation): List<SurfaceSpan> {
        val dx = relativeLon(b.longitude, a.longitude)
        val dy = b.latitude - a.latitude
        val length2 = dx*dx + dy*dy
        if (length2 < 1e-12 || polygons.isEmpty()) return emptyList()
        val west = a.longitude + min(0.0, dx)
        val east = a.longitude + max(0.0, dx)
        val crossings = mutableListOf<Double>()
        for (ring in polygons) {
            if (ring.north < min(a.latitude,b.latitude) || ring.south > max(a.latitude,b.latitude)) continue
            for (shift in -360..360 step 360) {
                if (ring.east + shift < west || ring.west + shift > east) continue
                var x = ring.points.last().first + shift - a.longitude
                var y = ring.points.last().second - a.latitude
                var side = dx*y - dy*x
                for ((lon,lat) in ring.points) {
                    val u = lon + shift - a.longitude
                    val v = lat - a.latitude
                    val next = dx*v - dy*u
                    if ((side > 0) != (next > 0)) {
                        val t = side / (side - next)
                        crossings.add(((x + t*(u-x))*dx + (y + t*(v-y))*dy) / length2)
                    }
                    x = u
                    y = v
                    side = next
                }
            }
        }
        crossings.sort()
        val result = mutableListOf<SurfaceSpan>()
        var start = 0f
        var land = false
        fun append(end: Float) {
            if (end <= start) return
            val last = result.lastOrNull()
            if (last?.land == land) result[result.lastIndex] = last.copy(end=end)
            else result.add(SurfaceSpan(start, end, land))
            start = end
        }
        for (t in crossings) {
            if (t >= 1.0) break
            append(t.toFloat().coerceAtLeast(0f))
            land = !land
        }
        append(1f)
        return result
    }
}
