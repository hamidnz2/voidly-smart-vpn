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
                    if (ip == null || isAnycastAddress(ip)) hop.copy(location = null)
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
        collect({ LocalTracerouteEngine(context).trace(it) }) { TraceGeo.locate(context, it) }
    }
}
