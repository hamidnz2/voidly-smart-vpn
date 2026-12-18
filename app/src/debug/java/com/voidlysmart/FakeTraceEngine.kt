package com.voidlysmart

import androidx.compose.runtime.Composable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * DEBUG-ONLY sample engine for developing and testing the traceroute UI
 * before Cue's network engine lands. It lives in the debug source set, so
 * this sample data can never enter a release build or the real app mode.
 * Addresses are from the documentation range 192.0.2.0/24 (TEST-NET-1).
 */
class FakeTraceEngine : LocalTracerouteEngine {
    override fun trace(request: TraceRequest): Flow<TraceMeasurement> = flow {
        val sample = listOf(
            TraceHop(0, null, null, TraceLocation("Sample origin", 35.69, 51.42)),
            TraceHop(1, "192.0.2.1", 4.2, TraceLocation("Sample Tehran", 35.72, 51.40)),
            TraceHop(2, null, null),
            TraceHop(3, "192.0.2.3", 38.5, TraceLocation("Sample Istanbul", 41.01, 28.98)),
            TraceHop(4, "192.0.2.4", 71.9, TraceLocation("Sample Frankfurt", 50.11, 8.68)),
            TraceHop(5, "192.0.2.5", 96.3, TraceLocation("Sample Amsterdam", 52.37, 4.90))
        )
        val collected = mutableListOf<TraceHop>()
        for (hop in sample) {
            if (hop.index > request.maxHops) break
            delay(700)
            collected.add(hop)
            val last = hop == sample.last() || hop.index == request.maxHops
            emit(
                TraceMeasurement(
                    mode = request.mode,
                    target = request.target,
                    hops = collected.toList(),
                    status = if (last) TraceStatus.REACHED else TraceStatus.RUNNING
                )
            )
        }
    }
}

/** Debug-only entry point so the UI can be exercised with sample data. */
@Composable
fun TraceDebugScreen() {
    TraceScreen(engine = FakeTraceEngine())
}
