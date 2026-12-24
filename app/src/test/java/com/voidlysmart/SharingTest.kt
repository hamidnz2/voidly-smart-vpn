package com.voidlysmart

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SharingTest {
    @Test fun v2rayNgWireguardFields() {
        val key = java.util.Base64.getEncoder().encodeToString(ByteArray(32) { -5 })
        val config = profile(key, "MTU = 1320").replace(Regex("PrivateKey = .*"), "PrivateKey = " + key)
            .replace("[Peer]", "[Peer]\nPresharedKey = " + key).replace("server.example", "[2001:db8::1]")
        val uri = java.net.URI(Profile.batch(config).single().v2rayLink("DE 1"))
        val args = uri.rawQuery.split("&").associate {
            it.substringBefore("=") to java.net.URLDecoder.decode(it.substringAfter("="), "UTF-8")
        }
        check(uri.scheme == "wireguard" && uri.userInfo == key && uri.port == 51820)
        check(uri.host.contains("2001:db8::1") && uri.fragment == "DE 1")
        check(args["publickey"] == key && args["presharedkey"] == key)
        check(args["address"] == "10.1.1.3/32,fd00::3/128" && args["mtu"] == "1320")
        check(args["dns"] == "10.1.1.1,fd00::1")
        val awg = Profile.batch(profile(extra = "Jc = 2\nJmin = 48\nJmax = 64")).single()
        assertTrue(runCatching { awg.v2rayLink("test") }.isFailure)
    }

    @Test fun qrProfiles() {
        for (extra in listOf("", "Jc = 2\nJmin = 48\nJmax = 64")) {
            val raw = Profile.batch(profile(extra = extra)).single().render()
            check(Qr.decode(Qr.pixels(raw, 900), 900, 900) == raw)
        }
        check(runCatching { Qr.decode(Qr.pixels("https://example.test", 500), 500, 500) }.isFailure)
    }

    @Test fun generatedQrWithAmbiguousAlignmentStillImports() {
        // These deterministic fixtures reproduce ZXing 3.5.3 detector failures.
        for (seed in listOf(10L, 67L, 157L, 218L, 239L)) {
            val rng = java.util.Random(seed)
            fun sample() = java.util.Base64.getEncoder().encodeToString(ByteArray(32).also(rng::nextBytes))
            val first = sample()
            val config = profile(sample()).replace(Regex("PrivateKey = .*"), "PrivateKey = " + first)
            val raw = Profile.batch(config).single().render()
            check(Qr.decode(Qr.pixels(raw, 900), 900, 900) == raw)
        }
    }

    @Test fun qrAndLinksRetainTheProviderTitle() {
        val name = "🇩🇪 Frankfurt #۱"
        val raw = "# Title: $name\n" + profile()
        val link = ProfileLink.encode(raw)
        val qr = Qr.decode(Qr.pixels(link, 900), 900, 900)
        for (text in listOf(ProfileLink.decode(link), qr)) {
            val parsed = Profile.batch(text).single()
            assertEquals(name, parsed.providerName)
            assertFalse(parsed.render().contains(name))
        }
    }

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
        val groups = serverGroups(listOf(row, row.copy(label = "Voidly de", voidlyRegion = "de"), row.copy(source = "a"),
            row.copy(source = "b"), row.copy(source = "a")))
        assertEquals(listOf("voidly", "a", "b", "manual"), groups.keys.toList())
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
