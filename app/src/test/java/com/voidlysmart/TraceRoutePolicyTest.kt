package com.voidlysmart

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TraceRoutePolicyTest {
    private fun prefix(address: String, bits: Int, unicast: Boolean = true) =
        TracePrefixRoute(InetAddress.getByName(address).address, bits, unicast)

    private fun target(address: String) = InetAddress.getByName(address).address

    @Test fun ipv4UsesMostSpecificRouteAndRejectsUnreachableSplitRoute() {
        val routes = listOf(
            prefix("0.0.0.0", 0),
            prefix("10.0.0.0", 8, unicast = false)
        )
        assertTrue(TraceRoutePolicy.isRouted(routes, target("8.8.8.8")))
        assertFalse(TraceRoutePolicy.isRouted(routes, target("10.4.5.6")))
        assertFalse(TraceRoutePolicy.isRouted(emptyList(), target("8.8.8.8")))

        val moreSpecificAllowed = routes + prefix("10.4.0.0", 16)
        assertTrue(TraceRoutePolicy.isRouted(moreSpecificAllowed, target("10.4.5.6")))
    }

    @Test fun ipv6RoutesAreMatchedWithoutCrossingAddressFamilies() {
        val routes = listOf(
            prefix("::", 0),
            prefix("2001:db8::", 32, unicast = false)
        )
        assertTrue(TraceRoutePolicy.isRouted(routes, target("2001:4860:4860::8888")))
        assertFalse(TraceRoutePolicy.isRouted(routes, target("2001:db8::1")))
        assertFalse(TraceRoutePolicy.isRouted(routes, target("192.0.2.1")))
    }

    @Test fun unansweredHopRemainsEmptyRatherThanInvented() {
        val hop = TraceHop(index = 4, address = null, rttMillis = null)
        val result = TraceMeasurement(TraceMode.VPN, "203.0.113.1", listOf(hop), TraceStatus.UNCONFIRMED)
        assertEquals(TraceStatus.UNCONFIRMED, result.status)
        assertNull(result.hops.single().address)
        assertNull(result.hops.single().rttMillis)
    }

    @Test fun optionsAreBounded() {
        assertEquals(
            TraceRequest(TraceMode.DIRECT, maxHops = 30, timeoutPerHopMillis = 1_100,
                addressFamily = TraceAddressFamily.ANY),
            TraceRequest(TraceMode.DIRECT)
        )
        assertTrue(TraceError.TIMEOUT in TraceError.entries)
        assertTrue(TraceError.INVALID_OPTIONS in TraceError.entries)
    }
}
