package com.voidlysmart

import android.content.Context
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local, device-originated UDP traceroute. The flow is cold: a new network-bound run starts
 * for each collector. DIRECT always uses the selected VPN profile's endpoint; VPN always
 * targets 1.1.1.1 through the active VPN network.
 */
class LocalTracerouteEngine(context: Context) {
    private val appContext = context.applicationContext
    private val connectivity = appContext.getSystemService(ConnectivityManager::class.java)

    fun trace(request: TraceRequest): Flow<TraceMeasurement> = flow {
        val mode = request.mode
        if (mode == TraceMode.REMOTE) {
            emit(failed(mode, "", TraceError.INVALID_MODE))
            return@flow
        }
        if (request.maxHops !in 1..40 || request.timeoutPerHopMillis !in 100..5_000) {
            emit(failed(mode, "", TraceError.INVALID_OPTIONS))
            return@flow
        }
        if (mode == TraceMode.VPN && request.addressFamily == TraceAddressFamily.IPV6) {
            // The approved VPN destination is the IPv4 literal 1.1.1.1.
            emit(failed(mode, VPN_TARGET, TraceError.INVALID_OPTIONS))
            return@flow
        }

        val target = try {
            when (mode) {
                TraceMode.DIRECT -> selectedVpnEndpoint()
                TraceMode.VPN -> VPN_TARGET
                TraceMode.REMOTE -> error("REMOTE handled above")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: TraceFailure) {
            emit(failed(mode, "", failure.reason, engine = failure.engine))
            return@flow
        } catch (_: Exception) {
            emit(failed(mode, "", TraceError.NO_SERVER))
            return@flow
        }

        emit(TraceMeasurement(mode, target, status = TraceStatus.RUNNING))
        val hops = mutableListOf<TraceHop>()
        try {
            emit(runTrace(target, mode, request, hops) { _, engine ->
                emit(TraceMeasurement(mode, target, hops.toList(), TraceStatus.RUNNING,
                    tunnelEngine = engine))
            })
        } catch (cancelled: CancellationException) {
            // runTrace's finally block closes the fd and unregisters the network callback.
            throw cancelled
        } catch (failure: TraceFailure) {
            emit(failed(mode, target, failure.reason, hops, failure.engine))
        } catch (_: UnknownHostException) {
            emit(failed(mode, target, TraceError.DNS_FAILURE, hops))
        } catch (_: IOException) {
            emit(failed(mode, target, TraceError.NETWORK_ERROR, hops))
        } catch (_: LinkageError) {
            emit(failed(mode, target, TraceError.SOCKET_UNAVAILABLE, hops))
        } catch (_: SecurityException) {
            emit(failed(mode, target, TraceError.SOCKET_UNAVAILABLE, hops))
        } catch (_: RuntimeException) {
            emit(failed(mode, target, TraceError.NETWORK_ERROR, hops))
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun selectedVpnEndpoint(): String {
        val app = appContext as? SmartApp ?: throw TraceFailure(TraceError.NO_SERVER)
        val status = Session.current.value
        val id = if (status.phase == Phase.Connected) status.id else app.settings.value.selected
        if (id.isNullOrBlank()) throw TraceFailure(TraceError.NO_SERVER)
        val row = app.repository.dao.get(id) ?: throw TraceFailure(TraceError.NO_SERVER)
        return try {
            app.repository.read(row).host
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw TraceFailure(TraceError.NO_SERVER)
        }
    }

    private suspend fun runTrace(
        host: String,
        mode: TraceMode,
        request: TraceRequest,
        hops: MutableList<TraceHop>,
        onHop: suspend (TraceHop, TraceTunnelEngine?) -> Unit
    ): TraceMeasurement {
        val selection = chooseNetwork(mode)
        val allAddresses = try {
            selection.network.getAllByName(host).toList()
        } catch (_: UnknownHostException) {
            throw TraceFailure(TraceError.DNS_FAILURE, selection.engine)
        }
        val familyCandidates = allAddresses.filter { address ->
            when (request.addressFamily) {
                TraceAddressFamily.ANY -> true
                TraceAddressFamily.IPV4 -> address.address.size == IPV4_BYTES
                TraceAddressFamily.IPV6 -> address.address.size == IPV6_BYTES
            }
        }
        if (familyCandidates.isEmpty()) throw TraceFailure(TraceError.DNS_FAILURE, selection.engine)
        // A dual-stack name may have an unusable AAAA route and a usable A route (or vice versa).
        val targetAddress = familyCandidates.firstOrNull { hasUsableRoute(selection.network, it) }
            ?: throw TraceFailure(TraceError.TARGET_NOT_ROUTED, selection.engine)

        val changed = AtomicBoolean(false)
        val callback = networkCallback(selection, targetAddress, mode, changed)
        var callbackRegistered = false
        var fd = -1
        try {
            try {
                connectivity.registerNetworkCallback(networkMonitorRequest(), callback)
                callbackRegistered = true
            } catch (_: RuntimeException) {
                throw TraceFailure(TraceError.NETWORK_ERROR, selection.engine)
            }
            currentCoroutineContext().ensureActive()
            if (changed.get() || connectivity.activeNetwork != selection.defaultNetwork ||
                !sessionStillMatches(mode, selection.engine))
                throw TraceFailure(TraceError.NETWORK_CHANGED, selection.engine)

            fd = try {
                TraceNative.openSocket(targetAddress.address.size, selection.network.networkHandle)
            } catch (_: Exception) {
                throw TraceFailure(TraceError.SOCKET_UNAVAILABLE, selection.engine)
            } catch (_: LinkageError) {
                throw TraceFailure(TraceError.SOCKET_UNAVAILABLE, selection.engine)
            }
            if (fd < 0) throw TraceFailure(TraceError.SOCKET_UNAVAILABLE, selection.engine)

            // protect() is only for the intentionally direct path. VPN probes must remain
            // eligible for VPN routing and are never protected from the tunnel.
            if (selection.protectOutsideVpn) {
                val vpnService = TunnelService.activeInstance
                    ?: throw TraceFailure(TraceError.SOCKET_UNAVAILABLE)
                if (!vpnService.protectTraceSocket(fd))
                    throw TraceFailure(TraceError.SOCKET_UNAVAILABLE)
            }

            val totalBudget = (request.maxHops.toLong() * (request.timeoutPerHopMillis + 150L))
                .coerceAtMost(MAX_TOTAL_TIMEOUT_MS)
            val totalDeadline = SystemClock.elapsedRealtime() + totalBudget
            for (ttl in 1..request.maxHops) {
                currentCoroutineContext().ensureActive()
                if (changed.get() || connectivity.activeNetwork != selection.defaultNetwork ||
                    !sessionStillMatches(mode, selection.engine))
                    throw TraceFailure(TraceError.NETWORK_CHANGED, selection.engine)
                if (SystemClock.elapsedRealtime() >= totalDeadline)
                    return failed(mode, host, TraceError.TIMEOUT, hops, selection.engine)

                val destinationPort = FIRST_DESTINATION_PORT + ttl
                val sentAt = SystemClock.elapsedRealtimeNanos()
                TraceNative.sendProbe(
                    fd,
                    targetAddress.address,
                    (targetAddress as? Inet6Address)?.scopeId ?: 0,
                    ttl,
                    destinationPort
                )

                val hopDeadline = minOf(totalDeadline,
                    SystemClock.elapsedRealtime() + request.timeoutPerHopMillis)
                var response: ByteArray? = null
                while (response == null) {
                    currentCoroutineContext().ensureActive()
                    if (changed.get() || connectivity.activeNetwork != selection.defaultNetwork ||
                        !sessionStillMatches(mode, selection.engine))
                        throw TraceFailure(TraceError.NETWORK_CHANGED, selection.engine)
                    val remaining = hopDeadline - SystemClock.elapsedRealtime()
                    if (remaining <= 0) break
                    response = TraceNative.awaitReply(
                        fd,
                        targetAddress.address,
                        destinationPort,
                        minOf(MAX_NATIVE_WAIT_MS.toLong(), remaining).toInt().coerceAtLeast(1)
                    )
                }

                if (response == null) {
                    val hop = TraceHop(ttl, null, null)
                    hops += hop
                    onHop(hop, selection.engine)
                    if (SystemClock.elapsedRealtime() >= totalDeadline)
                        return failed(mode, host, TraceError.TIMEOUT, hops, selection.engine)
                    continue
                }

                val parsed = parseReply(response)
                val rtt = (SystemClock.elapsedRealtimeNanos() - sentAt).coerceAtLeast(0L) / 1_000_000.0
                val hop = TraceHop(ttl, parsed.address.hostAddress, rtt)
                hops += hop
                onHop(hop, selection.engine)
                if (parsed.reached)
                    return TraceMeasurement(mode, host, hops.toList(), TraceStatus.REACHED,
                        tunnelEngine = selection.engine)
            }
            return TraceMeasurement(mode, host, hops.toList(), TraceStatus.UNCONFIRMED,
                tunnelEngine = selection.engine)
        } finally {
            if (fd >= 0) runCatching { TraceNative.closeSocket(fd) }
            if (callbackRegistered) runCatching { connectivity.unregisterNetworkCallback(callback) }
        }
    }

    private fun networkMonitorRequest(): NetworkRequest {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            return NetworkRequest.Builder().clearCapabilities().build()
        // These are the Builder's default capabilities on API 24–29. Remove them so
        // the callback has the same empty-capability semantics as clearCapabilities().
        return NetworkRequest.Builder()
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_TRUSTED)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
    }

    private fun chooseNetwork(mode: TraceMode): NetworkSelection {
        val active = connectivity.activeNetwork ?: throw TraceFailure(TraceError.NO_NETWORK)
        val activeCapabilities = connectivity.getNetworkCapabilities(active)
            ?: throw TraceFailure(TraceError.NO_NETWORK)
        val activeIsVpn = activeCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)

        if (mode == TraceMode.VPN) {
            val status = Session.current.value
            if (!activeIsVpn || status.phase != Phase.Connected || status.tunnelEngine == null)
                throw TraceFailure(TraceError.NO_VPN)
            return NetworkSelection(active, active, status.tunnelEngine, protectOutsideVpn = false)
        }

        if (!activeIsVpn) {
            if (!activeCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
                throw TraceFailure(TraceError.NO_NETWORK)
            return NetworkSelection(active, active, null, protectOutsideVpn = false)
        }

        // An active VPN belonging to this app can be bypassed only for DIRECT mode.
        // Unknown/system VPNs are not bypassed, and network-bind failure never falls back.
        val service = TunnelService.activeInstance
        val status = Session.current.value
        if (service == null || status.phase != Phase.Connected || status.tunnelEngine == null)
            throw TraceFailure(TraceError.NO_NETWORK)

        val candidates = physicalNetworks(exclude = active)
        val physical = candidates.firstOrNull() ?: throw TraceFailure(TraceError.NO_NETWORK)
        return NetworkSelection(physical, active, null, protectOutsideVpn = true)
    }

    @Suppress("DEPRECATION")
    private fun physicalNetworks(exclude: Network): List<Network> = connectivity.allNetworks.asSequence()
        .filter { it != exclude }
        .mapNotNull { network -> connectivity.getNetworkCapabilities(network)?.let { network to it } }
        .filter { (network, capabilities) ->
            !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                connectivity.getLinkProperties(network) != null
        }
        .sortedWith(compareByDescending<Pair<Network, NetworkCapabilities>> {
            it.second.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }.thenByDescending {
            it.second.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                it.second.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        }.thenByDescending {
            it.second.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        })
        .map { it.first }
        .toList()

    private fun hasUsableRoute(network: Network, target: InetAddress): Boolean {
        val properties = connectivity.getLinkProperties(network) ?: return false
        return TraceRoutePolicy.isRouted(routes(properties.routes), target.address)
    }

    private fun routes(routes: List<android.net.RouteInfo>): List<TracePrefixRoute> = routes.map { route ->
        val prefix: IpPrefix = route.destination
        val unicast = Build.VERSION.SDK_INT < 33 || route.type == ROUTE_UNICAST
        TracePrefixRoute(prefix.address.address, prefix.prefixLength, unicast)
    }

    private fun networkCallback(
        selection: NetworkSelection,
        target: InetAddress,
        mode: TraceMode,
        changed: AtomicBoolean
    ) = object : ConnectivityManager.NetworkCallback() {
        private fun detectDefaultNetworkChange() {
            if (connectivity.activeNetwork != selection.defaultNetwork) changed.set(true)
        }

        override fun onAvailable(network: Network) {
            detectDefaultNetworkChange()
        }

        override fun onLost(network: Network) {
            if (network == selection.network) changed.set(true)
            detectDefaultNetworkChange()
        }

        override fun onLinkPropertiesChanged(network: Network, properties: android.net.LinkProperties) {
            if (network == selection.network && !TraceRoutePolicy.isRouted(routes(properties.routes), target.address))
                changed.set(true)
            detectDefaultNetworkChange()
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            if (network == selection.network) {
                val isVpn = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                if (isVpn != (mode == TraceMode.VPN)) changed.set(true)
            }
            detectDefaultNetworkChange()
        }
    }

    private fun sessionStillMatches(mode: TraceMode, engine: TraceTunnelEngine?) =
        mode != TraceMode.VPN || Session.current.value.let {
            it.phase == Phase.Connected && engine != null && it.tunnelEngine == engine
        }

    private fun parseReply(bytes: ByteArray): ParsedReply {
        if (bytes.size !in setOf(6, 18) || bytes[0].toInt() !in 0..1 ||
            (bytes.size == 6 && bytes[1].toInt() != IPV4_BYTES) ||
            (bytes.size == 18 && bytes[1].toInt() != IPV6_BYTES))
            throw TraceFailure(TraceError.NETWORK_ERROR)
        val address = try { InetAddress.getByAddress(bytes.copyOfRange(2, bytes.size)) }
        catch (_: Exception) { throw TraceFailure(TraceError.NETWORK_ERROR) }
        return ParsedReply(address, bytes[0].toInt() == 1)
    }

    private fun failed(
        mode: TraceMode,
        target: String,
        error: TraceError,
        hops: List<TraceHop> = emptyList(),
        engine: TraceTunnelEngine? = null
    ) = TraceMeasurement(mode, target, hops.toList(), TraceStatus.FAILED,
        tunnelEngine = engine, error = error)

    private data class NetworkSelection(
        val network: Network,
        val defaultNetwork: Network,
        val engine: TraceTunnelEngine?,
        val protectOutsideVpn: Boolean
    )

    private data class ParsedReply(val address: InetAddress, val reached: Boolean)
    private class TraceFailure(val reason: TraceError, val engine: TraceTunnelEngine? = null) : Exception()

    companion object {
        private const val VPN_TARGET = "1.1.1.1"
        private const val FIRST_DESTINATION_PORT = 33_434
        private const val MAX_NATIVE_WAIT_MS = 100
        private const val MAX_TOTAL_TIMEOUT_MS = 120_000L
        private const val ROUTE_UNICAST = 1
        private const val IPV4_BYTES = 4
        private const val IPV6_BYTES = 16
    }
}

/** A pure route matcher so tests can verify longest-prefix split-route decisions. */
internal data class TracePrefixRoute(val address: ByteArray, val prefixLength: Int, val unicast: Boolean)

internal object TraceRoutePolicy {
    fun isRouted(routes: List<TracePrefixRoute>, target: ByteArray): Boolean {
        val addressBits = target.size * 8
        val matching = routes.filter { route ->
            route.address.size == target.size && route.prefixLength in 0..addressBits &&
                prefixMatches(route.address, target, route.prefixLength)
        }
        val mostSpecific = matching.maxOfOrNull { it.prefixLength } ?: return false
        return matching.filter { it.prefixLength == mostSpecific }.all { it.unicast }
    }

    private fun prefixMatches(prefix: ByteArray, target: ByteArray, bits: Int): Boolean {
        val wholeBytes = bits / 8
        for (index in 0 until wholeBytes) if (prefix[index] != target[index]) return false
        val remainder = bits % 8
        if (remainder == 0) return true
        val mask = (0xff shl (8 - remainder)) and 0xff
        return (prefix[wholeBytes].toInt() and mask) == (target[wholeBytes].toInt() and mask)
    }
}
