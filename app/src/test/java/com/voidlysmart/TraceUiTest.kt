package com.voidlysmart

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TraceUiTest {
    @Test fun connectionRouteKeepsSilentHopsAndNeverInventsAnExit() = runBlocking {
        val route = ConnectionRoute(null, "9.9.9.9")
        val city = TraceLocation("Berlin", 52.5, 13.4)
        route.collect({ request ->
            assertEquals(TraceMode.DIRECT, request.mode)
            flow { emit(TraceMeasurement(request.mode, route.endpoint, listOf(
                TraceHop(1, null, null), TraceHop(2, "8.8.8.8", 32.0)), TraceStatus.UNCONFIRMED)) }
        }) { city }
        assertEquals(listOf(null, city), route.measurement.value.hops.map { it.location })
        assertEquals(TraceStatus.UNCONFIRMED, route.measurement.value.status)
        assertTrue(ConnectionRoute(null, "8.8.4.4").measurement.value.hops.isEmpty())
    }


    @Test fun blankRemoteTargetRequiresActivePublicExit() {
        val connected = Status(Phase.Connected, exitIp = "9.9.9.9")
        assertEquals("9.9.9.9", remoteDestination(" ", connected))
        assertEquals(null, remoteDestination("", connected.copy(phase = Phase.Reconnecting)))
        assertEquals(null, remoteDestination("", connected.copy(exitIp = "10.0.0.1")))
        assertEquals("#abcdefgh", remoteDestination("#abcdefgh", Status()))
        assertEquals(null, remoteDestination("#../bad", connected))
        assertEquals(null, remoteDestination("127.0.0.1", connected))
    }

    @Test fun liveWaitStopsAndCannotOverwriteRestoredHistory() = runBlocking {
        val controller = TraceController(engine = { request -> flow {
            emit(TraceMeasurement(request.mode, "1.1.1.1", status = TraceStatus.UNCONFIRMED))
        } })
        controller.start(this, TraceRequest(TraceMode.VPN), repeatWhile = { true })
        withTimeout(5000) { controller.nextRun.first { it == 15 } }
        val past = TraceMeasurement(TraceMode.DIRECT, "example.test", status = TraceStatus.REACHED)
        controller.restore(past)
        kotlinx.coroutines.yield()
        assertEquals(past, controller.measurement.value)
        assertEquals(false, controller.running.value)
        assertEquals(null, controller.nextRun.value)
    }

    @Test fun cityIndexResolvesOnlyCoveredAddresses() {
        val bytes = java.nio.ByteBuffer.allocate(25).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putInt(0x08080800).putInt(0x080808ff).putInt(1)
            .putShort(1200).putShort(-3456).put(4).put("City".toByteArray()).putInt(12).array()
        val index = TraceGeoIndex(bytes)
        assertEquals("City", index.find("8.8.8.8")?.city)
        assertEquals(TraceLocationGranularity.CITY, index.find("8.8.8.8")?.granularity)
        assertEquals(null, index.find("8.8.9.1"))
        assertEquals(null, index.find("10.0.0.1"))
        assertTrue(runCatching { TraceGeo.verifyIndex(bytes.inputStream()) }.isFailure)
    }

    @Test fun requestDefaultsAndValidation() {
        val request = TraceRequest(TraceMode.DIRECT)
        assertEquals(30, request.maxHops)
        assertEquals(TraceRequestPolicy.DEFAULT_TIMEOUT_PER_HOP_MILLIS, request.timeoutPerHopMillis)
        // Canonical model carries no init validation; the engine rejects
        // out-of-range options with INVALID_OPTIONS.
        assertEquals(TraceAddressFamily.ANY, request.addressFamily)
    }

    @Test fun snapshotsReplaceAndReach() = runBlocking {
        val engine: TraceEngine = { request -> flow {
                emit(
                    TraceMeasurement(
                        request.mode, "192.0.2.3",
                        listOf(TraceHop(1, "192.0.2.1", 5.0))
                    )
                )
                emit(
                    TraceMeasurement(
                        request.mode, "192.0.2.3",
                        listOf(
                            TraceHop(1, "192.0.2.1", 5.0),
                            TraceHop(2, null, null),
                            TraceHop(3, "192.0.2.3", 40.0)
                        ),
                        TraceStatus.REACHED
                    )
                )
            }
        }
        val controller = TraceController(engine)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        controller.start(scope, TraceRequest(TraceMode.VPN))
        repeat(100) {
            if (!controller.running.value) return@repeat
            delay(20)
        }
        val result = controller.measurement.value
        assertEquals(TraceStatus.REACHED, result?.status)
        assertEquals(3, result?.hops?.size)
        assertEquals(null, result?.hops?.get(1)?.address)
    }

    @Test fun stopCancelsCollection() = runBlocking {
        var cancelled = false
        val engine: TraceEngine = { request -> flow {
                try {
                    emit(TraceMeasurement(request.mode, "192.0.2.1"))
                    delay(60_000)
                } finally {
                    cancelled = true
                }
            }
        }
        val controller = TraceController(engine)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        controller.start(scope, TraceRequest(TraceMode.DIRECT))
        delay(150)
        controller.stop()
        delay(150)
        assertTrue(cancelled)
        assertEquals(TraceStatus.CANCELLED, controller.measurement.value?.status)
        assertEquals(false, controller.running.value)
    }

    @Test fun missingEngineFailsHonestly() = runBlocking {
        val controller = TraceController(engine = null)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        controller.start(scope, TraceRequest(TraceMode.DIRECT))
        delay(150)
        assertEquals(TraceStatus.FAILED, controller.measurement.value?.status)
    }

    @Test fun remoteCollectsCumulativeAndReplayRoutes() = runBlocking {
        var replayId: String? = null
        val controller = TraceController(
            engine = null,
            remoteTrace = { _, target, _ -> flow {
                emit(TraceMeasurement(TraceMode.REMOTE, target))
                emit(TraceMeasurement(TraceMode.REMOTE, target,
                    listOf(TraceHop(1, "192.0.2.1", 5.0)), TraceStatus.REACHED))
            } },
            remoteReplay = { id -> replayId = id; flow {
                emit(TraceMeasurement(TraceMode.REMOTE, "192.0.2.9",
                    listOf(TraceHop(1, "192.0.2.1", 5.0)), TraceStatus.REACHED))
            } }
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        controller.start(scope, TraceRequest(TraceMode.REMOTE),
            remoteTarget = "192.0.2.9", remoteCity = "Tehran", remoteConsent = true)
        repeat(100) { if (!controller.running.value) return@repeat; delay(20) }
        assertEquals(TraceStatus.REACHED, controller.measurement.value?.status)
        assertEquals(1, controller.measurement.value?.hops?.size)
        controller.start(scope, TraceRequest(TraceMode.REMOTE), remoteTarget = "#abc123")
        repeat(100) { if (!controller.running.value) return@repeat; delay(20) }
        assertEquals("#abc123", replayId)
        assertEquals(TraceStatus.REACHED, controller.measurement.value?.status)
    }

    @Test fun routeCameraFit() {
        assertEquals(null, fitRouteCamera(emptyList()))
        // Single mapped point / same-centroid cluster: modest zoom, no polar.
        val single = fitRouteCamera(listOf(51.16 to 10.45, 51.16 to 10.45))!!
        assertTrue(single.third <= 1.6f)
        val polar = fitRouteCamera(listOf(78.0 to 15.0))!!
        assertTrue(polar.first <= 55.0)
        val fit = fitRouteCamera(listOf(35.0 to 51.0, 50.0 to 8.0))!!
        assertTrue(fit.first in 35.0..50.0)
        assertTrue(fit.second in 8.0..51.0)
        assertTrue(fit.third >= 1f)
        val close = fitRouteCamera(listOf(35.0 to 51.0, 36.0 to 52.0))!!
        assertTrue(close.third > fit.third)
    }

    @Test fun answeredPredicateIsAddressBased() {
        // Stats, rail, rows and globe share this definition (owner test:
        // rail green while rows said No reply).
        assertTrue(TraceHop(2, "192.0.2.2", null).answered)
        assertTrue(!TraceHop(3, null, 12.0).answered)
        assertTrue(TraceHop(0, null, null).answered)
    }

    @Test fun debugLogRedactsCredentials() {
        val out = TraceDebugLog.redact(
            "token=abc123 password: hunter2 https://user:pass@example.com Bearer xyz hop 192.0.2.1"
        )
        assertTrue(!out.contains("abc123") && !out.contains("hunter2"))
        assertTrue(!out.contains("user:pass") && !out.contains("xyz"))
        assertTrue(out.contains("192.0.2.1"))
    }

    @Test fun debugLogRingBufferBounded() {
        TraceDebugLog.clear()
        repeat(TraceDebugLog.MAX_LINES + 50) { TraceDebugLog.log("line $it") }
        assertTrue(TraceDebugLog.snapshot().lines().size <= TraceDebugLog.MAX_LINES)
        TraceDebugLog.clear()
        assertEquals("", TraceDebugLog.snapshot())
    }

    @Test fun centroidsParse() {
        val map = parseCentroids("IR 32.00 53.00\nDE 51.00 9.00\nbad\n")
        assertEquals(2, map.size)
        assertEquals(32.0 to 53.0, map["IR"])
    }

    @Test fun landRingsParseAndClip() {
        val rings = parseLandRings("0.00,0.00 10.00,0.00 10.00,10.00\nbad line\n")
        assertEquals(1, rings.size)
        assertEquals(3, rings[0].size)
        // Square centred on the viewer stays whole; centred opposite vanishes.
        val front = listOf(-10.0 to -10.0, 10.0 to -10.0, 10.0 to 10.0, -10.0 to 10.0)
            .map { (lon, lat) -> toCameraPoint(lon, lat, 0.0, 0.0) }
        assertEquals(4, clipToVisibleHemisphere(front).size)
        val back = front.map { it.copy(z = -it.z) }
        assertEquals(0, clipToVisibleHemisphere(back).size)
        // Half-visible polygon is clipped to the limb, all z >= 0.
        val half = listOf(
            CameraPoint(-0.5, -0.5, 0.5), CameraPoint(0.5, -0.5, -0.5),
            CameraPoint(0.5, 0.5, -0.5), CameraPoint(-0.5, 0.5, 0.5)
        )
        val clipped = clipToVisibleHemisphere(half)
        assertTrue(clipped.isNotEmpty())
        assertTrue(clipped.all { it.z >= 0 })
    }

    @Test fun greatCircleMidpoint() {
        val (lat, lon) = greatCirclePoint(
            TraceLocation("a", 0.0, 0.0),
            TraceLocation("b", 0.0, 90.0),
            0.5
        )
        assertEquals(0.0, lat, 0.001)
        assertEquals(45.0, lon, 0.001)
    }
}

class TraceGlobeClusterTest {
    @Test fun sameCentroidHopsClusterWithoutMovingCoordinates() {
        val de = TraceLocation("Germany", 51.16, 10.45)
        val hops = listOf(
            TraceHop(11, "192.0.2.11", 20.0, TraceLocation("Iran", 32.42, 53.68)),
            TraceHop(12, "192.0.2.12", 30.0, de),
            TraceHop(13, "192.0.2.13", 31.0, de)
        )
        val clusters = clusterLocatedHops(hops)
        assertEquals(2, clusters.size)
        assertEquals(listOf(12, 13), clusters[1].hops.map { it.index })
        assertEquals(51.16, clusters[1].latitude, 0.0)
        assertEquals(10.45, clusters[1].longitude, 0.0)
    }
}

class TraceGlobeLabelConstraintTest {
    @Test fun labelBeyondRightAndBottomEdgeIsClampedInside() {
        // Regression 2026-12-19 crash: zoomed marker at/beyond edge made
        // drawText derive negative maxWidth/maxHeight.
        val tl = safeLabelTopLeft(1050f, 820f, 40f, 20f, 1000f, 800f)!!
        assertEquals(960f, tl.x, 0.001f)
        assertEquals(780f, tl.y, 0.001f)
    }

    @Test fun labelBeyondLeftAndTopEdgeIsClampedInside() {
        val tl = safeLabelTopLeft(-30f, -12f, 40f, 20f, 1000f, 800f)!!
        assertEquals(0f, tl.x, 0.001f)
        assertEquals(0f, tl.y, 0.001f)
    }

    @Test fun labelLargerThanCanvasIsSkipped() {
        assertEquals(null, safeLabelTopLeft(0f, 0f, 1200f, 20f, 1000f, 800f))
        assertEquals(null, safeLabelTopLeft(0f, 0f, 40f, 900f, 1000f, 800f))
    }

    @Test fun exactFitAndNonFiniteAreSafe() {
        val tl = safeLabelTopLeft(500f, 500f, 1000f, 800f, 1000f, 800f)!!
        assertEquals(0f, tl.x, 0.001f)
        assertEquals(0f, tl.y, 0.001f)
        assertEquals(null, safeLabelTopLeft(Float.NaN, 0f, 40f, 20f, 1000f, 800f))
    }
}

class TraceHopOverlayAlphaTest {
    @Test fun activeLineClearNeighboursFade() {
        assertEquals(1f, hopOverlayAlpha(0), 0.001f)
        assertEquals(0.55f, hopOverlayAlpha(-1), 0.001f)
        assertEquals(0.55f, hopOverlayAlpha(1), 0.001f)
        assertEquals(0.28f, hopOverlayAlpha(-2), 0.001f)
        assertEquals(0.28f, hopOverlayAlpha(2), 0.001f)
        assertEquals(0f, hopOverlayAlpha(3), 0.001f)
    }
}

class TraceOriginAnycastTest {
    @Test fun anycastAddressesRecognised() {
        assertTrue(isAnycastAddress("1.1.1.1"))
        assertTrue(isAnycastAddress("1.0.0.1"))
        assertTrue(isAnycastAddress("2606:4700:4700::1111"))
        assertTrue(isAnycastAddress("2606:4700:4700::1001"))
        assertTrue(!isAnycastAddress("8.8.8.8"))
        assertTrue(!isAnycastAddress(null))
    }

    @Test fun cloudflareTraceParsed() {
        val parsed = parseCloudflareTrace("fl=1\nip=203.0.113.7\nloc=IR\ntls=TLSv1.3\n")
        assertEquals("203.0.113.7" to "IR", parsed)
        assertEquals(null, parseCloudflareTrace("loc=IR\n"))
        assertEquals(null, parseCloudflareTrace(""))
    }

    @Test fun originStoreRoundTripAndFallback() {
        val record = OriginRecord("IR", 35.69, 51.39, 123456L, "Tehran")
        assertEquals(record, decodeOrigin(encodeOrigin(record)))
        assertEquals(OriginRecord("IR", 32.0, 53.0, 1L), decodeOrigin("IR|32.0|53.0|1"))
        assertEquals(null, decodeOrigin(null))
        assertEquals(null, decodeOrigin("garbage"))
        assertEquals(null, decodeOrigin("IR|999|53|1"))
    }
}

class TraceStateHolderTest {
    @Test fun holderRetainsModeAndSelection() {
        TraceUiState.mode.value = TraceMode.VPN
        TraceUiState.selectedHop.value = 7
        TraceUiState.live.value = true
        // Simulated tab switch: state is app-level, not composition-local.
        assertEquals(TraceMode.VPN, TraceUiState.mode.value)
        assertEquals(7, TraceUiState.selectedHop.value)
        assertTrue(TraceUiState.live.value)
        TraceUiState.mode.value = TraceMode.DIRECT
        TraceUiState.selectedHop.value = null
        TraceUiState.live.value = false
    }

    @Test fun endpointCityFromHostname() {
        assertEquals("Amsterdam", endpointCityLabel("ams.voidly.ai"))
        assertEquals("Frankfurt", endpointCityLabel("fra.voidly.ai"))
        assertEquals(null, endpointCityLabel("1.1.1.1"))
        assertEquals(null, endpointCityLabel(""))
    }
}


class TraceCurrentLocationTest {
    @Test fun refreshOnlyWhileVpnOff() {
        assertTrue(shouldRefreshCurrentOrigin(Phase.Disconnected))
        assertTrue(shouldRefreshCurrentOrigin(Phase.Failed))
        assertTrue(!shouldRefreshCurrentOrigin(Phase.Connecting))
        assertTrue(!shouldRefreshCurrentOrigin(Phase.Connected))
        assertTrue(!shouldRefreshCurrentOrigin(Phase.Reconnecting))
        assertTrue(!shouldRefreshCurrentOrigin(Phase.Disconnecting))
    }

    @Test fun cameraCentresOriginAtModestZoom() {
        val (lat, lon, zoom) = currentLocationCamera(
            TraceLocation("IR", 32.42, 53.68)
        )
        assertEquals(32.42, lat, 0.001)
        assertEquals(53.68, lon, 0.001)
        assertEquals(1.35f, zoom, 0.001f)
    }

    @Test fun cameraNeverPolar() {
        val (lat, _, _) = currentLocationCamera(
            TraceLocation("AQ", -89.0, 0.0)
        )
        assertEquals(-55.0, lat, 0.001)
    }
}

class TraceOneModeHistoryTest {
    @Test fun internalModeFollowsConnection() {
        assertEquals(TraceMode.DIRECT, internalTraceMode(Phase.Disconnected))
        assertEquals(TraceMode.VPN, internalTraceMode(Phase.Connected))
        assertEquals(TraceMode.DIRECT, internalTraceMode(Phase.Connecting))
    }

    @Test fun historyRoundTrip() {
        val entry = historyEntry(
            123L, OriginRecord("IR", 32.42, 53.68, 100L), "Amsterdam",
            TraceMeasurement(
                TraceMode.DIRECT, "ams.voidly.ai",
                hops = listOf(
                    TraceHop(1, "192.0.2.1", 10.0, TraceLocation("IR", 32.42, 53.68)),
                    TraceHop(2, null, null)
                ),
                status = TraceStatus.UNCONFIRMED
            )
        )
        val decoded = decodeHistory(encodeHistory(listOf(entry)))
        assertEquals(1, decoded.size)
        assertEquals("Amsterdam", decoded[0].destination)
        assertEquals("IR", decoded[0].originCountry)
        assertEquals(1, decoded[0].answered)
        assertEquals(1, decoded[0].mapped)
        assertEquals(TraceStatus.UNCONFIRMED, decoded[0].measurement.status)
        assertEquals("192.0.2.1", decoded[0].measurement.hops[0].address)
    }
}

class TraceMaskTest {
    @Test fun windowsMasking() {
        assertEquals("8.8.••.••", maskAddress("8.8.8.8"))
        assertEquals("192.168.••.••", maskAddress("192.168.1.20"))
        assertEquals("2606:4700:••:••", maskAddress("2606:4700:4700::1111"))
        assertEquals(null, maskAddress(null))
        assertEquals("ams.voidly.ai", maskAddress("ams.voidly.ai"))
    }
}
