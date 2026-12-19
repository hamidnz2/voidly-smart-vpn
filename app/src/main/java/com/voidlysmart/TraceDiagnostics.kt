package com.voidlysmart

import android.util.Log

internal enum class TraceDiagnosticEvent {
    RUN_START,
    SNAPSHOT,
    COMPLETED,
    FAILED,
    CANCELLED,
    REMOTE_START,
    REMOTE_SUBMITTED,
    REMOTE_PROVIDER_FINISHED,
    REMOTE_RESULT,
    REMOTE_TIMEOUT,
    REMOTE_FAILED,
    REMOTE_CANCELLED
}

/** Logs only enums, aggregate counts, and elapsed duration; never raw trace data. */
internal object TraceDiagnostics {
    private const val TAG = "VoidlyTrace"

    fun format(event: TraceDiagnosticEvent, measurement: TraceMeasurement, durationMillis: Long): String =
        format(event, measurement.mode, measurement.status, measurement.error, measurement.hops, durationMillis)

    fun format(
        event: TraceDiagnosticEvent,
        mode: TraceMode,
        status: TraceStatus?,
        error: TraceError?,
        hops: List<TraceHop>,
        durationMillis: Long
    ): String {
        val measuredHops = hops.filter { it.index > 0 }
        val answered = measuredHops.count { it.address != null }
        val silent = measuredHops.count { it.address == null }
        val located = measuredHops.count { it.location != null }
        return "event=${event.name} mode=${mode.name} status=${status?.name ?: "NONE"} " +
            "errorCode=${error?.name ?: "NONE"} hopCount=${measuredHops.size} " +
            "answeredCount=$answered silentCount=$silent locationCount=$located " +
            "durationMs=${durationMillis.coerceAtLeast(0L)}"
    }

    fun log(
        event: TraceDiagnosticEvent,
        measurement: TraceMeasurement,
        durationMillis: Long
    ) {
        Log.i(TAG, format(event, measurement, durationMillis))
    }

    fun log(
        event: TraceDiagnosticEvent,
        mode: TraceMode,
        status: TraceStatus?,
        error: TraceError?,
        hops: List<TraceHop>,
        durationMillis: Long
    ) {
        Log.i(TAG, format(event, mode, status, error, hops, durationMillis))
    }
}
