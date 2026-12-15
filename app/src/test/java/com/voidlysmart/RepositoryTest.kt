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
