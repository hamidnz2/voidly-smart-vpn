package com.voidlysmart

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

enum class Phase { Disconnected, Connecting, Connected, Failed, Reconnecting, Disconnecting }
enum class Problem { Permission, NoServer, MissingApps, DisabledAwg, Dns, Profile, Network, Backend, Timeout, Lost, Foreground, Stop }

data class Status(
    val phase: Phase = Phase.Disconnected,
    val id: String? = null,
    val problem: Problem? = null,
    val counters: Counters? = null,
    val seconds: Long = 0
) {
    val busy get() = phase != Phase.Failed && phase != Phase.Disconnected
}
data class Event(val at: Long, val phase: Phase, val problem: Problem?)

object Session {
    val current = MutableStateFlow(Status())
    val events = MutableStateFlow<List<Event>>(emptyList())
    @Synchronized fun publish(status: Status) {
        val prev = current.value
        current.value = status
        if (prev.phase != status.phase || prev.problem != status.problem || prev.id != status.id) {
            events.update { (listOf(Event(System.currentTimeMillis(), status.phase, status.problem)) + it).take(100) }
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

fun order(rows: List<Server>, s: Settings): List<Server> {
    val first = rows.firstOrNull { it.id == s.selected } ?: return emptyList()
    if (!s.failover || (first.awg && !s.awg)) return listOf(first)
    return listOf(first) + rows.filter { it.id != first.id && (!it.awg || s.awg) }
        .sortedWith(compareBy<Server> { it.failed }.thenBy { !it.favorite }.thenBy { it.latency ?: Long.MAX_VALUE })
}
