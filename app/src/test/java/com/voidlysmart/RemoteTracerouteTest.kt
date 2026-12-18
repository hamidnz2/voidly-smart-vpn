package com.voidlysmart

import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteTracerouteTest {
    private val measurementId = "probe_12345678"
    private val createdAt = "2026-12-18T18:30:00Z"

    private fun remote(transport: RemoteTracerouteTransport) =
        RemoteTraceroute(
            transport,
            0L,
            elapsedRealtimeMillis = { 1_000L },
            diagnosticLogger = { _, _, _, _, _, _ -> }
        )

    @Test fun replayIsGetOnlyAndEmitsCumulativePlayback() = runBlocking {
        val transport = FakeTransport(record())
        val snapshots = remote(transport).replay("#$measurementId").toList()

        assertEquals(0, transport.createCount)
        assertEquals(listOf(measurementId), transport.getIds)
        assertEquals(listOf(0, 1, 2, 3, 4, 4), snapshots.map { it.hops.size })
        val result = snapshots.last()
        assertEquals(TraceStatus.REACHED, result.status)
        assertEquals("8.8.8.8", result.target)
        assertEquals(measurementId, result.remoteMeasurementId)
        assertEquals(13335, result.remoteOriginAsn)
        assertEquals(TraceLocationQuality.REPORTED, result.hops[0].location?.quality)
        assertEquals(TraceLocationGranularity.PROBE, result.hops[0].location?.granularity)
        assertEquals(1_797_618_600_000L, result.hops[0].observedAtEpochMillis)
        assertEquals(3.0, result.hops[1].rttMillis!!, 0.0001)
        assertEquals(2.0, result.hops[1].minimumRttMillis!!, 0.0001)
        assertNull(result.hops[1].location)
        assertEquals("Amsterdam (rDNS)", result.hops[2].location?.city)
        assertEquals("xe-0.cr12-ams3.gtt.net", result.hops[2].resolvedHostname)
        assertNull(result.hops[3].address)
        assertNull(result.hops[3].rttMillis)
    }

    @Test fun malformedReplayIdFailsWithoutAnyNetworkRequest() = runBlocking {
        val transport = FakeTransport(record())
        val result = remote(transport).replay("#bad/id").last()

        assertEquals(TraceStatus.FAILED, result.status)
        assertEquals(TraceError.INVALID_TARGET, result.error)
        assertEquals(0, transport.createCount)
        assertTrue(transport.getIds.isEmpty())
    }

    @Test fun freshProbeRequiresConsentAndPostsOnlyAfterApproval() = runBlocking {
        val deniedTransport = FakeTransport(record("London"))
        val denied = remote(deniedTransport)
            .trace("London", "8.8.8.8", publicConsent = false).last()
        assertEquals(TraceStatus.FAILED, denied.status)
        assertEquals(0, deniedTransport.createCount)

        val approvedTransport = FakeTransport(record("London"))
        val approved = remote(approvedTransport)
            .trace("London", "8.8.8.8", publicConsent = true).last()
        assertEquals(TraceStatus.REACHED, approved.status)
        assertEquals(1, approvedTransport.createCount)
        assertEquals(listOf(measurementId), approvedTransport.getIds)
        assertEquals("8.8.8.8", approvedTransport.createdPayload?.getString("target"))
    }

    @Test fun invalidIpv6ResponderCannotBecomeAnsweredOrConfirmTarget() = runBlocking {
        val result = remote(FakeTransport(record(hops = JSONArray().put(
            JSONObject().put("resolvedAddress", "2001:db8::1")
                .put("timings", JSONArray().put(JSONObject().put("rtt", 1.0)))
        )))).replay(measurementId).last()

        assertEquals(TraceStatus.UNCONFIRMED, result.status)
        assertFalse(result.hops.drop(1).any { it.address != null })
        assertNull(result.hops[1].rttMillis)
    }

    @Test fun replayRejectsNonPublicIpv4Target() = runBlocking {
        val result = remote(FakeTransport(record(target = "10.0.0.1")))
            .replay(measurementId).last()

        assertEquals(TraceStatus.FAILED, result.status)
        assertEquals(TraceError.INVALID_TARGET, result.error)
    }

    @Test fun replayRejectsOverlongHopArrayInsteadOfTruncatingIt() = runBlocking {
        val tooManyHops = JSONArray().apply {
            repeat(41) { put(JSONObject().put("resolvedAddress", "8.8.8.8")) }
        }
        val result = remote(FakeTransport(record(hops = tooManyHops)))
            .replay(measurementId).last()

        assertEquals(TraceStatus.FAILED, result.status)
        assertEquals(TraceError.NETWORK_ERROR, result.error)
    }

    private fun record(
        city: String = "Amsterdam",
        target: String = "8.8.8.8",
        hops: JSONArray = JSONArray()
            .put(JSONObject().put("resolvedAddress", "1.1.1.1")
                .put("resolvedHostname", "edge.cr1-ams1.gtt.net")
                .put("timings", JSONArray().put(JSONObject().put("rtt", 2.0))
                    .put(JSONObject().put("rtt", 4.0))))
            .put(JSONObject().put("resolvedAddress", "8.8.8.8")
                .put("resolvedHostname", "xe-0.cr12-ams3.gtt.net")
                .put("timings", JSONArray().put(JSONObject().put("rtt", 2.0))
                    .put(JSONObject().put("rtt", 6.0))))
            .put(JSONObject().put("resolvedAddress", "2001:db8::2")
                .put("timings", JSONArray().put(JSONObject().put("rtt", 9.0))))
    ): JSONObject = JSONObject()
        .put("id", measurementId)
        .put("type", "traceroute")
        .put("status", "finished")
        .put("target", target)
        .put("createdAt", createdAt)
        .put("results", JSONArray().put(
            JSONObject()
                .put("probe", JSONObject()
                    .put("city", city)
                    .put("latitude", 52.37)
                    .put("longitude", 4.90)
                    .put("asn", 13335))
                .put("result", JSONObject()
                    .put("status", "finished")
                    .put("hops", hops))
        ))

    private inner class FakeTransport(private val record: JSONObject) : RemoteTracerouteTransport {
        var createCount = 0
        var createdPayload: JSONObject? = null
        val getIds = mutableListOf<String>()

        override fun create(payload: JSONObject): JSONObject {
            createCount++
            createdPayload = payload
            return JSONObject().put("id", measurementId)
        }

        override fun get(id: String): JSONObject {
            getIds += id
            return record
        }
    }
}
