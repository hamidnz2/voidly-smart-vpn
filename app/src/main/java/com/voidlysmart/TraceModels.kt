package com.voidlysmart

/** Distinguishes actual device measurements from external probe measurements. */
enum class TraceMode { DIRECT, VPN, REMOTE }

enum class TraceAddressFamily { ANY, IPV4, IPV6 }

/** Request for the local engine: DIRECT and VPN destinations are chosen by the engine. */
data class TraceRequest(
    val mode: TraceMode,
    val maxHops: Int = 30,
    val timeoutPerHopMillis: Int = TraceRequestPolicy.DEFAULT_TIMEOUT_PER_HOP_MILLIS,
    val addressFamily: TraceAddressFamily = TraceAddressFamily.ANY
)

/**
 * Evidence quality for a coordinate. VERIFIED is reserved for an authoritative
 * known endpoint; GeoIP is APPROXIMATE and a Globalping origin is REPORTED.
 */
enum class TraceLocationQuality { VERIFIED, APPROXIMATE, REPORTED }

/** Spatial level of the evidence; UNKNOWN is used by older/unclassified sources. */
enum class TraceLocationGranularity { UNKNOWN, CITY, COUNTRY, PROBE }

data class TraceLocation(
    val city: String,
    val latitude: Double,
    val longitude: Double,
    val quality: TraceLocationQuality = TraceLocationQuality.APPROXIMATE,
    val granularity: TraceLocationGranularity = TraceLocationGranularity.UNKNOWN
) {
    init {
        require(latitude in -90.0..90.0 && longitude in -180.0..180.0)
    }
}

data class TraceHop(
    val index: Int,
    val address: String?,
    val rttMillis: Double?,
    val location: TraceLocation? = null,
    val observedAtEpochMillis: Long = System.currentTimeMillis(),
    val minimumRttMillis: Double? = null,
    val resolvedHostname: String? = null
) {
    init {
        require(index >= 0)
        require(rttMillis == null || (rttMillis.isFinite() && rttMillis >= 0))
        require(minimumRttMillis == null || (minimumRttMillis.isFinite() && minimumRttMillis >= 0))
    }
}

enum class TraceStatus { RUNNING, REACHED, UNCONFIRMED, CANCELLED, FAILED }

enum class TraceTunnelEngine { WIREGUARD, AMNEZIAWG }

enum class TraceError {
    NO_NETWORK, NO_VPN, NO_SERVER, TARGET_NOT_ROUTED, DNS_FAILURE, SOCKET_UNAVAILABLE,
    NETWORK_CHANGED, NETWORK_ERROR, INVALID_MODE, INVALID_TARGET, INVALID_OPTIONS, TIMEOUT
}

data class TraceMeasurement(
    val mode: TraceMode,
    val target: String,
    val hops: List<TraceHop> = emptyList(),
    val status: TraceStatus = TraceStatus.RUNNING,
    val remoteOrigin: String? = null,
    val tunnelEngine: TraceTunnelEngine? = null,
    val error: TraceError? = null,
    val remoteOriginAsn: Int? = null,
    val remoteMeasurementId: String? = null
)
