package com.voidlysmart

import android.app.Application
import androidx.room.Room
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RenewalTest {
    private val now = System.currentTimeMillis()
    private val region = "eu-west-1"
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private var calls = 0
    private var selected = ""
    private var generator: suspend (String) -> IssuedProfile = {
        IssuedProfile(it, Profile.batch(profile()).single(), now + 604800000)
    }
    private fun test(block: suspend Repository.() -> Unit) = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDb::class.java).build()
        try {
            Repository(db, seal = { id, raw -> Vault.encrypt(key,id,raw) },
                open = { id, bytes -> Vault.decrypt(key,id,bytes) }, selected = { selected },
                generate = { calls++; generator(it) }).block()
        } finally { db.close() }
    }

    @Test fun exactWindowAndLegacyDate() {
        val date = "Voidly eu-west-1 2026-12-22"
        assertEquals(region to Instant.parse("2026-12-22T00:00:00Z").toEpochMilli(),legacyExpiry(date))
        assertNull(legacyExpiry("Voidly eu-west-1 2026-02-31"))
        assertNull(legacyExpiry("Voidly eu-west-1"))
        val row = Server("id",date,byteArrayOf(),false,voidlyRegion = region,expiresAt = now + 86400000)
        assertTrue(dueProfiles(listOf(row),now - 1).isEmpty())
        assertEquals(listOf(row),dueProfiles(listOf(row,row.copy(source = "feed"),row.copy(awg = true),
            row.copy(voidlyRegion = null),row.copy(expiresAt = null)),now))
    }

    @Test fun replacePreservesSelectionAndFavoriteWithoutDuplicates() = test {
        val raw = profile()
        val manual = add(raw,"Voidly eu-west-1 2026-12-22").single()
        val a = add(raw,"older").single().copy(voidlyRegion=region,expiresAt=now-1,favorite=true)
        val b = add(raw,"selected").single().copy(voidlyRegion=region,expiresAt=now+1000,failed=true)
        selected = b.id
        dao.save(listOf(a,b))
        renewDue(this,now,{ true })
        renewDue(this,now,{ true })
        val new = dao.managed(region).single()
        assertTrue(new.favorite && !new.failed)
        assertEquals(b.id,new.id)
        assertNotEquals(read(b).render(),read(new).render())
        assertEquals(now+604800000,new.expiresAt)
        assertEquals(2,dao.observe().first().size)
        assertArrayEquals(manual.secret,dao.get(manual.id)!!.secret)
        assertNull(renewVoidly(b))
        assertEquals(1,calls)
    }

    @Test fun rejectedOrUnavailableKeepsOriginal() = test {
        val row = add(profile(),"x").single().copy(voidlyRegion=region,expiresAt=now+20000)
        dao.save(listOf(row))
        renewDue(this,now,{ false })
        assertEquals(0,calls)
        generator = { throw IssuanceError(429) }
        assertFalse(renewDue(this,now,{true}))
        generator = { throw java.io.IOException() }
        assertTrue(renewDue(this,now,{true}))
        generator = { IssuedProfile("wrong",read(row),now+86400000) }
        renewDue(this,now,{true})
        generator = { IssuedProfile(it,read(row),now+1000) }
        renewDue(this,now,{true})
        assertArrayEquals(row.secret,dao.get(row.id)!!.secret)
        assertEquals(1,dao.observe().first().size)
    }

    @Test fun removalDuringIssuanceWins() = test {
        val row = add(profile(),"x").single().copy(voidlyRegion=region,expiresAt=now)
        dao.save(listOf(row))
        generator = {
            remove(row)
            IssuedProfile(it,read(row),now+604800000)
        }
        assertNull(renewVoidly(row))
        assertTrue(dao.observe().first().isEmpty())
    }

    @Test fun providerNameWinsAndSurvivesRenewal() = test {
        val original = "🇩🇪 Frankfurt | 1"
        generator = { IssuedProfile(it, Profile.batch(profile()).single(), now + 60_000, original) }
        val row = issueVoidly(region, "Frankfurt")
        assertEquals(original, row.label)
        generator = { IssuedProfile(it, Profile.batch(profile()).single(), now + 604_800_000) }
        assertEquals(original, renewVoidly(row)?.label)
    }

    @Test fun manualReissueAlsoReplaces() = test {
        val old = issueVoidly(region)
        generator = { IssuedProfile(it,Profile.batch(profile()).single(),now+604801000) }
        assertEquals(old.id,issueVoidly(region).id)
        assertEquals(1,dao.observe().first().size)
    }
}
