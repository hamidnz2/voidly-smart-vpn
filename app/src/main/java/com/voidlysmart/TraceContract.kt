package com.voidlysmart

import kotlinx.coroutines.flow.Flow

/**
 * Official traceroute engine contract agreed by Cue and ChatGPT.
 *
 * The UI depends only on this contract. The network engine itself is owned by
 * Cue and wired in by the integrator; nothing in the UI invents hops,
 * coordinates or routes.
 */
data class TraceRequest(
    val mode: TraceMode,
    val target: String,
    val maxHops: Int = 30,
    val timeoutPerHopMs: Long = 1500
) {
    init {
        require(target.isNotBlank()) { "Trace target must not be blank" }
        require(maxHops in 1..64) { "maxHops must be in 1..64" }
        require(timeoutPerHopMs in 100..10_000) { "timeoutPerHopMs must be in 100..10000" }
    }
}

interface LocalTracerouteEngine {
    /**
     * Every emission is a complete snapshot of the hops collected so far,
     * never only the latest hop. Cancelling collection must stop the
     * measurement.
     */
    fun trace(request: TraceRequest): Flow<TraceMeasurement>
}
