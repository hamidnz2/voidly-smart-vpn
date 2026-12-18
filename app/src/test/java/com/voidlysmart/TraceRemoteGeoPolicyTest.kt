package com.voidlysmart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TraceRemoteGeoPolicyTest {
    private val origin = TraceLocation(
        "Probe", 52.37, 4.90,
        TraceLocationQuality.REPORTED,
        TraceLocationGranularity.PROBE
    )

    @Test fun keepsPlausibleCityAndRejectsImpossibleRemoteGeoIp() {
        val plausible = TraceLocation(
            "Nearby", 53.0, 5.0,
            TraceLocationQuality.APPROXIMATE,
            TraceLocationGranularity.CITY
        )
        val impossible = TraceLocation(
            "Far away", -33.9, 151.2,
            TraceLocationQuality.APPROXIMATE,
            TraceLocationGranularity.CITY
        )

        assertTrue(TraceGeoPlausibility.isPlausible(origin, plausible, 1.0))
        assertTrue(TraceGeoPlausibility.isPlausible(origin, impossible, null))
        assertNull(TraceGeoPlausibility.remoteHopLocation(
            "8.8.8.8", "edge.example.net", impossible, origin, 1.0
        ))
    }

    @Test fun gttReverseDnsSuppliesOnlyApproximateAmsterdamHint() {
        val location = TraceGeoPlausibility.remoteHopLocation(
            "8.8.8.8", "xe-0.cr12-ams3.gtt.net", null, origin, 1.0
        )

        assertEquals("Amsterdam (rDNS)", location?.city)
        assertEquals(52.37, location?.latitude)
        assertEquals(4.90, location?.longitude)
        assertEquals(TraceLocationQuality.APPROXIMATE, location?.quality)
        assertEquals(TraceLocationGranularity.CITY, location?.granularity)
    }

    @Test fun cloudflareResolverIsNeverGeoLocated() {
        val claimed = TraceLocation("Some city", 0.0, 0.0)
        assertNull(TraceGeoPlausibility.remoteHopLocation(
            "1.1.1.1", "edge.cr1-ams1.gtt.net", claimed, origin, 1.0
        ))
    }
}
