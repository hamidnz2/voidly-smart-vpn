package com.voidlysmart

import android.content.Intent
import android.net.VpnService
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wireguard.crypto.KeyPair
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.UUID

/** Disposable CI emulator only. The runner receives just the client PUBLIC key. */
@RunWith(AndroidJUnit4::class)
class HandshakeTest {
    @Test fun sessionAndTraffic() {
        val server = InstrumentationRegistry.getArguments().getString("peer")
        assumeTrue(server != null)
        val inst = InstrumentationRegistry.getInstrumentation()
        val app = inst.targetContext.applicationContext as SmartApp
        val activity = inst.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val pair = KeyPair()
        val pub = File(app.filesDir, "ci-client.pub")
        val previous = app.settings.value
        val repo = app.repository
        val service = Intent(app, TunnelService::class.java)
        try {
            assertNull(VpnService.prepare(app))
            pub.writeText(pair.publicKey.toBase64())
            runBlocking(Dispatchers.IO) {
                for (useAwg in listOf(false, true)) {
                    val engine = if (useAwg) "AmneziaWG" else "WireGuard"
                    inst.sendStatus(0, android.os.Bundle().apply { putString("stream", "Starting $engine\n") })
                    // AWG client mode with junk packets only uses standard WG packet headers.
                    val profile = """
                        [Interface]
                        PrivateKey = ${pair.privateKey.toBase64()}
                        Address = 192.0.2.2/32
                        DNS = 192.0.2.1
                        [Peer]
                        PublicKey = $server
                        Endpoint = 10.0.2.2:50128
                        AllowedIPs = 0.0.0.0/0
                        PersistentKeepalive = 2
                    """.trimIndent()
                    val row = repo.add(profile, "CI").single()
                    val next = repo.add(profile, "Second profile").single()
                    // An unused local port keeps the initial profile from ever handshaking.
                    val stalled = repo.add(profile.replace(":50128", ":50127"), "No listener").single()
                    try {
                        app.change { Settings(selected = stalled.id, awg = useAwg, reconnect = true,
                            engine = if (useAwg) EngineMode.AmneziaWG else EngineMode.WireGuard,
                            mode = Split.Include, apps = setOf(app.packageName)) }
                        app.startForegroundService(service)
                        val pending = if (useAwg) Phase.Reconnecting else Phase.Connecting
                        withTimeout(45000) {
                            Session.current.first { it.phase == pending && it.id == stalled.id }
                        }
                        app.startService(Intent(service).setAction(TunnelService.SWITCH)
                            .putExtra("from", stalled.id).putExtra("target", row.id))
                        val result = withTimeout(35000) {
                            Session.current.first { it.phase == Phase.Failed || it.phase == Phase.Connected }
                        }
                        assertEquals("$engine session ${result.problem} ${Session.lastFault.orEmpty()}",
                            Phase.Connected, result.phase)
                        assertEquals(row.id, result.id)
                        assertTrue(result.counters!!.handshake > 0)
                        val route = requireNotNull(result.route)
                        assertEquals("10.0.2.2", route.endpoint)
                        val trace = withTimeout(8500) {
                            route.measurement.first { it.hops.isNotEmpty() || it.status != TraceStatus.RUNNING }
                        }
                        assertEquals(TraceMode.DIRECT, trace.mode)
                        assertEquals(route.endpoint, trace.target)
                        assertTrue("No automatic probe: ${trace.error}", trace.hops.isNotEmpty())
                        assertEquals(if (useAwg) Stage.AWG else Stage.WG,
                            Session.events.value.first { it.stage == Stage.WG || it.stage == Stage.AWG }.stage)
                        DatagramSocket().use { socket ->
                            socket.soTimeout = 5000
                            socket.connect(InetAddress.getByName("192.0.2.1"), 50129)
                            val nonce = UUID.randomUUID().toString().toByteArray()
                            socket.send(DatagramPacket(nonce, nonce.size))
                            val response = DatagramPacket(ByteArray(128), 128)
                            socket.receive(response)
                            assertArrayEquals(nonce, response.data.copyOf(response.length))
                        }
                        withTimeout(10000) { Session.current.first { (it.counters?.rx ?: 0) > 0 } }
                        app.startService(Intent(service).setAction(TunnelService.SWITCH)
                            .putExtra("from", row.id).putExtra("target", next.id))
                        val switched = withTimeout(35000) {
                            Session.current.first { it.phase == Phase.Failed ||
                                (it.phase == Phase.Connected && it.id == next.id) }
                        }
                        assertEquals(Phase.Connected, switched.phase)
                        assertTrue(switched.counters!!.handshake > 0)
                        assertEquals(next.id, app.settings.value.selected)
                        assertNotSame(route, switched.route)
                        assertNotEquals(true, switched.route?.network?.let { network ->
                            app.getSystemService(android.net.ConnectivityManager::class.java)
                                .getNetworkCapabilities(network)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)
                        })
                        inst.sendStatus(0, android.os.Bundle().apply {
                            putString("stream", "$engine handshake and UDP echo verified\n")
                        })
                    } finally {
                        app.startService(Intent(service).setAction(TunnelService.STOP))
                        withTimeout(10000) { Session.current.first { !it.busy } }
                        repo.remove(row)
                        repo.remove(next)
                        repo.remove(stalled)
                        delay(1500)
                    }
                    assertEquals(Phase.Disconnected, Session.current.value.phase)
                    inst.sendStatus(0, android.os.Bundle().apply { putString("stream", "$engine stopped\n") })
                }
            }
        } finally {
            pub.delete()
            app.change { previous }
            inst.runOnMainSync { activity.finish() }
        }
    }
}
