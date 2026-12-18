package com.voidlysmart

/** Distinguishes actual device measurements from external probe measurements. */
enum class TraceMode { DIRECT, VPN, REMOTE }

data class TraceLocation(
    val city: String,
    val latitude: Double,
    val longitude: Double
) {
    init {
        require(latitude in -90.0..90.0 && longitude in -180.0..180.0)
    }
}

data class TraceHop(
    val index: Int,
    val address: String?,
    val rttMillis: Double?,
    val location: TraceLocation? = null
) {
    init {
        require(index >= 0)
        require(rttMillis == null || (rttMillis.isFinite() && rttMillis >= 0))
    }
}

enum class TraceStatus { RUNNING, REACHED, UNCONFIRMED, CANCELLED, FAILED }

data class TraceMeasurement(
    val mode: TraceMode,
    val target: String,
    val hops: List<TraceHop> = emptyList(),
    val status: TraceStatus = TraceStatus.RUNNING,
    val remoteOrigin: String? = null
)
