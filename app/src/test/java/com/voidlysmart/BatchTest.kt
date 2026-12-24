package com.voidlysmart

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class BatchTest {
    @Test fun powerOnlyProvisionsOnConfirmedEmptyStore() {
        val server = Server("s", "Server", byteArrayOf(), false)
        assertEquals(PowerAction.Wait, powerAction(null, null, Status()))
        assertEquals(PowerAction.GetProfiles, powerAction(emptyList(), null, Status()))
        assertEquals(PowerAction.Choose, powerAction(listOf(server), null, Status()))
        assertEquals(PowerAction.Toggle, powerAction(listOf(server), server, Status()))
        assertEquals(PowerAction.Toggle, powerAction(null, null, Status(Phase.Reconnecting)))
    }

    @Test fun flagsAndGaps() {
        assertEquals("🇩🇪",flag("DE"))
        assertEquals("🌐",flag(null))
        val data = byteArrayOf(0,0,0,0,45,45, 1,0,0,0,65,85, 1,0,1,0,45,45)
        assertEquals("AU",countryAt(data,byteArrayOf(1,0,0,-1)))
        assertNull(countryAt(data,byteArrayOf(1,0,1,0)))
        val v6 = ByteArray(16) + byteArrayOf(74,80)
        assertEquals("JP",countryAt(v6,ByteArray(16)))
        assertEquals(15,places.size)
    }
    @Test fun skipValidRegionsAndStopOnLimit() = runBlocking {
        val today = Instant.parse("2026-12-01T00:00:00Z")
        val row = Server("0", "Voidly eu-west-1 2026-12-02",byteArrayOf(),false,
            voidlyRegion = "eu-west-1", expiresAt = today.plusSeconds(86400).toEpochMilli())
        val current = currentRegions(listOf(row),today)
        assertTrue(currentRegions(listOf(row),today.plusSeconds(86400)).isEmpty())
        val calls = mutableListOf<String>()
        val states = mutableListOf<BatchState>()
        fetchBatch(listOf("eu-west-1","a","a","b","c"),current,{false},{ states.add(it) },{}) {
            calls.add(it)
            if (it == "b") throw IssuanceError(429)
            it
        }
        assertEquals(listOf("a","b"),calls)
        assertEquals(BatchState(2,4,1,1,false,R.string.issue_limit),states.last())
    }
    @Test fun cancellationAndReroute() = runBlocking {
        var stop = false
        val calls = mutableListOf<String>()
        fetchBatch(listOf("a","b","c"),emptySet(),{stop},{},{stop=true}) {
            calls.add(it)
            "b"
        }
        assertEquals(listOf("a"),calls)
    }
}
