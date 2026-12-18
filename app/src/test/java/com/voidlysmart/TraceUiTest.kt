package com.voidlysmart

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TraceUiTest {

    @Test fun requestDefaultsAndValidation() {
        val request = TraceRequest(TraceMode.DIRECT, "192.0.2.1")
        assertEquals(30, request.maxHops)
        assertEquals(1500L, request.timeoutPerHopMs)
        try {
            TraceRequest(TraceMode.DIRECT, " ")
            fail("blank target must be rejected")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    @Test fun snapshotsReplaceAndReach() = runBlocking {
        val engine = object : LocalTracerouteEngine {
            override fun trace(request: TraceRequest): Flow<TraceMeasurement> = flow {
                emit(
                    TraceMeasurement(
                        request.mode, request.target,
                        listOf(TraceHop(1, "192.0.2.1", 5.0))
                    )
                )
                emit(
                    TraceMeasurement(
                        request.mode, request.target,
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
        controller.start(scope, TraceRequest(TraceMode.VPN, "192.0.2.3"))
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
        val engine = object : LocalTracerouteEngine {
            override fun trace(request: TraceRequest): Flow<TraceMeasurement> = flow {
                try {
                    emit(TraceMeasurement(request.mode, request.target))
                    delay(60_000)
                } finally {
                    cancelled = true
                }
            }
        }
        val controller = TraceController(engine)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        controller.start(scope, TraceRequest(TraceMode.DIRECT, "192.0.2.1"))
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
        controller.start(scope, TraceRequest(TraceMode.DIRECT, "192.0.2.1"))
        delay(150)
        assertEquals(TraceStatus.FAILED, controller.measurement.value?.status)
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
