package com.voidlysmart

import android.app.Service
import android.content.*
import android.net.VpnService
import android.os.*
import android.os.Process
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

// Keep the two Go runtimes in different processes. Both ends of this private
// binding run under the same app UID. Never put configuration in an Intent.
class AwgWorkerService : Service() {
    private var engine: AwgEngine? = null
    private val worker = object : IAwgWorker.Stub() {
        private fun authorize() = check(Binder.getCallingUid() == Process.myUid())
        override fun workerPid(): Int {
            authorize()
            return Process.myPid()
        }

        @Synchronized override fun startTunnel(config: ByteArray): Boolean = try {
            authorize()
            check(config.size in 1..131072 && engine == null)
            check(VpnService.prepare(applicationContext) == null)
            val instance = AwgEngine(applicationContext)
            engine = instance
            runBlocking { applicationContext.prepareEngineService(true) }
            instance.start(config.decodeToString(throwOnInvalidSequence = true))
            true
        } catch (_: Exception) { false }
        catch (_: LinkageError) { false }
        finally { config.fill(0) }

        @Synchronized override fun sample(): LongArray {
            authorize()
            val stats = try { engine?.counters() } catch (_: Exception) { null }
            return if (stats == null) longArrayOf() else longArrayOf(stats.handshake, stats.rx, stats.tx)
        }

        @Synchronized override fun closeTunnel(): Boolean {
            authorize()
            return try {
                engine?.close()
                engine = null
                true
            } catch (_: Exception) { false }
        }
    }

    override fun onBind(intent: Intent) = worker
    override fun onDestroy() {
        // Also release the native tunnel if the coordinator process disappears.
        worker.closeTunnel()
        super.onDestroy()
    }
}

internal class RemoteAwg private constructor(
    private val context: Context,
    private val connection: ServiceConnection,
    private val worker: IAwgWorker
) : TunnelEngine {
    val pid get() = worker.workerPid()

    override fun start(text: String) {
        val bytes = text.toByteArray()
        try { check(worker.startTunnel(bytes)) } finally { bytes.fill(0) }
    }

    override fun counters(): Counters? {
        val sample = worker.sample()
        return if (sample.size == 3) Counters(sample[0], sample[1], sample[2]) else null
    }

    override fun close() {
        try { check(worker.closeTunnel()) }
        catch (_: DeadObjectException) {
            // The kernel has already closed this process's tunnel descriptor.
        } finally { context.unbindService(connection) }
    }

    companion object {
        suspend fun bind(context: Context): RemoteAwg {
            val ready = CompletableDeferred<IAwgWorker?>()
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                    ready.complete(IAwgWorker.Stub.asInterface(binder))
                }
                override fun onServiceDisconnected(name: ComponentName) { ready.complete(null) }
                override fun onNullBinding(name: ComponentName) { ready.complete(null) }
                override fun onBindingDied(name: ComponentName) { ready.complete(null) }
            }
            val intent = Intent(context, AwgWorkerService::class.java)
            check(context.bindService(intent, connection, Context.BIND_AUTO_CREATE))
            var acquired = false
            try {
                val worker = checkNotNull(withTimeoutOrNull(10000) { ready.await() })
                check(worker.workerPid() != Process.myPid())
                return RemoteAwg(context, connection, worker).also { acquired = true }
            } finally {
                if (!acquired) context.unbindService(connection)
            }
        }
    }
}
