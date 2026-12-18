package com.voidlysmart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TraceDiagnosticsTest {
    @Test fun formatterIncludesOnlyEnumsCountsAndDuration() {
        val measurement = TraceMeasurement(
            mode = TraceMode.REMOTE,
            target = "trace-target.example.test",
            hops = listOf(
                TraceHop(0, null, null, TraceLocation("Probe City", 12.345678, -98.765432)),
                TraceHop(1, "203.0.113.77", 13.5, TraceLocation("Hop City", 33.123456, -44.654321)),
                TraceHop(2, null, null)
            ),
            status = TraceStatus.UNCONFIRMED,
            remoteOrigin = "Remote Probe City"
        )

        val line = TraceDiagnostics.format(
            TraceDiagnosticEvent.REMOTE_RESULT,
            measurement,
            durationMillis = 9_876L
        )

        assertEquals(
            "event=REMOTE_RESULT mode=REMOTE status=UNCONFIRMED errorCode=NONE " +
                "hopCount=2 answeredCount=1 silentCount=1 locationCount=1 durationMs=9876",
            line
        )
        assertTrue(line.contains("errorCode=NONE"))
        assertFalse(line.contains("203.0.113.77"))
        assertFalse(line.contains("trace-target.example.test"))
        assertFalse(line.contains("Probe City"))
        assertFalse(line.contains("Hop City"))
        assertFalse(line.contains("Remote Probe City"))
        assertFalse(line.contains("12.345678"))
        assertFalse(line.contains("-98.765432"))
        assertFalse(line.contains("33.123456"))
        assertFalse(line.contains("-44.654321"))

        val failureLine = TraceDiagnostics.format(
            TraceDiagnosticEvent.FAILED,
            measurement.copy(status = TraceStatus.FAILED, error = TraceError.NETWORK_ERROR),
            durationMillis = 9_876L
        )
        assertTrue(failureLine.contains("status=FAILED errorCode=NETWORK_ERROR"))
        assertFalse(failureLine.contains("trace-target.example.test"))
    }
}
