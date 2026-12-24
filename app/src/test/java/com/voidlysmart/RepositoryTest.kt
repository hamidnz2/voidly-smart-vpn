package com.voidlysmart

import android.app.Application
import androidx.room.Room
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RepositoryTest {
    @Test fun deletingOtherProfilesKeepsLiveTunnelAndRejectsStaleSelections() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDb::class.java).build()
        try {
            val repo = Repository(db, fetch = { listOf(profile(), profile(), profile()).joinToString("\n") },
                seal = { _, value -> value.toByteArray() }, open = { _, bytes -> bytes.decodeToString() })
            val (active, second, third) = repo.subscribe("https://example.test/servers")
            val group = requireNotNull(active.source)
            for (phase in listOf(Phase.Connecting, Phase.Reconnecting, Phase.Connected)) {
                Session.publish(Status(phase, active.id))
                check(runCatching { repo.remove(active) }.isFailure)
                check(runCatching { repo.removeSelected(setOf(active.id, second.id)) }.isFailure)
                assertEquals(3, repo.dao.bySource(group).size)
            }
            repo.remove(second)
            repo.removeSelected(setOf(third.id))
            assertEquals(active.id, repo.dao.bySource(group).single().id)
            assertNotNull(repo.dao.feed(group))
            assertEquals(Phase.Connected, Session.current.value.phase)
        } finally {
            Session.publish(Status())
            db.close()
        }
    }

    @Test fun removingOneMemberLeavesOtherProfilesAndSubscriptionIntact() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDb::class.java).build()
        try {
            val config = profile() + "\n" + profile()
            val channel = channelPost(1, wgLink(randomKey())) + channelPost(2, wgLink(randomKey()))
            val repo = Repository(db, fetch = { if (it.contains("t.me/")) channel else config },
                seal = { _, value -> value.toByteArray() }, open = { _, bytes -> bytes.decodeToString() })
            for (url in listOf("https://example.test/servers", TelegramFeed.SAMPLE)) {
                val (first, other) = repo.subscribe(url)
                val group = requireNotNull(first.source)
                repo.dao.star(other.id)
                repo.remove(first)
                repo.remove(first)
                assertNull(repo.dao.get(first.id))
                assertNotNull(repo.dao.feed(group))
                val remaining = repo.dao.bySource(group).single()
                assertEquals(other.id, remaining.id)
                assertTrue(remaining.favorite)
                assertArrayEquals(other.secret, remaining.secret)
                repo.remove(other)
                assertNull(repo.dao.feed(group))
            }
        } finally { db.close() }
    }

    @Test fun channelRefreshIsOneRequestAndNeverAccumulatesDuplicates() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDb::class.java).build()
        try {
            val peer = randomKey()
            var page = (1..15).joinToString("") { channelPost(it, wgLink(peer)) }
            var calls = 0
            var selected = ""
            val repo = Repository(db, fetch = {
                check(it == "https://t.me/s/wirevpnguard")
                calls++
                page
            }, seal = { _, value -> value.toByteArray() }, open = { _, bytes -> bytes.decodeToString() },
                selected = { selected })
            val rows = repo.subscribe(TelegramFeed.SAMPLE)
            assertEquals(10, rows.size)
            val group = rows.first().source!!
            val again = repo.subscribe("@wirevpnguard")
            assertEquals(rows.map { it.id }, again.map { it.id })
            assertEquals(1, repo.dao.feeds().size)
            assertEquals(2, calls)
            selected = rows.first().id
            page = (20..40).joinToString("") { channelPost(it, wgLink(peer)) }
            assertTrue(repo.refresh(group))
            val current = repo.dao.bySource(group)
            assertEquals(10, current.size)
            assertTrue(current.any { it.id == selected })
            page = channelPost(50, TelegramFeed.SAMPLE)
            assertFalse(repo.refresh(group))
            assertEquals(current.map { it.id }.toSet(), repo.dao.bySource(group).map { it.id }.toSet())
            assertEquals(4, calls)
        } finally { db.close() }
    }

    @Test fun feedUpdateIsAtomicAndPreservesFavorite() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDb::class.java).build()
        try {
            val a = randomKey()
            val b = randomKey()
            var response = profile(a) + "\n" + profile(b)
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val repo = Repository(db, { response }, { id, raw -> Vault.encrypt(key, id, raw) },
                { id, bytes -> Vault.decrypt(key, id, bytes) })
            val records = repo.subscribe("https://example.test/secret")
            assertEquals(2, records.size)
            val first = records.first()
            val source = first.source!!
            assertFalse(repo.dao.feed(source)!!.url.decodeToString().contains("secret"))
            repo.dao.star(first.id)
            repo.dao.health(first.id, true, first.secret)
            repo.dao.latency(first.id, 72, first.secret)
            assertTrue(repo.refresh(source))
            val unchanged = repo.dao.get(first.id)!!
            assertTrue(unchanged.failed)
            assertTrue(unchanged.favorite)
            assertEquals(72L, unchanged.latency)
            assertArrayEquals(first.secret, unchanged.secret)
            response = profile(b) + "\n" + profile(a)
            assertTrue(repo.refresh(source))
            val updated = repo.dao.get(first.id)!!
            assertTrue(updated.favorite)
            assertFalse(updated.failed)
            assertNull(updated.latency)
            repo.dao.health(first.id, true, first.secret)
            assertFalse(repo.dao.get(first.id)!!.failed)
            assertTrue(repo.read(updated).identity == a)
            response = profile(b) + "\n[Interface]\ninvalid"
            assertFalse(repo.refresh(source))
            assertTrue(repo.dao.feed(source)!!.error)
            assertEquals(2, repo.dao.observe().first().size)
            val manual = repo.add(profile(), "Manual").single()
            repo.removeSelected(setOf(manual.id, updated.id))
            assertNull(repo.dao.get(manual.id))
            assertEquals(1, repo.dao.bySource(source).size)
            assertNotNull(repo.dao.feed(source))
            repo.removeSelected(setOf(repo.dao.bySource(source).single().id))
            assertTrue(repo.dao.feeds().isEmpty())
            assertTrue(repo.dao.observe().first().isEmpty())
        } finally { db.close() }
    }
}
