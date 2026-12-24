package com.voidlysmart

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class RouteSurfaceTest {
    private fun loc(x: Double, y: Double = 0.0) = TraceLocation("test",y,x)
    private fun box(a: Double, b: Double) = listOf(a to -1.0, b to -1.0, b to 1.0, a to 1.0)

    @Test fun sharedCountryBordersAreNotCoasts() {
        val surface = RouteSurface(listOf(box(-2.0,0.0), box(0.0,2.0)))
        val crossing = surface.spans(loc(-4.0),loc(4.0))
        assertEquals(listOf(SurfaceSpan(0f,.25f,false), SurfaceSpan(.25f,.75f,true),
            SurfaceSpan(.75f,1f,false)), crossing)
        assertEquals(listOf(SurfaceSpan(0f,1f,true)),surface.spans(loc(-1.0),loc(1.0)))
        assertTrue(surface.spans(loc(0.0),loc(0.0)).isEmpty())
        assertTrue(RouteSurface(emptyList()).spans(loc(0.0),loc(1.0)).isEmpty())
    }

    @Test fun dateLineUsesShortLegInBothDirections() {
        val surface = RouteSurface(listOf(box(179.0,180.0),box(-180.0,-179.0)))
        for (x in listOf(-178.0,178.0)) {
            val spans = surface.spans(loc(x),loc(-x))
            assertEquals(SurfaceSpan(.25f,.75f,true),spans[1])
            assertEquals(3,spans.size)
        }
    }

    @Test fun blackSeaCrossingUsesBundledMap() {
        val surface = RouteSurface(parseLandRings(File("src/main/assets/countries110.txt").readText()))
        val spans = surface.spans(loc(26.0,43.0),loc(44.0,42.0))
        assertTrue(spans.first().land && spans.last().land)
        assertTrue(spans.any { !it.land && it.start < .5f && it.end > .5f })
        assertEquals(0f,spans.first().start)
        assertEquals(1f,spans.last().end)
        assertTrue(spans.zipWithNext().all { (a,b) -> a.end==b.start && a.land!=b.land })
    }
}
