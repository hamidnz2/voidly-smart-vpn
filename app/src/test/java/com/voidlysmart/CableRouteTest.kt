package com.voidlysmart

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.cos
import kotlin.math.hypot

class CableRouteTest {
    private val rings = parseLandRings(File("src/main/assets/countries110.txt").readText())
    private val router = CableRouter(rings)
    private val surface = RouteSurface(rings)

    private fun loc(lon: Double, lat: Double) = TraceLocation("test", lat, lon)

    /** Fraction of routed length over land, by the same spans the UI colors. */
    private fun landFraction(path: List<Pair<Double, Double>>): Double {
        var land = 0.0
        var total = 0.0
        for ((p, q) in path.zipWithNext()) {
            val stretch = cos(Math.toRadians((p.second + q.second) / 2)).coerceAtLeast(0.35)
            val length = hypot((q.first - p.first) * stretch, q.second - p.second)
            val from = loc(relativeLon(p.first, 0.0), p.second)
            val to = loc(relativeLon(q.first, 0.0), q.second)
            val spans = surface.spans(from, to)
            val landShare = if (spans.isEmpty()) 1.0
                else spans.filter { it.land }.sumOf { (it.end - it.start).toDouble() }
            land += length * landShare
            total += length
        }
        return if (total == 0.0) 1.0 else land / total
    }

    private fun pathLength(path: List<Pair<Double, Double>>): Double =
        path.zipWithNext().sumOf { (p, q) ->
            val stretch = cos(Math.toRadians((p.second + q.second) / 2)).coerceAtLeast(0.35)
            hypot((q.first - p.first) * stretch, q.second - p.second)
        }

    @Test fun tehranToAmsterdamFollowsLandCorridor() {
        val path = router.route(loc(51.4, 35.7), loc(4.9, 52.4))
        assertEquals(51.4, path.first().first, 1e-9)
        assertEquals(4.9, path.last().first, 1e-9)
        // Mostly terrestrial cable; only short sea crossings, if any.
        assertTrue("land fraction ${landFraction(path)}", landFraction(path) > 0.8)
        val straight = hypot((51.4 - 4.9) * cos(Math.toRadians(44.0)), 52.4 - 35.7)
        assertTrue("detour ${pathLength(path) / straight}", pathLength(path) < straight * 1.7)
    }

    @Test fun transOceanLegIsMostlySubmarineCable() {
        // Tokyo -> San Francisco must cross the Pacific, not wander over Asia.
        val path = router.route(loc(139.7, 35.7), loc(-122.4, 37.8))
        assertTrue("land fraction ${landFraction(path)}", landFraction(path) < 0.35)
        val straight = hypot(97.9 * cos(Math.toRadians(36.0)), 2.1)
        assertTrue("detour ${pathLength(path) / straight}", pathLength(path) < straight * 1.5)
    }

    @Test fun islandLegCrossesSeaDirectly() {
        // London -> Paris: short Channel crossing, land on both sides.
        val path = router.route(loc(-0.1, 51.5), loc(2.35, 48.85))
        val fraction = landFraction(path)
        assertTrue("land fraction $fraction", fraction in 0.4..0.98)
    }

    @Test fun dateLineLegStaysShort() {
        // Fiji -> Samoa across the antimeridian.
        val path = router.route(loc(178.4, -17.8), loc(-171.8, -13.8))
        assertTrue(path.all { it.first in 170.0..195.0 })
        assertTrue(pathLength(path) < 25.0)
    }

    @Test fun noCoastlineFallsBackToStraightSegment() {
        val path = CableRouter(emptyList()).route(loc(0.0, 0.0), loc(10.0, 5.0))
        assertEquals(2, path.size)
    }

    @Test fun wrongContinentHopIsDropped() {
        val tehran = TraceLocation("Tehran", 35.69, 51.39)
        val amsterdam = TraceLocation("Amsterdam", 52.37, 4.90)
        val singapore = TraceLocation("Singapore", 1.35, 103.82)
        // GeoIP errors seen on device: Australia on the way to Amsterdam,
        // the US on the way to Singapore.
        assertTrue(!plausibleHop(tehran, amsterdam, TraceLocation("Sydney", -33.87, 151.21)))
        assertTrue(!plausibleHop(tehran, singapore, TraceLocation("Denver", 39.74, -104.99)))
        assertTrue(plausibleHop(tehran, amsterdam, TraceLocation("Frankfurt", 50.11, 8.68)))
        assertTrue(plausibleHop(tehran, singapore, TraceLocation("Dubai", 25.20, 55.27)))
    }

    @Test fun failedRecaptureKeepsLastKnownOrigin() {
        val known = OriginRecord("IR", 35.7, 51.4, 1L, "Tehran")
        val newer = OriginRecord("NL", 52.4, 4.9, 2L, "Amsterdam")
        assertSame(known, retainOrigin(known, null))
        assertSame(newer, retainOrigin(known, newer))
        assertNull(retainOrigin(null, null))
    }
}
