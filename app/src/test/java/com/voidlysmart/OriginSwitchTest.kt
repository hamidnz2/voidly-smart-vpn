package com.voidlysmart

import org.junit.Assert.*
import org.junit.Test

class OriginSwitchTest {
    @Test fun onlySwitchCurrentLiveAttemptToAnotherProfile() {
        for (phase in Phase.entries) {
            val state = Status(phase, "first")
            assertEquals(phase in listOf(Phase.Connecting, Phase.Reconnecting, Phase.Connected),
                state.canSwitch("first", "second"))
            assertFalse(state.canSwitch("old", "second"))
            assertFalse(state.canSwitch("first", "first"))
            assertFalse(state.canSwitch("first", ""))
            assertFalse(state.canSwitch("first", null))
        }
    }

    @Test fun previousSydneyExitCannotOverrideIranianNetwork() {
        val sydney = TraceLocation("Sydney", -33.87, 151.21, granularity = TraceLocationGranularity.CITY)
        assertNull(originCity("IR", "AU", sydney))
        assertNull(originCity("IR", null, sydney))
        assertEquals(sydney, originCity("AU", "AU", sydney))
    }

    @Test fun retryWhenOnlyExitOrUnknownRoutersHaveAnswered() {
        val peer = "203.0.113.1"
        val endpoint = TraceHop(3, peer, 100.0, TraceLocation("Sydney", -33.87, 151.21))
        val unknown = TraceHop(1, "10.0.0.1", 1.0)
        val route = TraceMeasurement(TraceMode.DIRECT, peer, listOf(unknown, endpoint), TraceStatus.REACHED)
        assertTrue(route.needsRetry(peer))
        val transit = TraceHop(2, "192.0.2.1", 45.0, TraceLocation("Dubai", 25.2, 55.27))
        assertFalse(route.copy(hops = listOf(unknown, transit, endpoint)).needsRetry(peer))
        assertFalse(route.copy(status = TraceStatus.FAILED, error = TraceError.NETWORK_CHANGED).needsRetry(peer))
    }
}
