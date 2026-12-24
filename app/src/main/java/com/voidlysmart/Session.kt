package com.voidlysmart

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class Phase { Disconnected, Connecting, Connected, Failed, Reconnecting, Disconnecting }
enum class Problem { Permission, NoServer, MissingApps, DisabledAwg, Dns, Profile, Network, Backend, Timeout, Lost, Foreground, Stop }

data class Speed(val down: Long, val up: Long)

internal class SpeedMeter {
    private var previous: Counters? = null
    private var time = 0L
    fun sample(current: Counters?, now: Long): Speed? {
        val last = previous
        val ms = now - time
        previous = current
        time = now
        if (last == null || current == null || ms <= 0 || current.rx < last.rx || current.tx < last.tx) return null
        fun rate(bytes: Long) = (bytes * 1000.0 / ms).toLong()
        return Speed(rate(current.rx - last.rx), rate(current.tx - last.tx))
    }
}

data class Status(
    val phase: Phase = Phase.Disconnected,
    val id: String? = null,
    val problem: Problem? = null,
    val counters: Counters? = null,
    val seconds: Long = 0,
    val speed: Speed? = null,
    val probe: TunnelProbe? = null,
    val tunnelIp: String? = null,
    val exitIp: String? = null,
    val tunnelEngine: TraceTunnelEngine? = null,
    val route: ConnectionRoute? = null
) {
    val switchable get() = !id.isNullOrBlank() &&
        (phase == Phase.Connecting || phase == Phase.Reconnecting || phase == Phase.Connected)

    fun canSwitch(from: String?, target: String?) =
        switchable && id == from && !target.isNullOrBlank() && target != id

    fun canRemove(profileId: String) = !busy || (switchable && id != profileId)

    val busy get() = phase != Phase.Failed && phase != Phase.Disconnected
}
enum class Stage { WG, AWG, ResolveEndpoint, DnsConfigured, WaitHandshake, HandshakeVerified, Retry, NetworkChanged, Route }
data class Event(val at: Long, val phase: Phase, val problem: Problem?, val stage: Stage? = null,
    val millis: Long? = null, val count: Int? = null, val network: LinkKind? = null,
    val previous: LinkKind? = null, val engine: TraceTunnelEngine? = null, val trace: TraceStatus? = null)
enum class LinkKind { WiFi, Cellular, Ethernet, Other, Offline }

fun Event.details(): String = listOfNotNull(
    previous?.let { "$it →" }, network, engine, trace,
    count?.let { if(stage == Stage.Retry) "#$it" else it.toString() },
    millis?.let { "$it ms" }
).joinToString(" ")
fun List<Event>.report() = asReversed().joinToString("\n") {
    listOfNotNull(it.at, it.phase, it.stage, it.problem, it.details().ifBlank { null }).joinToString(" ")
}

object Session {
    // Keep exception messages, causes, arguments and packet data out of diagnostics.
    @Volatile internal var lastFault: String? = null
        private set
    internal fun clearFault() { lastFault = null }
    internal fun fault(error: Throwable): Problem {
        val reason = when (error) {
            is com.wireguard.android.backend.BackendException -> error.reason.name
            is org.amnezia.awg.backend.BackendException -> error.reason.name
            else -> null
        }
        val where = error.stackTrace.take(4).joinToString(" ") { "${it.fileName}#${it.lineNumber}" }
        lastFault = "${error.javaClass.simpleName} ${reason.orEmpty()} $where"
        return when (reason) {
            "VPN_NOT_AUTHORIZED" -> Problem.Permission
            "DNS_RESOLUTION_FAILURE" -> Problem.Network
            "TUNNEL_MISSING_CONFIG" -> Problem.Profile
            else -> Problem.Backend
        }
    }
    private val statusFlow = MutableStateFlow(Status())
    private val history = MutableStateFlow<List<Event>>(emptyList())
    val current = statusFlow.asStateFlow()
    val events = history.asStateFlow()
    private val rates = MutableStateFlow<List<Speed>>(emptyList())
    val samples = rates.asStateFlow()
    @Synchronized fun note(stage: Stage, millis: Long? = null, count: Int? = null,
        network: LinkKind? = null, previous: LinkKind? = null, trace: TraceStatus? = null) {
        history.update { (listOf(Event(System.currentTimeMillis(), current.value.phase, null, stage, millis, count, network, previous, trace = trace)) + it).take(100) }
    }
    fun clearHistory() { history.value = emptyList() }
    @Synchronized fun clearFailure() {
        if (current.value.phase == Phase.Failed) publish(Status())
    }
    @Synchronized fun publish(status: Status) {
        val prev = current.value
        if (status.phase != Phase.Connected || prev.route !== status.route) rates.value = emptyList()
        status.speed?.let { sample -> if(status.phase == Phase.Connected && status.seconds != prev.seconds)
            rates.value = (rates.value + sample).takeLast(30) }
        statusFlow.value = status
        if (prev.phase != status.phase || prev.problem != status.problem || prev.id != status.id) {
            history.update { (listOf(Event(System.currentTimeMillis(), status.phase, status.problem, engine=status.tunnelEngine)) + it).take(100) }
        }
    }
    fun fail(problem: Problem) = publish(Status(Phase.Failed, problem = problem))
}

enum class Check { Waiting, Verified, TimedOut, Lost }
fun verify(stats: Counters?, startWall: Long, elapsed: Long, now: Long, connected: Boolean): Check {
    if (stats == null) return Check.Lost
    if (stats.handshake > 0 && stats.handshake >= startWall - 1000 &&
        now - stats.handshake in -2000L..180_000L) return Check.Verified
    return when {
        connected -> Check.Lost
        elapsed >= 20_000L -> Check.TimedOut
        else -> Check.Waiting
    }
}

fun fastest(rows: List<Server>, settings: Settings): Server? =
    rows.filter { !it.failed && it.latency != null && (!it.awg || settings.allowsAwg) }
        .minByOrNull { it.latency!! }

fun order(rows: List<Server>, s: Settings): List<Server> {
    val first = rows.firstOrNull { it.id == s.selected } ?: return emptyList()
    if (!s.failover || (first.awg && !s.allowsAwg)) return listOf(first)
    return listOf(first) + alternatives(rows.filter { it.id != first.id }, s)
}
