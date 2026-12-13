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
            response = profile(b) + "\n" + profile(a)
            assertTrue(repo.refresh(source))
            val updated = repo.dao.get(first.id)!!
            assertTrue(updated.favorite)
            assertTrue(repo.read(updated).identity == a)
            response = profile(b) + "\n[Interface]\ninvalid"
            assertFalse(repo.refresh(source))
            assertTrue(repo.dao.feed(source)!!.error)
            assertEquals(2, repo.dao.observe().first().size)
            repo.remove(updated)
            assertTrue(repo.dao.feeds().isEmpty())
            assertTrue(repo.dao.observe().first().isEmpty())
        } finally { db.close() }
    }
}
