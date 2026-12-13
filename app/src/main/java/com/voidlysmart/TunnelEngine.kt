package com.voidlysmart

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.VpnService
import android.os.IBinder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import org.amnezia.awg.backend.AbstractBackend
import org.amnezia.awg.backend.GoBackend as AmneziaBackend
import org.amnezia.awg.backend.Tunnel as AmneziaTunnel
import org.amnezia.awg.backend.NoopTunnelActionHandler
import org.amnezia.awg.config.Config as AmneziaConfig

data class Counters(val handshake: Long, val rx: Long, val tx: Long)

// Both libraries wait only two seconds for their VpnService on cold start.
// Wait for Android to create it before entering the blocking native call.
internal suspend fun Context.prepareEngineService(awg: Boolean) {
    val type = if (awg) AbstractBackend.VpnService::class.java else GoBackend.VpnService::class.java
    val ready = CompletableDeferred<Boolean>()
    val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) { ready.complete(true) }
        override fun onServiceDisconnected(name: ComponentName) { ready.complete(false) }
        override fun onNullBinding(name: ComponentName) { ready.complete(false) }
        override fun onBindingDied(name: ComponentName) { ready.complete(false) }
    }
    val intent = Intent(this, type)
    checkNotNull(startService(intent))
    val bound = bindService(Intent(intent).setAction(VpnService.SERVICE_INTERFACE), connection, Context.BIND_AUTO_CREATE)
    try {
        check(bound && withTimeoutOrNull(10_000) { ready.await() } == true)
    } finally {
        if (bound) unbindService(connection)
    }
}

interface TunnelEngine : AutoCloseable {
    fun start(text: String)
    fun counters(): Counters?
}

class WireGuardEngine(private val context: Context) : TunnelEngine {
    private val backend = GoBackend(context)
    @Volatile private var down = false
    private val tunnel = object : Tunnel {
        override fun getName() = "VoidlySmart"
        override fun onStateChange(newState: Tunnel.State) { down = newState == Tunnel.State.DOWN }
    }
    override fun start(text: String) {
        check(backend.setState(tunnel, Tunnel.State.UP, Config.parse(text.byteInputStream())) == Tunnel.State.UP)
    }
    override fun counters(): Counters? {
        if (down || backend.getState(tunnel) != Tunnel.State.UP) return null
        val stats = backend.getStatistics(tunnel)
        val stamp = stats.peers().singleOrNull()?.let { stats.peer(it)?.latestHandshakeEpochMillis() }
        return Counters(stamp ?: 0, stats.totalRx(), stats.totalTx())
    }
    override fun close() {
        try { backend.setState(tunnel, Tunnel.State.DOWN, null) }
        finally { context.stopService(Intent(context, GoBackend.VpnService::class.java)) }
    }
}

class AwgEngine(private val context: Context) : TunnelEngine {
    private val backend = AmneziaBackend(context, NoopTunnelActionHandler())
    @Volatile private var down = false
    private val tunnel = object : AmneziaTunnel {
        override fun getName() = "VoidlySmart"
        override fun isIpv4ResolutionPreferred() = true
        override fun isMetered() = false
        override fun onStateChange(newState: AmneziaTunnel.State) { down = newState == AmneziaTunnel.State.DOWN }
    }
    override fun start(text: String) {
        val config = AmneziaConfig.parse(text.byteInputStream())
        check(backend.setState(tunnel, AmneziaTunnel.State.UP, config) == AmneziaTunnel.State.UP)
    }
    override fun counters(): Counters? {
        if (down || backend.getState(tunnel) != AmneziaTunnel.State.UP) return null
        val stats = backend.getStatistics(tunnel)
        val stamp = stats.peers().singleOrNull()?.let { stats.peer(it)?.latestHandshakeEpochMillis() }
        return Counters(stamp ?: 0, stats.totalRx(), stats.totalTx())
    }
    override fun close() {
        try { backend.setState(tunnel, AmneziaTunnel.State.DOWN, null) }
        finally { context.stopService(Intent(context, AbstractBackend.VpnService::class.java)) }
    }
}
