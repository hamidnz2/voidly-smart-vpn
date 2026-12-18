package com.voidlysmart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TraceTimingPolicyTest {
    @Test fun windowsDefaultsAreExplicitAndHopCeilingIsThirty() {
        val request = TraceRequest(TraceMode.DIRECT)
        assertEquals(30, request.maxHops)
        assertEquals(1_100, request.timeoutPerHopMillis)
        assertTrue(TraceRequestPolicy.isValid(1, 100))
        assertTrue(TraceRequestPolicy.isValid(30, 5_000))
        assertFalse(TraceRequestPolicy.isValid(0, 1_100))
        assertFalse(TraceRequestPolicy.isValid(31, 1_100))
        assertFalse(TraceRequestPolicy.isValid(30, 99))
        assertFalse(TraceRequestPolicy.isValid(30, 5_001))
    }

    @Test fun delayMatchesWindowsMinimumStartSpacingAndTenMillisecondFloor() {
        assertEquals(260L, TraceTimingPolicy.delayBeforeNextProbe(0L))
        assertEquals(160L, TraceTimingPolicy.delayBeforeNextProbe(100L))
        assertEquals(10L, TraceTimingPolicy.delayBeforeNextProbe(260L))
        assertEquals(10L, TraceTimingPolicy.delayBeforeNextProbe(900L))
    }
}
