package com.voidlysmart

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.Inet6Address
import java.util.concurrent.CountDownLatch
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class TraceDnsTest {
    @Test fun numericIpv4AndIpv6LiteralsAreParsedWithoutDns() {
        assertTrue(TraceDns.numericLiteral("1.1.1.1") is Inet4Address)
        assertTrue(TraceDns.numericLiteral("2001:4860:4860::8888") is Inet6Address)
        assertNull(TraceDns.numericLiteral("trace.example"))
        try {
            TraceDns.numericLiteral("999.1.1.1")
            throw AssertionError("Malformed numeric address must be rejected")
        } catch (_: java.net.UnknownHostException) {
            // Expected: malformed numeric input must not fall through to DNS.
        }
    }

    @Test fun cancellationReturnsPromptlyAndLateLegacyDnsAnswerIsIgnored() = runBlocking {
        val executor = boundedExecutor()
        val worker = BoundedDnsWorker(executor)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val received = AtomicReference<String?>(null)
        val job = launch(Dispatchers.Default) {
            try {
                received.set(awaitTraceDns(30_000) {
                    worker.execute { blockedLookup(started, release) }
                })
            } catch (_: CancellationException) {
                // Cancellation is the observable Flow/collector contract.
            }
        }
        try {
            assertTrue(withContext(Dispatchers.IO) { started.await(2, TimeUnit.SECONDS) })
            val startNanos = System.nanoTime()
            job.cancelAndJoin()
            val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
            assertTrue("Collector cancellation must not wait for blocked legacy DNS", elapsedMillis < 1_000)
            assertNull(received.get())

            try {
                worker.execute { "must-not-queue" }
                throw AssertionError("A second DNS worker/job must not accumulate")
            } catch (_: TraceDnsWorkerBusyException) {
                // One blocked API 24–28 call occupies the sole worker and the queue is empty.
            }
        } finally {
            release.countDown()
            executor.shutdownNow()
            executor.awaitTermination(2, TimeUnit.SECONDS)
        }
        assertNull("A late worker answer must not reach the cancelled collector", received.get())
    }

    @Test fun networkChangeCancelsPendingLookupAndIgnoresLateAnswer() = runBlocking {
        val changed = CompletableDeferred<Unit>()
        val pendingAnswer = CompletableDeferred<String>()
        val received = AtomicReference<String?>(null)
        val failure = AtomicReference<Throwable?>(null)
        val job = launch(Dispatchers.Default) {
            try {
                received.set(awaitTraceDns(5_000, changed) { pendingAnswer.await() })
            } catch (error: Exception) {
                failure.set(error)
            }
        }
        yield()
        changed.complete(Unit)
        job.join()
        pendingAnswer.complete("stale-address")
        assertTrue(failure.get() is TraceDnsNetworkChangedException)
        assertNull("DNS answer from the invalidated Network must be ignored", received.get())
    }

    @Test fun dnsTimeoutCancelsPendingLookupAndIgnoresLateAnswer() = runBlocking {
        val pendingAnswer = CompletableDeferred<String>()
        val received = AtomicReference<String?>(null)
        val failure = AtomicReference<Throwable?>(null)
        val job = launch(Dispatchers.Default) {
            try {
                received.set(awaitTraceDns(40) { pendingAnswer.await() })
            } catch (error: Exception) {
                failure.set(error)
            }
        }
        job.join()
        pendingAnswer.complete("late-address")
        assertTrue(failure.get() is TraceDnsTimeoutException)
        assertNull("DNS answer after timeout must be ignored", received.get())
    }

    @Test fun nativeSocketHandleClosesExactlyOnceWhenCollectorIsCancelled() = runBlocking {
        val closed = mutableListOf<Int>()
        val handle = TraceSocketHandle { closed += it }
        val job = launch {
            handle.attach(27)
            try {
                awaitCancellation()
            } finally {
                handle.close()
            }
        }
        yield()
        job.cancelAndJoin()
        handle.close()
        assertEquals(listOf(27), closed)
    }

    private fun boundedExecutor() = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS, SynchronousQueue(),
        ThreadFactory { task -> Thread(task, "TraceDnsTest").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy()
    )

    private fun blockedLookup(started: CountDownLatch, release: CountDownLatch): String {
        started.countDown()
        while (release.count != 0L) {
            try {
                release.await(20, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                // Simulate a system resolver stuck in native code that ignores interruption.
            }
        }
        return "late-address"
    }
}

class TraceDirectBypassPolicyTest {
    @Test fun api24To28FailClosedEvenWithAnActiveAppSession() {
        for (api in 24..28) {
            assertFalse(TraceDirectBypassPolicy.canBypass(
                api, ownerUid = null, appUid = 1000, sessionConnected = true,
                lockdownEnabled = null
            ))
        }
    }

    @Test fun api29RequiresConnectedSessionAndVerifiedDisabledLockdown() {
        assertTrue(TraceDirectBypassPolicy.canBypass(
            29, ownerUid = null, appUid = 1000, sessionConnected = true,
            lockdownEnabled = false
        ))
        assertFalse(TraceDirectBypassPolicy.canBypass(
            29, ownerUid = null, appUid = 1000, sessionConnected = true,
            lockdownEnabled = null
        ))
        assertFalse(TraceDirectBypassPolicy.canBypass(
            29, ownerUid = null, appUid = 1000, sessionConnected = false,
            lockdownEnabled = false
        ))
        assertFalse(TraceDirectBypassPolicy.canBypass(
            29, ownerUid = null, appUid = 1000, sessionConnected = true,
            lockdownEnabled = true
        ))
    }

    @Test fun api30RequiresPositiveVpnOwnerUidMatch() {
        assertTrue(TraceDirectBypassPolicy.canBypass(
            30, ownerUid = 1000, appUid = 1000, sessionConnected = true,
            lockdownEnabled = false
        ))
        assertFalse(TraceDirectBypassPolicy.canBypass(
            30, ownerUid = -1, appUid = 1000, sessionConnected = true,
            lockdownEnabled = false
        ))
        assertFalse(TraceDirectBypassPolicy.canBypass(
            30, ownerUid = 2000, appUid = 1000, sessionConnected = true,
            lockdownEnabled = false
        ))
    }
}

class TraceVpnOwnershipPolicyTest {
    private val engine = TraceTunnelEngine.WIREGUARD

    @Test fun api24To29RequireLiveOwnServiceAndMatchingConnectedSession() {
        for (api in 24..29) {
            assertTrue(TraceVpnOwnershipPolicy.canUseNetwork(
                api, ownerUid = null, appUid = 1000, serviceActive = true,
                sessionConnected = true, sessionEngine = engine, selectedEngine = engine
            ))
        }
        assertFalse(TraceVpnOwnershipPolicy.canUseNetwork(
            29, ownerUid = null, appUid = 1000, serviceActive = false,
            sessionConnected = true, sessionEngine = engine, selectedEngine = engine
        ))
        assertFalse(TraceVpnOwnershipPolicy.canUseNetwork(
            29, ownerUid = null, appUid = 1000, serviceActive = true,
            sessionConnected = false, sessionEngine = engine, selectedEngine = engine
        ))
        assertFalse(TraceVpnOwnershipPolicy.canUseNetwork(
            29, ownerUid = null, appUid = 1000, serviceActive = true,
            sessionConnected = true, sessionEngine = TraceTunnelEngine.AMNEZIAWG,
            selectedEngine = engine
        ))
    }

    @Test fun api30RequiresPositiveOwnerUidMatchAsWellAsOwnService() {
        assertTrue(TraceVpnOwnershipPolicy.canUseNetwork(
            30, ownerUid = 1000, appUid = 1000, serviceActive = true,
            sessionConnected = true, sessionEngine = engine, selectedEngine = engine
        ))
        assertFalse(TraceVpnOwnershipPolicy.canUseNetwork(
            30, ownerUid = null, appUid = 1000, serviceActive = true,
            sessionConnected = true, sessionEngine = engine, selectedEngine = engine
        ))
        assertFalse(TraceVpnOwnershipPolicy.canUseNetwork(
            30, ownerUid = 2000, appUid = 1000, serviceActive = true,
            sessionConnected = true, sessionEngine = engine, selectedEngine = engine
        ))
    }

    @Test fun stoppingTearingDownOrFailedServiceFailsClosedForVpnAndProtectPaths() {
        assertTrue(TraceTunnelServicePolicy.canOperate(
            activeInstance = true, stopping = false, tearingDown = false, stopFailed = false
        ))
        assertFalse(TraceTunnelServicePolicy.canOperate(
            activeInstance = false, stopping = false, tearingDown = false, stopFailed = false
        ))
        assertFalse(TraceTunnelServicePolicy.canOperate(
            activeInstance = true, stopping = true, tearingDown = false, stopFailed = false
        ))
        assertFalse(TraceTunnelServicePolicy.canOperate(
            activeInstance = true, stopping = false, tearingDown = true, stopFailed = false
        ))
        assertFalse(TraceTunnelServicePolicy.canOperate(
            activeInstance = true, stopping = false, tearingDown = false, stopFailed = true
        ))
        var protectionAttempted = false
        assertFalse(TraceTunnelServicePolicy.protectIfOperational(
            activeInstance = true, stopping = true, tearingDown = false, stopFailed = false
        ) { protectionAttempted = true; true })
        assertFalse(TraceTunnelServicePolicy.protectIfOperational(
            activeInstance = true, stopping = false, tearingDown = true, stopFailed = false
        ) { protectionAttempted = true; true })
        assertFalse(TraceTunnelServicePolicy.protectIfOperational(
            activeInstance = true, stopping = false, tearingDown = false, stopFailed = true
        ) { protectionAttempted = true; true })
        assertFalse(protectionAttempted)
    }

    @Test fun directProbeSendAndStopTransitionAreSerialized() {
        val lock = Any()
        val probeEntered = CountDownLatch(1)
        val finishProbe = CountDownLatch(1)
        var stopping = false
        var sent = false
        val probe = Thread {
            TraceTunnelServicePolicy.runIfOperational(lock, { !stopping }) {
                probeEntered.countDown()
                finishProbe.await()
                sent = true
            }
        }
        val stop = Thread {
            synchronized(lock) { stopping = true }
        }

        probe.start()
        try {
            assertTrue(probeEntered.await(2, TimeUnit.SECONDS))
            stop.start()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (stop.state != Thread.State.BLOCKED && System.nanoTime() < deadline) Thread.yield()
            assertEquals("Stop must wait for the in-flight send", Thread.State.BLOCKED, stop.state)
            assertFalse(stopping)
        } finally {
            finishProbe.countDown()
        }
        probe.join(2_000)
        stop.join(2_000)
        assertFalse(probe.isAlive)
        assertFalse(stop.isAlive)
        assertTrue(sent)
        assertTrue(stopping)

        var sentAfterStop = false
        assertFalse(TraceTunnelServicePolicy.runIfOperational(lock, { !stopping }) {
            sentAfterStop = true
        })
        assertFalse(sentAfterStop)
    }
}

class TraceNetworkChangeGateTest {
    @Test fun networkInvalidationAndProbeSendHaveOneOrderingPoint() {
        val gate = TraceNetworkChangeGate()
        val probeEntered = CountDownLatch(1)
        val finishProbe = CountDownLatch(1)
        var sent = false
        val probe = Thread {
            gate.runIfUnchanged(isValid = { true }) {
                probeEntered.countDown()
                finishProbe.await()
                sent = true
            }
        }
        val networkChange = Thread { gate.markChanged() }

        probe.start()
        try {
            assertTrue(probeEntered.await(2, TimeUnit.SECONDS))
            networkChange.start()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (networkChange.state != Thread.State.BLOCKED && System.nanoTime() < deadline)
                Thread.yield()
            assertEquals("Network invalidation must wait for the in-flight send",
                Thread.State.BLOCKED, networkChange.state)
        } finally {
            finishProbe.countDown()
        }
        probe.join(2_000)
        networkChange.join(2_000)
        assertFalse(probe.isAlive)
        assertFalse(networkChange.isAlive)
        assertTrue(sent)
        assertTrue(gate.isChanged())

        var sentAfterChange = false
        assertFalse(gate.runIfUnchanged(isValid = { true }) { sentAfterChange = true })
        assertFalse(sentAfterChange)
    }
}
