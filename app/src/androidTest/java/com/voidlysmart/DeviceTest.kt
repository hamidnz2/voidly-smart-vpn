package com.voidlysmart

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wireguard.android.backend.GoBackend
import org.amnezia.awg.backend.NoopTunnelActionHandler
import org.amnezia.awg.backend.GoBackend as AwgBackend
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun nativeBackendsLoad() {
        kotlinx.coroutines.runBlocking {
            RemoteAwg.bind(context.applicationContext).use { remote ->
                assertNotEquals(android.os.Process.myPid(), remote.pid)
                assertNull(remote.counters())
            }
        }
        assertTrue(GoBackend(context).version.isNotBlank())
        assertTrue(AwgBackend(context, NoopTunnelActionHandler()).version.isNotBlank())
    }

    @Test fun onlyCoordinatorReceivesAlwaysOn() {
        val intent = android.content.Intent(android.net.VpnService.SERVICE_INTERFACE).setPackage(context.packageName)
        val services = context.packageManager.queryIntentServices(intent, android.content.pm.PackageManager.GET_META_DATA)
        assertEquals(1, services.size)
        val info = services.single().serviceInfo
        assertEquals(TunnelService::class.java.name, info.name)
        assertTrue(info.metaData.getBoolean("android.net.VpnService.SUPPORTS_ALWAYS_ON"))
        assertEquals(android.Manifest.permission.BIND_VPN_SERVICE, info.permission)
    }

    @Test fun shareEncryptedRowThroughProvider() {
        fun key() = java.util.Base64.getEncoder().encodeToString(ByteArray(32).apply { java.security.SecureRandom().nextBytes(this) })
        val text = """
            [Interface]
            PrivateKey = ${key()}
            Address = 10.1.1.3/32
            [Peer]
            PublicKey = ${key()}
            Endpoint = server.example:51820
            AllowedIPs = 0.0.0.0/0
        """.trimIndent()
        val raw = Profile.batch(text).single().render()
        val id = UUID.randomUUID().toString()
        val row = Server(id, "Temporary", Vault.seal("profile/$id", raw), false)
        val uri = ConfGrant.create(row, android.os.SystemClock.elapsedRealtime(), raw.toByteArray().size.toLong())
        val read = context.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
        assertTrue(read == raw)
        assertTrue(ProfileLink.decode(ProfileLink.encode(read)) == raw)
        val bmp = android.graphics.Bitmap.createBitmap(Qr.pixels(raw, 900), 900, 900, android.graphics.Bitmap.Config.ARGB_8888)
        val png = java.io.ByteArrayOutputStream()
        assertTrue(bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, png))
        assertTrue(Qr.fromImage(png.toByteArray()) == raw)
    }

    @Test fun androidKeystoreAuthenticatedRoundTrip() {
        val token = UUID.randomUUID().toString()
        val sealed = Vault.seal("test", token)
        assertTrue(Vault.open("test", sealed) == token)
        assertTrue(runCatching { Vault.open("wrong", sealed) }.isFailure)
    }
}
