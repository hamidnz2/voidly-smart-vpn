package com.voidlysmart

import android.net.DnsResolver
import android.net.Network
import android.os.Build
import android.os.CancellationSignal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.Callable
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Network-bound endpoint resolution. There is deliberately no default-network fallback. */
internal object TraceDns {
    const val TIMEOUT_MILLIS = 5_000L

    private val legacyWorker = BoundedDnsWorker(
        ThreadPoolExecutor(
            1,
            1,
            0L,
            TimeUnit.MILLISECONDS,
            SynchronousQueue(),
            ThreadFactory { task -> Thread(task, "Voidly-Trace-DNS").apply { isDaemon = true } },
            ThreadPoolExecutor.AbortPolicy()
        )
    )

    private val callbackExecutor = Executor { callback -> callback.run() }

    suspend fun resolve(
        network: Network,
        host: String,
        networkChanged: Deferred<Unit>
    ): List<InetAddress> {
        if (networkChanged.isCompleted) throw TraceDnsNetworkChangedException()
        numericLiteral(host)?.let { return listOf(it) }
        return awaitTraceDns(TIMEOUT_MILLIS, networkChanged) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                resolveWithDnsResolver(network, host)
            } else {
                legacyWorker.execute { network.getAllByName(host).toList() }
            }
        }
    }

    /** Returns null for a DNS name; malformed numeric-looking literals fail instead of resolving. */
    internal fun numericLiteral(host: String): InetAddress? {
        val candidate = host.removeSurrounding("[", "]")
        if (candidate.isEmpty()) return null
        if (candidate.all { it in '0'..'9' || it == '.' }) {
            val octets = candidate.split('.')
            if (octets.size != 4) throw UnknownHostException()
            val bytes = ByteArray(4)
            octets.forEachIndexed { index, octet ->
                val value = octet.toIntOrNull()
                if (value == null || value !in 0..255) throw UnknownHostException()
                bytes[index] = value.toByte()
            }
            return InetAddress.getByAddress(bytes)
        }
        if (':' in candidate) {
            if (candidate.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' && it != ':' && it != '.' })
                throw UnknownHostException()
            return InetAddress.getByName(candidate)
        }
        return null
    }

    @Suppress("NewApi")
    private suspend fun resolveWithDnsResolver(network: Network, host: String): List<InetAddress> =
        suspendCancellableCoroutine { continuation ->
            val cancellation = CancellationSignal()
            continuation.invokeOnCancellation { cancellation.cancel() }
            if (!continuation.isActive) return@suspendCancellableCoroutine
            try {
                DnsResolver.getInstance().query(
                    network,
                    host,
                    DnsResolver.FLAG_EMPTY,
                    callbackExecutor,
                    cancellation,
                    object : DnsResolver.Callback<List<InetAddress>> {
                        override fun onAnswer(answer: List<InetAddress>, rcode: Int) {
                            if (continuation.isActive) {
                                if (rcode == 0 && answer.isNotEmpty()) continuation.resume(answer)
                                else continuation.resumeWithException(UnknownHostException())
                            }
                        }

                        override fun onError(error: DnsResolver.DnsException) {
                            if (continuation.isActive) {
                                val failure = UnknownHostException()
                                failure.initCause(error)
                                continuation.resumeWithException(failure)
                            }
                        }
                    }
                )
            } catch (failure: Exception) {
                if (continuation.isActive) continuation.resumeWithException(failure)
            }
        }
}

/** Race a lookup against cancellation, a network change, and the fixed DNS deadline. */
internal suspend fun <T : Any> awaitTraceDns(
    timeoutMillis: Long,
    networkChanged: Deferred<Unit> = CompletableDeferred(),
    lookup: suspend () -> T
): T = coroutineScope {
    if (networkChanged.isCompleted) throw TraceDnsNetworkChangedException()
    val operation = async { lookup() }
    try {
        val result = withTimeoutOrNull(timeoutMillis) {
            select<T> {
                networkChanged.onAwait { throw TraceDnsNetworkChangedException() }
                operation.onAwait { it }
            }
        } ?: throw TraceDnsTimeoutException()
        if (networkChanged.isCompleted) throw TraceDnsNetworkChangedException()
        result
    } finally {
        if (operation.isActive) operation.cancel()
    }
}

/**
 * API 24–28 Network.getAllByName() is blocking and does not expose physical cancellation.
 * Cancellation interrupts its worker and returns to the caller immediately, but a resolver
 * stuck in native/system code may keep that one worker occupied until the call itself returns.
 * The executor has exactly one worker and no queue, so stuck DNS cannot accumulate workers or
 * pending jobs; later resolution attempts fail closed while that worker remains occupied.
 */
internal class BoundedDnsWorker(private val executor: java.util.concurrent.Executor) {
    suspend fun <T : Any> execute(lookup: () -> T): T = suspendCancellableCoroutine { continuation ->
        lateinit var task: FutureTask<Unit>
        task = FutureTask(Callable {
            try {
                val answer = lookup()
                if (!task.isCancelled && continuation.isActive) continuation.resume(answer)
            } catch (failure: Exception) {
                if (!task.isCancelled && continuation.isActive) continuation.resumeWithException(failure)
            }
            Unit
        })
        continuation.invokeOnCancellation { task.cancel(true) }
        try {
            executor.execute(task)
        } catch (_: RejectedExecutionException) {
            if (continuation.isActive) continuation.resumeWithException(TraceDnsWorkerBusyException())
        }
    }
}

internal class TraceDnsTimeoutException : Exception()
internal class TraceDnsNetworkChangedException : Exception()
internal class TraceDnsWorkerBusyException : UnknownHostException()
