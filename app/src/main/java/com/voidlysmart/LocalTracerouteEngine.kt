package com.voidlysmart

import android.content.Context
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Process
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicReference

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
        val startedAt = SystemClock.elapsedRealtime()
        fun log(
            event: TraceDiagnosticEvent,
            measurement: TraceMeasurement? = null,
            status: TraceStatus? = null,
            error: TraceError? = null,
            hops: List<TraceHop> = emptyList()
        ) {
            TraceDiagnostics.log(
                event, mode, measurement?.status ?: status, measurement?.error ?: error,
                measurement?.hops ?: hops,
                (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
            )
        }
        log(TraceDiagnosticEvent.RUN_START, status = TraceStatus.RUNNING)
        if (mode == TraceMode.REMOTE) {
            val measurement = failed(mode, "", TraceError.INVALID_MODE)
            emit(measurement)
            log(TraceDiagnosticEvent.FAILED, measurement)
            return@flow
        }
        if (!TraceRequestPolicy.isValid(request.maxHops, request.timeoutPerHopMillis)) {
            val measurement = failed(mode, "", TraceError.INVALID_OPTIONS)
            emit(measurement)
            log(TraceDiagnosticEvent.FAILED, measurement)
            return@flow
        }
        if (mode == TraceMode.VPN && request.addressFamily == TraceAddressFamily.IPV6) {
            // The approved VPN destination is the IPv4 literal 1.1.1.1.
            val measurement = failed(mode, VPN_TARGET, TraceError.INVALID_OPTIONS)
            emit(measurement)
            log(TraceDiagnosticEvent.FAILED, measurement)
            return@flow
        }

        val target = try {
            when (mode) {
                TraceMode.DIRECT -> selectedVpnEndpoint()
                TraceMode.VPN -> VPN_TARGET
                TraceMode.REMOTE -> error("REMOTE handled above")
            }
        } catch (cancelled: CancellationException) {
            log(TraceDiagnosticEvent.CANCELLED, status = TraceStatus.CANCELLED)
            throw cancelled
        } catch (failure: TraceFailure) {
            val measurement = failed(mode, "", failure.reason, engine = failure.engine)
            emit(measurement)
            log(TraceDiagnosticEvent.FAILED, measurement)
            return@flow
        } catch (_: Exception) {
            val measurement = failed(mode, "", TraceError.NO_SERVER)
            emit(measurement)
            log(TraceDiagnosticEvent.FAILED, measurement)
            return@flow
        }

        val hops = mutableListOf<TraceHop>()
        val initial = TraceMeasurement(mode, target, status = TraceStatus.RUNNING)
        try {
            emit(initial)
        } catch (cancelled: CancellationException) {
            log(TraceDiagnosticEvent.CANCELLED, status = TraceStatus.CANCELLED, hops = hops)
            throw cancelled
        }
        log(TraceDiagnosticEvent.SNAPSHOT, initial)
        try {
            val result = runTrace(
                target, mode, request, hops, startedAt + MAX_TOTAL_TIMEOUT_MS
            ) { _, engine ->
                val snapshot = TraceMeasurement(mode, target, hops.toList(), TraceStatus.RUNNING,
                    tunnelEngine = engine)
                emit(snapshot)
                log(TraceDiagnosticEvent.SNAPSHOT, snapshot)
            }
            emit(result)
            log(if (result.status == TraceStatus.FAILED) TraceDiagnosticEvent.FAILED
                else TraceDiagnosticEvent.COMPLETED, result)
        } catch (cancelled: CancellationException) {
            // runTrace's finally block closes the fd and unregisters the network callback.
            log(TraceDiagnosticEvent.CANCELLED, status = TraceStatus.CANCELLED, hops = hops)
            throw cancelled
        } catch (failure: TraceFailure) {
            val measurement = failed(mode, target, failure.reason, hops, failure.engine)
            emit(measurement)
            log(TraceDiagnosticEvent.FAILED, measurement)
        } catch (_: UnknownHostException) {
            val measurement = failed(mode, target, TraceError.DNS_FAILURE, hops)
            emit(measurement)
            log(TraceDiagnosticEvent.FAILED, measurement)
        } catch (_: IOException) {
            val measurement = failed(mode, target, TraceError.NETWORK_ERROR, hops)
            emit(measurement)
            log(TraceDiagnosticEvent.FAILED, measurement)
        } catch (_: LinkageError) {
            val measurement = failed(mode, target, TraceError.SOCKET_UNAVAILABLE, hops)
            emit(measurement)
            log(TraceDiagnosticEvent.FAILED, measurement)
        } catch (_: SecurityException) {
            val measurement = failed(mode, target, TraceError.SOCKET_UNAVAILABLE, hops)
            emit(measurement)
            log(TraceDiagnosticEvent.FAILED, measurement)
        } catch (_: RuntimeException) {
            val measurement = failed(mode, target, TraceError.NETWORK_ERROR, hops)
            emit(measurement)
            log(TraceDiagnosticEvent.FAILED, measurement)
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun selectedVpnEndpoint(): String {
        val app = appContext as? SmartApp ?: throw TraceFailure(TraceError.NO_SERVER)
        val status = Session.current.value
        if (status.phase == Phase.Connected) status.route?.let { return it.endpoint }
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
        totalDeadlineElapsedMillis: Long,
        onHop: suspend (TraceHop, TraceTunnelEngine?) -> Unit
    ): TraceMeasurement {
        if (SystemClock.elapsedRealtime() >= totalDeadlineElapsedMillis)
            return failed(mode, host, TraceError.TIMEOUT, hops)
        val selection = chooseNetwork(mode)
        val changeGate = TraceNetworkChangeGate()
        val networkChanged = CompletableDeferred<Unit>()
        val target = AtomicReference<InetAddress?>(null)
        val callback = networkCallback(selection, target, mode, changeGate, networkChanged)
        var callbackRegistered = false
        val socket = TraceSocketHandle { TraceNative.closeSocket(it) }
        try {
            try {
                connectivity.registerNetworkCallback(networkMonitorRequest(), callback)
                callbackRegistered = true
            } catch (_: RuntimeException) {
                throw TraceFailure(TraceError.NETWORK_ERROR, selection.engine)
            }
            currentCoroutineContext().ensureActive()
            if (changeGate.isChanged() || !selectionIsValid(selection, mode, null))
                throw TraceFailure(TraceError.NETWORK_CHANGED, selection.engine)

            val allAddresses = try {
                TraceDns.resolve(selection.network, host, networkChanged)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: TraceDnsNetworkChangedException) {
                throw TraceFailure(TraceError.NETWORK_CHANGED, selection.engine)
            } catch (_: TraceDnsTimeoutException) {
                throw TraceFailure(TraceError.TIMEOUT, selection.engine)
            } catch (_: UnknownHostException) {
                throw TraceFailure(TraceError.DNS_FAILURE, selection.engine)
            }
            if (changeGate.isChanged() || !selectionIsValid(selection, mode, null))
                throw TraceFailure(TraceError.NETWORK_CHANGED, selection.engine)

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
            target.set(targetAddress)
            currentCoroutineContext().ensureActive()
            if (changeGate.isChanged() || !selectionIsValid(selection, mode, targetAddress))
                throw TraceFailure(TraceError.NETWORK_CHANGED, selection.engine)

            // Recheck immediately before opening a socket: DNS may have taken long enough for
            // the selected Network, VPN owner, lockdown state, or session to change.
            val fd = try {
                TraceNative.openSocket(targetAddress.address.size, selection.network.networkHandle)
            } catch (_: Exception) {
                throw TraceFailure(TraceError.SOCKET_UNAVAILABLE, selection.engine)
            } catch (_: LinkageError) {
                throw TraceFailure(TraceError.SOCKET_UNAVAILABLE, selection.engine)
            }
            if (fd < 0) throw TraceFailure(TraceError.SOCKET_UNAVAILABLE, selection.engine)
            socket.attach(fd)

            // protect() is only for the intentionally direct path. VPN probes must remain
            // eligible for VPN routing and are never protected from the tunnel.
            if (selection.protectOutsideVpn) {
                if (changeGate.isChanged() || !selectionIsValid(selection, mode, targetAddress))
                    throw TraceFailure(TraceError.NETWORK_CHANGED, selection.engine)
                val vpnService = selection.protectionService
                    ?: throw TraceFailure(TraceError.SOCKET_UNAVAILABLE)
                val protectionEngine = selection.protectionEngine
                    ?: throw TraceFailure(TraceError.SOCKET_UNAVAILABLE)
                if (!vpnService.protectTraceSocket(fd, protectionEngine))
                    throw TraceFailure(TraceError.SOCKET_UNAVAILABLE)
            }

            for (ttl in 1..request.maxHops) {
                currentCoroutineContext().ensureActive()
                if (changeGate.isChanged() || !selectionIsValid(selection, mode, targetAddress))
                    throw TraceFailure(TraceError.NETWORK_CHANGED, selection.engine)
                if (SystemClock.elapsedRealtime() >= totalDeadlineElapsedMillis)
                    return failed(mode, host, TraceError.TIMEOUT, hops, selection.engine)

                val destinationPort = FIRST_DESTINATION_PORT + ttl
                var sentAt = 0L
                val sendProbe = {
                    sentAt = SystemClock.elapsedRealtimeNanos()
                    TraceNative.sendProbe(
                        socket.fd,
                        targetAddress.address,
                        (targetAddress as? Inet6Address)?.scopeId ?: 0,
                        ttl,
                        destinationPort
                    )
                }
                if (selection.protectOutsideVpn) {
                    val service = selection.protectionService
                        ?: throw TraceFailure(TraceError.SOCKET_UNAVAILABLE)
                    val expectedEngine = selection.protectionEngine
                        ?: throw TraceFailure(TraceError.SOCKET_UNAVAILABLE)
                    val sent = service.sendDirectTraceProbe(expectedEngine) {
                        val sentOnValidNetwork = changeGate.runIfUnchanged(
                            isValid = { selectionIsValid(selection, mode, targetAddress) },
                            action = sendProbe
                        )
                        if (!sentOnValidNetwork)
                            throw TraceFailure(TraceError.NETWORK_CHANGED, selection.engine)
                    }
                    if (!sent) throw TraceFailure(TraceError.NETWORK_CHANGED, selection.engine)
                } else {
                    val sent = changeGate.runIfUnchanged(
                        isValid = { selectionIsValid(selection, mode, targetAddress) },
                        action = sendProbe
                    )
                    if (!sent)
                        throw TraceFailure(TraceError.NETWORK_CHANGED, selection.engine)
                }

                val hopDeadline = minOf(totalDeadlineElapsedMillis,
                    SystemClock.elapsedRealtime() + request.timeoutPerHopMillis)
                var response: ByteArray? = null
                while (response == null) {
                    currentCoroutineContext().ensureActive()
                    if (changeGate.isChanged() || !selectionIsValid(selection, mode, targetAddress))
                        throw TraceFailure(TraceError.NETWORK_CHANGED, selection.engine)
                    val remaining = hopDeadline - SystemClock.elapsedRealtime()
                    if (remaining <= 0) break
                    response = TraceNative.awaitReply(
                        socket.fd,
                        targetAddress.address,
                        destinationPort,
                        minOf(MAX_NATIVE_WAIT_MS.toLong(), remaining).toInt().coerceAtLeast(1)
                    )
                }

                if (response == null) {
                    val hop = TraceHop(ttl, null, null,
                        observedAtEpochMillis = System.currentTimeMillis())
                    hops += hop
                    onHop(hop, selection.engine)
                    // Do not always probe to hop 30 through a silent tail.
                    if (TraceStopPolicy.silentRunExhausted(hops))
                        return TraceMeasurement(mode, host, hops.toList(),
                            TraceStatus.UNCONFIRMED, tunnelEngine = selection.engine)
                    if (SystemClock.elapsedRealtime() >= totalDeadlineElapsedMillis)
                        return failed(mode, host, TraceError.TIMEOUT, hops, selection.engine)
                    if (ttl < request.maxHops) {
                        val elapsedMillis = (SystemClock.elapsedRealtimeNanos() - sentAt)
                            .coerceAtLeast(0L) / 1_000_000L
                        delay(TraceTimingPolicy.delayBeforeNextProbe(elapsedMillis))
                    }
                    continue
                }

                val parsed = parseReply(response)
                val elapsedNanos = (SystemClock.elapsedRealtimeNanos() - sentAt).coerceAtLeast(0L)
                val rtt = elapsedNanos / 1_000_000.0
                val hop = TraceHop(ttl, parsed.address.hostAddress, rtt,
                    observedAtEpochMillis = System.currentTimeMillis())
                hops += hop
                onHop(hop, selection.engine)
                // Any ICMP answer from the target itself means it was
                // reached, even when it is not a port-unreachable.
                if (TraceStopPolicy.isDestination(parsed.address.hostAddress, targetAddress))
                    return TraceMeasurement(mode, host, hops.toList(), TraceStatus.REACHED,
                        tunnelEngine = selection.engine)
                parsed.terminalStatus?.let { status ->
                    return TraceMeasurement(mode, host, hops.toList(), status,
                        tunnelEngine = selection.engine)
                }
                if (ttl < request.maxHops)
                    delay(TraceTimingPolicy.delayBeforeNextProbe(elapsedNanos / 1_000_000L))
            }
            return TraceMeasurement(mode, host, hops.toList(), TraceStatus.UNCONFIRMED,
                tunnelEngine = selection.engine)
        } finally {
            runCatching { socket.close() }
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
            val service = TunnelService.activeInstance
            val engine = status.tunnelEngine
            val ownerUid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                activeCapabilities.ownerUid else null
            if (!activeIsVpn || service == null || engine == null ||
                !TraceVpnOwnershipPolicy.canUseNetwork(
                    Build.VERSION.SDK_INT, ownerUid, Process.myUid(),
                    serviceActive = service.isTraceServiceActive(),
                    sessionConnected = status.phase == Phase.Connected,
                    sessionEngine = status.tunnelEngine,
                    selectedEngine = engine
                ))
                throw TraceFailure(TraceError.NO_VPN)
            return NetworkSelection(
                active, active, engine, protectOutsideVpn = false, vpnService = service
            )
        }

        val underlay = Session.current.value.route?.network
        if (!activeIsVpn) {
            if (underlay != null && underlay != active) throw TraceFailure(TraceError.NETWORK_CHANGED)
            if (!activeCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
                throw TraceFailure(TraceError.NO_NETWORK)
            return NetworkSelection(active, active, null, protectOutsideVpn = false)
        }

        // An active VPN belonging to this app can be bypassed only for DIRECT mode.
        // Unknown/system VPNs, API 24–28, and Lockdown are fail-closed.
        val service = TunnelService.activeInstance
        val status = Session.current.value
        val ownerUid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) activeCapabilities.ownerUid else null
        val lockdown = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && service != null)
            runCatching { service.isLockdownEnabled() }.getOrNull()
        else null
        if (service == null || !service.isTraceServiceActive() || !TraceDirectBypassPolicy.canBypass(
                Build.VERSION.SDK_INT, ownerUid, Process.myUid(),
                sessionConnected = status.phase == Phase.Connected && status.tunnelEngine != null,
                lockdownEnabled = lockdown
            ))
            throw TraceFailure(TraceError.NO_NETWORK)

        val candidates = physicalNetworks(exclude = active)
        val physical = candidates.firstOrNull { underlay == null || it == underlay }
            ?: throw TraceFailure(if (underlay == null) TraceError.NO_NETWORK else TraceError.NETWORK_CHANGED)
        return NetworkSelection(
            physical,
            active,
            engine = null,
            protectOutsideVpn = true,
            protectionService = service,
            protectionEngine = status.tunnelEngine
        )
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
        target: AtomicReference<InetAddress?>,
        mode: TraceMode,
        changeGate: TraceNetworkChangeGate,
        networkChanged: CompletableDeferred<Unit>
    ) = object : ConnectivityManager.NetworkCallback() {
        private fun markChanged() {
            changeGate.markChanged()
            networkChanged.complete(Unit)
        }

        private fun detectDefaultNetworkChange() {
            if (connectivity.activeNetwork != selection.defaultNetwork) markChanged()
        }

        override fun onAvailable(network: Network) {
            detectDefaultNetworkChange()
        }

        override fun onLost(network: Network) {
            if (network == selection.network) markChanged()
            detectDefaultNetworkChange()
        }

        override fun onLinkPropertiesChanged(network: Network, properties: android.net.LinkProperties) {
            val resolvedTarget = target.get()
            if (network == selection.network && resolvedTarget != null &&
                !TraceRoutePolicy.isRouted(routes(properties.routes), resolvedTarget.address)) markChanged()
            detectDefaultNetworkChange()
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            if (network == selection.network) {
                if (mode == TraceMode.VPN) {
                    if (!vpnNetworkIsOwned(selection, capabilities)) markChanged()
                } else if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    markChanged()
                }
            }
            detectDefaultNetworkChange()
        }
    }

    private fun vpnNetworkIsOwned(
        selection: NetworkSelection,
        capabilities: NetworkCapabilities
    ): Boolean {
        val service = selection.vpnService ?: return false
        if (service !== TunnelService.activeInstance) return false
        val status = Session.current.value
        val ownerUid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            capabilities.ownerUid else null
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            TraceVpnOwnershipPolicy.canUseNetwork(
                Build.VERSION.SDK_INT, ownerUid, Process.myUid(),
                serviceActive = service.isTraceServiceActive(),
                sessionConnected = status.phase == Phase.Connected,
                sessionEngine = status.tunnelEngine,
                selectedEngine = selection.engine
            )
    }

    private fun selectionIsValid(
        selection: NetworkSelection,
        mode: TraceMode,
        target: InetAddress?
    ): Boolean {
        if (connectivity.activeNetwork != selection.defaultNetwork) return false
        val selectedCapabilities = connectivity.getNetworkCapabilities(selection.network) ?: return false
        if (target != null && !hasUsableRoute(selection.network, target)) return false

        if (mode == TraceMode.VPN) {
            return vpnNetworkIsOwned(selection, selectedCapabilities)
        }

        if (selectedCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
            !selectedCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
        if (!selection.protectOutsideVpn) return true

        val service = selection.protectionService ?: return false
        if (service !== TunnelService.activeInstance || !service.isTraceServiceActive()) return false
        val status = Session.current.value
        if (status.phase != Phase.Connected || status.tunnelEngine == null ||
            status.tunnelEngine != selection.protectionEngine) return false
        val vpnCapabilities = connectivity.getNetworkCapabilities(selection.defaultNetwork) ?: return false
        if (!vpnCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false
        val ownerUid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) vpnCapabilities.ownerUid else null
        val lockdown = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            runCatching { service.isLockdownEnabled() }.getOrNull()
        else null
        return TraceDirectBypassPolicy.canBypass(
            Build.VERSION.SDK_INT, ownerUid, Process.myUid(),
            sessionConnected = true,
            lockdownEnabled = lockdown
        )
    }

    private fun parseReply(bytes: ByteArray): TraceReply = try {
        TraceReplyParser.decode(bytes)
    } catch (_: Exception) {
        throw TraceFailure(TraceError.NETWORK_ERROR)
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
        val protectOutsideVpn: Boolean,
        val vpnService: TunnelService? = null,
        val protectionService: TunnelService? = null,
        val protectionEngine: TraceTunnelEngine? = null
    )

    private class TraceFailure(val reason: TraceError, val engine: TraceTunnelEngine? = null) : Exception()

    companion object {
        private const val VPN_TARGET = "1.1.1.1"
        private const val FIRST_DESTINATION_PORT = 33_434
        private const val MAX_NATIVE_WAIT_MS = 100
        private const val MAX_TOTAL_TIMEOUT_MS = 45_000L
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
