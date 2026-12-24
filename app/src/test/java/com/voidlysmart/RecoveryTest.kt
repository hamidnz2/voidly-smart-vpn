package com.voidlysmart

import org.junit.Assert.*
import org.junit.Test

class RecoveryTest {
    private val first = Server("a", "A", byteArrayOf(), false, source = "feed")
    private val second = first.copy(id = "b", label = "B")
    private val settings = Settings(selected = first.id, refresh = true)

    @Test fun reconnectBackoffIsCappedAndPersistsAcrossShortConnections() {
        val policy = Recovery(settings)
        for (next in listOf(2500L, 5000L, 10000L, 20000L, 40000L, 60000L)) {
            assertTrue(policy.onFailure(first.id, Problem.Lost, 1500))
            assertEquals(next, policy.nextDelayMs())
        }
        repeat(100) { assertEquals(60_000L, policy.nextDelayMs()) }
    }

    @Test fun stablePeerRenewsBudgetAndFeedRefresh() {
        val policy = Recovery(settings.copy(failover = true))
        assertTrue(policy.shouldRefresh("feed"))
        assertTrue(policy.shouldRefresh("other"))
        policy.nextDelayMs()
        policy.onFailure(second.id, Problem.Lost, 179999)
        assertFalse(policy.shouldRefresh("feed"))
        assertEquals(5000L, policy.nextDelayMs())
        policy.onFailure(second.id, Problem.Lost, 180000)
        assertEquals(second.id, policy.candidates(listOf(first, second)).first().id)
        assertTrue(policy.shouldRefresh("feed"))
        assertEquals(2500L, policy.nextDelayMs())
    }

    @Test fun optOutSurvivesRemovedPeerAndFailure() {
        val policy = Recovery(settings.copy(reconnect = false, refresh = false))
        assertTrue(policy.candidates(listOf(second)).isEmpty())
        assertFalse(policy.shouldRefresh("feed"))
        assertFalse(policy.onFailure(first.id, Problem.Lost, 999999))
        assertNull(policy.nextDelayMs())
        val allowed = Recovery(settings.copy(failover = true))
        assertEquals(listOf(second), allowed.candidates(listOf(second, first.copy(id = "c", awg = true))))
    }

    @Test fun onlyTransportFailuresCanRetry() {
        for (problem in Problem.entries) {
            val policy = Recovery(settings)
            val canRetry = problem in setOf(Problem.Network, Problem.Backend, Problem.Timeout, Problem.Lost)
            assertEquals(problem.name, canRetry, policy.onFailure(first.id, problem, 0))
        }
    }
}
