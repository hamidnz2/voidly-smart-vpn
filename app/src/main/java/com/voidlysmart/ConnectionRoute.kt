package com.voidlysmart

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One per tunnel attempt. Never mix a previous route with a new exit. */
class ConnectionRoute internal constructor(
    internal val origin: OriginRecord?,
    internal val endpoint: String,
    internal val network: android.net.Network? = null
) {
    private val snapshots = MutableStateFlow(TraceMeasurement(TraceMode.DIRECT, endpoint))
    internal val measurement = snapshots.asStateFlow()

    internal suspend fun collect(engine: TraceEngine, locate: (String) -> TraceLocation?) {
        try {
            engine(TraceRequest(TraceMode.DIRECT)).collect { m ->
                check(m.mode == TraceMode.DIRECT && (m.target == endpoint || m.status == TraceStatus.FAILED))
                snapshots.value = m.copy(hops = m.hops.map { hop ->
                    val ip = hop.address
                    if (ip == null || isAnycastAddress(ip) || ipScope(ip) != IpScope.PUBLIC)
                        hop.copy(location = null)
                    else hop.copy(location = hop.location ?: locate(ip))
                })
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed() }
        catch (_: LinkageError) { failed() }
    }

    private fun failed() {
        snapshots.value = snapshots.value.copy(status = TraceStatus.FAILED, error = TraceError.NETWORK_ERROR)
    }

    internal suspend fun run(context: Context) {
        val engine = LocalTracerouteEngine(context)
        collect(engine::trace) { TraceGeo.locate(context, it) }
        val first = snapshots.value
        if (!first.needsRetry(endpoint)) return
        kotlinx.coroutines.delay(1800)
        if (Session.current.value.route !== this) return
        // Keep the first pass visible. Never splice hops from different routes.
        val retry = ConnectionRoute(origin, endpoint, network)
        retry.collect(engine::trace) { TraceGeo.locate(context, it) }
        val second = retry.measurement.value
        if (second.mappedTransit(endpoint) > first.mappedTransit(endpoint) ||
            second.mappedTransit(endpoint) == first.mappedTransit(endpoint) &&
            (second.status == TraceStatus.REACHED || second.hops.count { it.address != null } >
                first.hops.count { it.address != null })) snapshots.value = second
    }
}

internal fun TraceMeasurement.mappedTransit(endpoint: String) =
    hops.count { it.location != null && it.address != null && it.address != endpoint }

internal fun TraceMeasurement.needsRetry(endpoint: String) =
    status != TraceStatus.CANCELLED && error != TraceError.NETWORK_CHANGED &&
        (mappedTransit(endpoint) == 0 || status == TraceStatus.FAILED)
