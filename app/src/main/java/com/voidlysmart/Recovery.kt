package com.voidlysmart

/**
 * One instance belongs to a single foreground session. A round visits each eligible
 * exit at most once. Only a stable, verified connection renews the retry budget.
 */
internal class Recovery(private val settings: Settings) {
    private var round = 1
    private val refreshed = mutableSetOf<String>()
    private var preferred = settings.selected

    fun candidates(rows: List<Server>): List<Server> {
        val chosen = rows.firstOrNull { it.id == preferred }
        if (chosen != null) return order(rows, settings.copy(selected = preferred))
        // A refresh may remove the current peer. Never switch peers without consent.
        if (!settings.failover) return emptyList()
        return alternatives(rows, settings)
    }

    fun onFailure(id: String, problem: Problem, connectedMs: Long): Boolean {
        return when (problem) {
            Problem.Lost -> {
                if (connectedMs >= STABLE_MS) {
                    round = 1
                    refreshed.clear()
                }
                preferred = id
                settings.reconnect
            }
            Problem.Network, Problem.Backend, Problem.Timeout -> true
            else -> false
        }
    }

    fun shouldRefresh(source: String): Boolean = settings.refresh && refreshed.add(source)

    fun nextDelayMs(): Long? {
        if (!settings.reconnect) return null
        val backoff = minOf(60_000L, 2_500L shl (round - 1))
        if (round < 6) round++
        return backoff
    }

    private companion object {
        const val STABLE_MS = 180_000L
    }
}

internal fun alternatives(rows: List<Server>, settings: Settings) =
    rows.filter { !it.awg || settings.allowsAwg }
        .sortedWith(compareBy<Server> { it.failed }.thenBy { !it.favorite }.thenBy { it.latency ?: Long.MAX_VALUE })
