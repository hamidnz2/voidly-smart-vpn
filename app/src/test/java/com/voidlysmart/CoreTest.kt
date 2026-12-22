package com.voidlysmart

import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import javax.crypto.KeyGenerator
import com.wireguard.config.Config
import org.amnezia.awg.config.Config as AwgConfig
import org.junit.Assert.*
import org.junit.Test

internal fun randomKey() = Base64.getEncoder().encodeToString(ByteArray(32).apply { SecureRandom().nextBytes(this) })
internal fun profile(publicKey: String = randomKey(), extra: String = "") = """
    [interface]
    PrivateKey = ${randomKey()}
    Address = 10.1.1.3/32, fd00::3/128
    DNS = 10.1.1.1, fd00::1
    $extra
    [Peer]
    PublicKey = $publicKey
    Endpoint = server.example:51820
    AllowedIPs = 0.0.0.0/0, ::/0
""".trimIndent()

class CoreTest {
    @Test fun providerLabelsAndTunnelAddressSurviveImport() {
        val raw = "# Name: 🇳🇱 Amsterdam | ۱\n" + profile() + "\n---\n" +
            profile(extra = "# Profile Name = فرانکفورت • DE-2")
        val encoded = Base64.getEncoder().encodeToString(raw.toByteArray())
        for (text in listOf(raw, encoded)) {
            val rows = Profile.batch(text)
            assertEquals(listOf("🇳🇱 Amsterdam | ۱", "فرانکفورت • DE-2"), rows.map { it.providerName })
            assertEquals("10.1.1.3", rows.first().tunnelIp)
            assertFalse(rows.first().render().contains("Amsterdam"))
        }
        assertNull(Profile.safeName("https://example.test/secret"))
        assertNull(Profile.safeName(randomKey()))
    }

    @Test fun androidSevenExportMatchesProvider() {
        val pass = "test-عبارت-123".toCharArray()
        val salt = ByteArray(16) { it.toByte() }
        val spec = javax.crypto.spec.PBEKeySpec(pass, salt, 600_000, 256)
        val expected = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        assertArrayEquals(expected, Vault.legacyKdf(pass, salt))
    }

    @Test fun diagnosticsIgnoreMessageArgumentsAndNestedCauses() {
        val secret = randomKey()
        val details = com.wireguard.android.backend.BackendException(
            com.wireguard.android.backend.BackendException.Reason.DNS_RESOLUTION_FAILURE, secret)
        details.initCause(IllegalArgumentException(secret))
        assertEquals(Problem.Network, Session.fault(details))
        assertFalse(Session.lastFault!!.contains(secret))
        assertEquals(Problem.Backend, Session.fault(IllegalStateException(secret)))
        assertFalse(Session.lastFault!!.contains(secret))
        Session.clearFault()
    }
    private fun rejects(block: () -> Unit) = assertThrows(Exception::class.java, block)

    @Test fun batchFilesAndEncodedSubscription() {
        val input = "\uFEFF# comment\n" + profile() + "\n---\n" + profile()
        assertEquals(2, Profile.batch(input).size)
        val encoded = Base64.getEncoder().encodeToString(profile().toByteArray())
        assertEquals(1, Profile.batch(encoded).size)
        rejects { Profile.batch("not a profile") }
        rejects { Profile.batch(List(65) { profile() }.joinToString("\n")) }
        rejects { ByteArray(9).inputStream().bounded(8) }
    }

    @Test fun disallowUnsafeOrAmbiguousProfiles() {
        listOf("PreUp = command", "PostDown = command", "PrivateKey = invalid", "Table = off",
            "[Proxy]", "MTU = 42", "DNS = my.domain").forEach { field ->
            rejects { Profile.batch(profile(extra = field)) }
        }
        rejects { Profile.batch(profile().replace("0.0.0.0/0", "10.0.0.0/8")) }
        rejects { Profile.batch(profile() + "\n[Peer]") }
        rejects { Profile.batch(profile().replace("51820", "0")) }
    }

    @Test fun routingOverridesAreExclusive() {
        val p = Profile.batch(profile(extra = "exCLudedApplications = com.foreign\nIncludedApplications = com.bad")).single()
        val pkgs = setOf("com.android.test", "com.other")
        assertEquals(3, Split.entries.size)
        Split.entries.forEach { mode ->
            val rendered = p.render(Settings(mode, pkgs))
            val iface = Config.parse(rendered.byteInputStream()).getInterface()
            assertEquals(if (mode == Split.Include) pkgs else emptySet<String>(), iface.includedApplications)
            assertEquals(if (mode == Split.Exclude) pkgs else emptySet<String>(), iface.excludedApplications)
        }
        rejects { p.render(Settings(Split.Include)) }
        rejects { p.render(Settings(Split.Include, setOf("com.good\nNewField"))) }
    }

    @Test fun ipv6AndDnsRespectPolicy() {
        val p = Profile.batch(profile()).single()
        val v4 = Config.parse(p.render(Settings(ipv6 = false, dns = "192.0.2.2, 2001:db8::1")).byteInputStream())
        assertEquals("192.0.2.2", v4.getInterface().dnsServers.single().hostAddress)
        assertEquals(1, v4.getInterface().addresses.size)
        assertEquals(1, v4.peers.single().allowedIps.size)
        assertEquals(2, Config.parse(p.render(Settings()).byteInputStream()).peers.single().allowedIps.size)
        rejects { p.render(Settings(ipv6 = false, dns = "2001:db8::1")) }
        rejects { dnsServers("not-an-address") }
        rejects { dnsServers("8.8.8.8\nAddress = 1.1.1.1") }
        rejects { Profile.batch(profile().lines().filterNot { "DNS" in it }.joinToString("\n")).single().render(Settings()) }
    }

    @Test fun awgUsesRealParserAndCannotDowngrade() {
        val p = Profile.batch(profile(extra = "Jc = 4\nJmin = 50\nJmax = 90\nS1 = 71\nS2 = 82")).single()
        assertTrue(p.awg)
        rejects { p.render(Settings()) }
        val text = p.render(Settings(mode = Split.Exclude, apps = setOf("com.app"), awg = true), "192.0.2.1")
        val parsed = AwgConfig.parse(text.byteInputStream())
        assertEquals(4, parsed.getInterface().junkPacketCount.get())
        assertEquals(setOf("com.app"), parsed.getInterface().excludedApplications)
        assertEquals("192.0.2.1", parsed.peers.single().endpoint.get().host)
    }

    @Test fun awgHeadersAreCompleteAndUnambiguousBeforeNativeStartup() {
        fun config(fields: String) = Profile.batch(profile(extra = fields)).single().render()
        val text = config("Jc = 2\nJmin = 48\nJmax = 64")
        val native = AwgConfig.parse(text.byteInputStream()).getInterface().toAwgQuickString(false)
        for (i in 1..4) assertTrue(native.lines().contains("H$i = $i"))
        assertFalse(config("").contains("H1 = "))
        val custom = "H1 = 10-20\nH2 = 21\nH3 = 30-45\nH4 = 4294967295"
        assertTrue(config(custom).contains("H1 = 10-20"))
        for (invalid in listOf("H1 = 1", "Jc = 5", custom.replace("21", "20"),
            custom.replace("10-20", "20-10"), custom.replace("4294967295", "4294967296"),
            custom.replace("21", "invalid"))) rejects { config(invalid) }
    }

    @Test fun engineSelectionAndReport() {
        // A valid Base64 key can contain "Jc" even for ordinary WireGuard.
        val ordinary = Profile.batch(profile(publicKey = "Jc" + randomKey().drop(2))).single()
        val native = Profile.batch(profile(extra = "Jc = 2\nJmin = 48\nJmax = 64")).single()
        val auto = Settings(awg = true)
        val forced = Settings(engine = EngineMode.AmneziaWG)
        assertFalse(auto.usesAwg(false))
        assertTrue(auto.usesAwg(true))
        assertTrue(forced.usesAwg(false))
        rejects { native.render(auto.copy(engine = EngineMode.WireGuard)) }
        val compatible = ordinary.render(forced)
        assertTrue(compatible.contains("H4 = 4"))
        assertEquals(2, AwgConfig.parse(compatible.byteInputStream()).getInterface().junkPacketCount.get())
        assertFalse(ordinary.render().lineSequence().any { it.startsWith("Jc = ") })
        assertEquals("1 Connecting WG", listOf(Event(1, Phase.Connecting, null, Stage.WG)).report())
    }

    @Test fun issuanceOnlyTransmitsPublicKeyAndRejectsInjectedSecrets() {
        val pub = randomKey()
        val key = randomKey()
        val request = org.json.JSONObject(VoidlyIssuer.request("eu-west-1", pub).decodeToString())
        assertEquals(4, request.length())
        assertTrue(request.getString("clientPubKey") == pub)
        assertFalse(request.has("privateKey"))
        val template = profile().replace("[interface]", "[Interface]").lines()
            .filterNot { it.contains("PrivateKey") }.joinToString("\n")
        assertTrue(VoidlyIssuer.assemble(template, key).render().contains(key))
        assertTrue(VoidlyIssuer.assemble("# PrivateKey is local\n" + template, key).render().contains(key))
        rejects { VoidlyIssuer.assemble(template + "\nPrivateKey = " + pub, key) }
        rejects { VoidlyIssuer.request("x?token=bad", pub) }
    }

    @Test fun safeUrls() {
        for (path in listOf("?%50rivateKey=x", "?pre_shared_key=x", "?x=%5BInterface%5D",
            "?x=%0Asecret", "?%2550rivateKey=x")) rejects { sourceUrl("https://example.test/$path") }
        assertEquals("https://raw.githubusercontent.com/u/r/main/f.conf", sourceUrl("https://github.com/u/r/blob/main/f.conf"))
        assertEquals("https://host.example/path?token=test", sourceUrl("https://host.example/path?token=test"))
        for (url in listOf("http://x", "file:///tmp", "https://u@x", "https://x#fragment",
            "https://x/?PrivateKey=yes", "https://github.com/no/path")) rejects { sourceUrl(url) }
    }

    @Test fun keyBindingAndTampering() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val secret = randomKey()
        val bytes = Vault.encrypt(key, "a", secret)
        assertFalse(bytes.decodeToString().contains(secret))
        assertTrue(Vault.decrypt(key, "a", bytes) == secret)
        rejects { Vault.decrypt(key, "b", bytes) }
        bytes[15] = bytes[15].inc()
        rejects { Vault.decrypt(key, "a", bytes) }
    }

    @Test fun rejectedBackupsErasePassphrases() {
        val short = "short".toCharArray()
        rejects { Vault.export("data", short) }
        assertTrue(short.all { it == ' ' })
        val password = randomKey().toCharArray()
        rejects { Vault.restore(byteArrayOf(), password) }
        assertTrue(password.all { it == ' ' })
    }

    @Test fun portableExport() {
        val text = profile()
        val pass = randomKey()
        val backup = Vault.export(text, pass.toCharArray())
        assertFalse(backup.decodeToString().contains("PrivateKey"))
        assertTrue(Vault.restore(backup, pass.toCharArray()) == text)
        rejects { Vault.restore(backup, randomKey().toCharArray()) }
        rejects { Vault.export(text, "short".toCharArray()) }
    }

    @Test fun onlyFreshPeerStatsConnect() {
        val start = 1_000_000L
        fun check(stamp: Long, elapsed: Long, wasUp: Boolean = false) =
            verify(Counters(stamp, 10, 20), start, elapsed, start + elapsed, wasUp)
        assertEquals(Check.Waiting, check(0, 1000))
        assertEquals(Check.TimedOut, check(0, 20_000))
        assertEquals(Check.Verified, check(start, 100))
        assertEquals(Check.Lost, check(start, 180_001, true))
        assertEquals(Check.Waiting, check(start - 2000, 100))
        assertEquals(Check.Waiting, check(start + 3000, 100))
        assertEquals(Check.Lost, verify(null, start, 100, start, true))
    }

    @Test fun failoverIsOptInAndRespectsEngineAndHealth() {
        fun row(id: String, ms: Long) = Server(id, id, byteArrayOf(), false, latency = ms)
        val rows = listOf(row("a", 9), row("b", 15), row("c", 2).copy(failed = true),
            row("d", 3).copy(awg = true), row("e", 95).copy(favorite = true))
        val s = Settings(selected = "b")
        assertEquals("a", fastest(rows, s)?.id)
        assertEquals("d", fastest(rows, s.copy(engine = EngineMode.Auto))?.id)
        assertNull(fastest(rows.filter { it.failed }, s))
        assertEquals(listOf("b"), order(rows, s).map { it.id })
        assertEquals(listOf("b", "e", "a", "c"), order(rows, s.copy(failover = true)).map { it.id })
        assertTrue(order(rows, Settings()).isEmpty())
    }

    @Test fun observationsExpire() {
        val raw = """{"schema":"voidly-vpn-availability/v1","scope":"node-control-health","fresh_for_seconds":15,
            "observed_at":"2026-01-01T00:00:00Z","regions":[{"city":"A","status":"available"},{"city":"B","status":"unavailable"}]}"""
        val time = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()
        assertEquals(listOf("A"), availability(raw, time).cities)
        rejects { availability(raw, time + 15000) }
        rejects { availability(raw.replace("node-control-health", "other"), time) }
    }
}
