package com.voidlysmart

import kotlinx.coroutines.flow.Flow

/**
 * The UI depends only on this function shape; integration passes Cue's
 * [LocalTracerouteEngine] method reference. Canonical models live in
 * TraceModels.kt (Cue). Every emission is a complete snapshot of the hops
 * collected so far, and cancelling collection stops the measurement.
 */
typealias TraceEngine = (TraceRequest) -> Flow<TraceMeasurement>
