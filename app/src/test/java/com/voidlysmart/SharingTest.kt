package com.voidlysmart

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SharingTest {
    @Test fun linkRoundTrip() {
        val p = Profile.batch(profile(randomKey())).single().render()
        val link = ProfileLink.encode(p)
        assertTrue(link.startsWith("voidly://"))
        assertEquals(p, ProfileLink.decode(" $link "))
        assertEquals(p, ProfileLink.decode(p))
        assertTrue(runCatching { ProfileLink.decode(link + "!") }.isFailure)
        assertTrue(runCatching { ProfileLink.decode(ProfileLink.encode(p + p)) }.isFailure)
    }

    @Test fun temporaryFileAndGroups() {
        val row = Server("x", "VPN", byteArrayOf(), false)
        val uri = ConfGrant.create(row, 100, 512)
        assertEquals("Voidly.conf", uri.lastPathSegment)
        assertEquals(row, ConfGrant.find(uri, 101))
        assertNull(ConfGrant.find(uri, 120100))
        ConfGrant.create(row, 200, 512)
        assertNull(ConfGrant.find(uri, 201))
        val groups = serverGroups(listOf(row, row.copy(label = "Voidly de"), row.copy(source = "a"),
            row.copy(source = "b"), row.copy(source = "a")))
        assertEquals(setOf("manual", "voidly", "a", "b"), groups.keys)
        assertEquals(2, groups["a"]?.size)
    }

    @Test fun providerReportsNameSizeAndRejectsWrites() {
        val row = Server("x", "VPN", byteArrayOf(), false)
        val uri = ConfGrant.create(row, android.os.SystemClock.elapsedRealtime(), 512)
        val provider = ConfProvider()
        provider.query(uri, null, null, null, null).use {
            assertTrue(it.moveToFirst())
            assertEquals("Voidly.conf", it.getString(0))
            assertEquals(512L, it.getLong(1))
        }
        assertThrows(java.io.FileNotFoundException::class.java) { provider.openFile(uri, "rw") }
    }

    @Test fun sampleByElapsedTimeAndReset() {
        val meter = SpeedMeter()
        assertNull(meter.sample(Counters(1, 40, 10), 100))
        assertEquals(Speed(1000, 200), meter.sample(Counters(1, 1540, 310), 1600))
        assertEquals(Speed(0, 0), meter.sample(Counters(1, 1540, 310), 2600))
        assertNull(meter.sample(Counters(1, 2, 3), 3600))
        assertNull(meter.sample(null, 4600))
    }
}
