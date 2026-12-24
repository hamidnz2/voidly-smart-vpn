package com.voidlysmart

import java.util.PriorityQueue
import kotlin.math.*

/** Longitude difference from [center], wrapped to [-180, 180). */
internal fun relativeLon(lon: Double, center: Double) = (lon - center + 540.0) % 360.0 - 180.0

/**
 * Estimated cable path between two map points: a terrestrial cable corridor
 * on land and a direct submarine-cable crossing at sea. This is a routing
 * estimate over the bundled coastline, not a real physical cable.
 *
 * A* over a coarse lon/lat grid. Land cells cost 1 per degree, water cells
 * cost [WATER_COST], so the path stays on land where a land corridor exists
 * and crosses water only where that is much shorter, like a submarine cable
 * landing. The grid polyline is simplified and lightly corner-cut so it hugs
 * the geography instead of following a decorative arc.
 */
internal class CableRouter(rings: List<List<Pair<Double, Double>>>) {
    private class Ring(val points: List<Pair<Double, Double>>) {
        val west = points.minOf { it.first }
        val east = points.maxOf { it.first }
        val south = points.minOf { it.second }
        val north = points.maxOf { it.second }
    }
    private val polygons = rings.map(::Ring)
    private val cache = HashMap<Long, List<Pair<Double, Double>>>()

    /** True when (lon, lat) is inside any land ring (union of countries). */
    internal fun isLand(lon: Double, lat: Double): Boolean {
        val x = relativeLon(lon, 0.0)
        for (ring in polygons) {
            if (x < ring.west || x > ring.east || lat < ring.south || lat > ring.north) continue
            var inside = false
            var prev = ring.points.last()
            for (point in ring.points) {
                if ((point.second > lat) != (prev.second > lat)) {
                    val crossX = point.first +
                        (lat - point.second) / (prev.second - point.second) * (prev.first - point.first)
                    if (x < crossX) inside = !inside
                }
                prev = point
            }
            if (inside) return true
        }
        return false
    }

    /**
     * Routed polyline from [a] to [b] as (lon, lat) pairs. Longitude is
     * unwrapped relative to [a] so antimeridian legs stay short; callers
     * project with [relativeLon]. Falls back to the straight segment when
     * there is no coastline data.
     */
    fun route(a: TraceLocation, b: TraceLocation): List<Pair<Double, Double>> {
        val start = a.longitude to a.latitude
        val end = (a.longitude + relativeLon(b.longitude, a.longitude)) to b.latitude
        if (polygons.isEmpty() || hypot(end.first - start.first, end.second - start.second) < 1e-9) {
            return listOf(start, end)
        }
        val key = cacheKey(start, end)
        synchronized(cache) { cache[key]?.let { return it } }
        val routed = search(start, end)
        synchronized(cache) { if (cache.size < 256) cache[key] = routed }
        return routed
    }

    private fun cacheKey(a: Pair<Double, Double>, b: Pair<Double, Double>): Long {
        fun q(v: Double) = (v * 20).roundToLong() + 7200
        return ((q(a.first) * 16384 + q(a.second)) * 16384 + q(b.first)) * 16384 + q(b.second)
    }

    private fun search(start: Pair<Double, Double>, end: Pair<Double, Double>): List<Pair<Double, Double>> {
        val midLat = (start.second + end.second) / 2
        val stretch = cos(Math.toRadians(midLat)).coerceAtLeast(0.35)
        val span = max(abs(end.first - start.first) * stretch, abs(end.second - start.second))
        // Trans-ocean legs follow a direct submarine cable instead of an
        // implausible overland detour around the ocean (e.g. via Bering).
        val waterCost = if (span > 60.0) 1.05 else WATER_COST
        var step = (span / 120).coerceIn(0.3, 1.0)
        val margin = max(6.0, span * 0.35)
        var west = min(start.first, end.first) - margin / stretch
        var east = max(start.first, end.first) + margin / stretch
        var south = (min(start.second, end.second) - margin).coerceAtLeast(-82.0)
        var north = (max(start.second, end.second) + margin).coerceAtMost(85.0)
        // Keep the grid bounded on a phone even for trans-ocean legs.
        while ((east - west) / step * ((north - south) / step) > 90_000) step *= 1.25
        val cols = ((east - west) / step).roundToInt().coerceAtLeast(2) + 1
        val rows = ((north - south) / step).roundToInt().coerceAtLeast(2) + 1
        east = west + (cols - 1) * step
        north = south + (rows - 1) * step

        fun nodeLon(col: Int) = west + col * step
        fun nodeLat(row: Int) = south + row * step
        fun nearest(p: Pair<Double, Double>): Int {
            val col = ((p.first - west) / step).roundToInt().coerceIn(0, cols - 1)
            val row = ((p.second - south) / step).roundToInt().coerceIn(0, rows - 1)
            return row * cols + col
        }
        val from = nearest(start)
        val goal = nearest(end)
        if (from == goal) return listOf(start, end)

        val land = BooleanArray(cols * rows) { isLand(nodeLon(it % cols), nodeLat(it / cols)) }
        val goalCol = goal % cols
        val goalRow = goal / cols
        fun heuristic(node: Int): Double {
            val dx = (node % cols - goalCol) * step * stretch
            val dy = (node / cols - goalRow) * step
            return hypot(dx, dy)
        }
        val cost = DoubleArray(cols * rows) { Double.POSITIVE_INFINITY }
        val parent = IntArray(cols * rows) { -1 }
        val closed = BooleanArray(cols * rows)
        val open = PriorityQueue<Pair<Double, Int>>(compareBy { it.first })
        cost[from] = 0.0
        open.add(heuristic(from) to from)
        var reached = false
        while (open.isNotEmpty()) {
            val node = open.poll()!!.second
            if (closed[node]) continue
            closed[node] = true
            if (node == goal) { reached = true; break }
            val col = node % cols
            val row = node / cols
            for (dc in -1..1) for (dr in -1..1) {
                if (dc == 0 && dr == 0) continue
                val nc = col + dc
                val nr = row + dr
                if (nc !in 0 until cols || nr !in 0 until rows) continue
                val next = nr * cols + nc
                if (closed[next]) continue
                val dist = step * hypot(dc * stretch, dr.toDouble())
                // Average surface of both cells: entering water is expensive,
                // leaving it is too, so crossings stay short and direct.
                val surface = ((if (land[node]) 1.0 else waterCost) +
                    (if (land[next]) 1.0 else waterCost)) / 2
                val tentative = cost[node] + dist * surface
                if (tentative < cost[next]) {
                    cost[next] = tentative
                    parent[next] = node
                    open.add(tentative + heuristic(next) to next)
                }
            }
        }
        if (!reached) return listOf(start, end)
        val grid = mutableListOf<Pair<Double, Double>>()
        var node = goal
        while (node != -1) {
            grid.add(nodeLon(node % cols) to nodeLat(node / cols))
            node = parent[node]
        }
        grid.reverse()
        val raw = listOf(start) + grid + listOf(end)
        return chaikin(simplify(raw, step * 0.55, stretch))
    }

    /** Douglas-Peucker in locally scaled degrees; keeps coastal detours. */
    private fun simplify(
        points: List<Pair<Double, Double>>, epsilon: Double, stretch: Double
    ): List<Pair<Double, Double>> {
        if (points.size < 3) return points
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.lastIndex] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.add(0 to points.lastIndex)
        while (stack.isNotEmpty()) {
            val (first, last) = stack.removeLast()
            val a = points[first]
            val b = points[last]
            val dx = (b.first - a.first) * stretch
            val dy = b.second - a.second
            val length = hypot(dx, dy)
            var farthest = -1
            var farthestDist = epsilon
            for (i in first + 1 until last) {
                val px = (points[i].first - a.first) * stretch
                val py = points[i].second - a.second
                val dist = if (length < 1e-12) hypot(px, py)
                    else abs(dx * py - dy * px) / length
                if (dist > farthestDist) { farthestDist = dist; farthest = i }
            }
            if (farthest >= 0) {
                keep[farthest] = true
                stack.add(first to farthest)
                stack.add(farthest to last)
            }
        }
        return points.filterIndexed { index, _ -> keep[index] }
    }

    /** Two Chaikin passes: softens grid corners without inventing an arc. */
    private fun chaikin(points: List<Pair<Double, Double>>): List<Pair<Double, Double>> {
        var current = points
        repeat(2) {
            if (current.size < 3) return current
            val out = mutableListOf(current.first())
            for ((a, b) in current.zipWithNext()) {
                out.add((a.first * 0.75 + b.first * 0.25) to (a.second * 0.75 + b.second * 0.25))
                out.add((a.first * 0.25 + b.first * 0.75) to (a.second * 0.25 + b.second * 0.75))
            }
            out.add(current.last())
            current = out
        }
        return current
    }

    companion object {
        /** Water is this many times as expensive as land per degree. */
        internal const val WATER_COST = 3.5
    }
}

/** A failed or pending origin recapture never erases the last known origin. */
internal fun retainOrigin(current: OriginRecord?, captured: OriginRecord?): OriginRecord? =
    captured ?: current

/**
 * GeoIP sometimes places a transit hop on the wrong continent (anycast or
 * stale data). A hop whose detour makes the trip implausibly long compared
 * with origin->exit is dropped from the map, so one bad record cannot drag
 * the whole route across the world. The hop still shows in the replies list.
 */
internal fun plausibleHop(origin: TraceLocation, exit: TraceLocation, hop: TraceLocation): Boolean {
    val direct = haversineKm(origin, exit)
    val via = haversineKm(origin, hop) + haversineKm(hop, exit)
    return via <= direct * 1.6 + 1500.0
}

internal fun haversineKm(a: TraceLocation, b: TraceLocation): Double {
    val dLat = Math.toRadians(b.latitude - a.latitude)
    val dLon = Math.toRadians(b.longitude - a.longitude)
    val s = kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) +
        kotlin.math.cos(Math.toRadians(a.latitude)) * kotlin.math.cos(Math.toRadians(b.latitude)) *
        kotlin.math.sin(dLon / 2) * kotlin.math.sin(dLon / 2)
    return 6371.0 * 2 * kotlin.math.atan2(kotlin.math.sqrt(s), kotlin.math.sqrt(1 - s))
}
