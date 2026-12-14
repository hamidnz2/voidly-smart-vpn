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

    @Test fun androidKeystoreAuthenticatedRoundTrip() {
        val token = UUID.randomUUID().toString()
        val sealed = Vault.seal("test", token)
        assertTrue(Vault.open("test", sealed) == token)
        assertTrue(runCatching { Vault.open("wrong", sealed) }.isFailure)
    }
}
