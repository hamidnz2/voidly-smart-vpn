package com.voidlysmart

import kotlinx.coroutines.flow.Flow

/**
 * UI-side copy of the canonical traceroute contract owned by Cue
 * (docs/TRACEROUTE_API.md on feature/cue-trace-engine). DIRECT and VPN
 * destinations are chosen by the engine (selected endpoint / 1.1.1.1), so a
 * local request carries no arbitrary target. At integration this file is
 * removed in favour of Cue's TraceModels.kt definitions; the shapes here
 * match the canonical ones so UI code does not change.
 */
enum class TraceAddressFamily { ANY, IPV4, IPV6 }

data class TraceRequest(
    val mode: TraceMode,
    val maxHops: Int = 30,
    val timeoutPerHopMillis: Int = 1_200,
    val addressFamily: TraceAddressFamily = TraceAddressFamily.ANY
) {
    init {
        require(maxHops in 1..40) { "maxHops must be in 1..40" }
        require(timeoutPerHopMillis in 100..5_000) {
            "timeoutPerHopMillis must be in 100..5000"
        }
    }
}

/**
 * The UI depends only on this function shape; the integrator passes Cue's
 * engine method reference. Every emission is a complete snapshot of the hops
 * collected so far, and cancelling collection stops the measurement.
 */
typealias TraceEngine = (TraceRequest) -> Flow<TraceMeasurement>
