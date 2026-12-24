package com.voidlysmart

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.InetAddress

class IpScopeTest {
    @Test fun privateAndSharedAreNotPublic() {
        for (ip in listOf("10.0.0.1", "172.16.5.4", "172.31.255.1", "192.168.1.1", "fd00::1", "fc12:3456::1"))
            assertEquals(ip, IpScope.PRIVATE, ipScope(ip))
        assertEquals(IpScope.SHARED_CGNAT, ipScope("100.64.0.1"))
        assertEquals(IpScope.SHARED_CGNAT, ipScope("100.127.255.254"))
        for (ip in listOf("127.0.0.1", "169.254.1.1", "::1", "fe80::1"))
            assertEquals(ip, IpScope.LOCAL, ipScope(ip))
        for (ip in listOf("224.0.0.1", "192.0.2.1", "198.51.100.1", "203.0.113.1", "2001:db8::1"))
            assertEquals(ip, IpScope.RESERVED, ipScope(ip))
    }

    @Test fun publicStaysPublic() {
        for (ip in listOf("8.8.8.8", "172.32.0.1", "100.128.0.1", "192.169.0.1",
            "198.51.101.1", "203.0.114.1", "2606:4700:4700::1111"))
            assertEquals(ip, IpScope.PUBLIC, ipScope(ip))
        assertEquals(IpScope.PRIVATE, ipScope("::ffff:192.168.0.1"))
        assertEquals(IpScope.UNKNOWN, ipScope("example.com"))
        assertEquals(IpScope.UNKNOWN, ipScope(null))
        assertEquals(IpScope.UNKNOWN, ipScope("999.1.1.1"))
    }

    @Test fun everyCountryInTablesHasCentroid() {
        val centroids = parseCentroids(File("src/main/assets/country-centroids.txt").readText())
        for ((version, size) in listOf(4 to 4, 6 to 16)) {
            val data = File("src/main/assets/country$version.bin").readBytes()
            val stride = size + 2
            val codes = (0 until data.size / stride).map {
                data.decodeToString(it * stride + size, (it + 1) * stride)
            }.toSet() - "--"
            val missing = codes - centroids.keys
            assertTrue("country$version missing centroids: $missing", missing.isEmpty())
        }
    }
}

class TraceStopPolicyTest {
    @Test fun anyAnswerFromTargetMeansReached() {
        val target = InetAddress.getByName("203.0.114.7")
        assertTrue(TraceStopPolicy.isDestination("203.0.114.7", target))
        assertFalse(TraceStopPolicy.isDestination("203.0.114.8", target))
        assertFalse(TraceStopPolicy.isDestination(null, target))
        val target6 = InetAddress.getByName("2606:4700:4700::1111")
        assertTrue(TraceStopPolicy.isDestination("2606:4700:4700:0:0:0:0:1111", target6))
    }

    @Test fun silentTailStopsButMidRouteGapsDoNot() {
        fun hop(index: Int, answered: Boolean) =
            TraceHop(index, if (answered) "8.8.8.8" else null, if (answered) 10.0 else null)
        val midGap = (1..5).map { hop(it, it <= 2) }
        assertFalse(TraceStopPolicy.silentRunExhausted(midGap))
        val silentTail = (1..12).map { hop(it, it <= 4) }
        assertTrue(TraceStopPolicy.silentRunExhausted(silentTail))
        val allSilent = (1..12).map { hop(it, false) }
        assertFalse(TraceStopPolicy.silentRunExhausted(allSilent))
    }
}
