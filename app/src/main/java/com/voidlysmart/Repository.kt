package com.voidlysmart

import androidx.room.withTransaction
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.InetAddress
import java.util.UUID

private fun uniqueId() = UUID.randomUUID().toString()

class Repository(
    private val db: AppDb,
    private val fetch: (String) -> String = ::fetchHttps,
    private val seal: (String, String) -> ByteArray = Vault::seal,
    private val open: (String, ByteArray) -> String = Vault::open,
    private val selected: () -> String = { "" },
    private val generate: suspend (String) -> IssuedProfile = { VoidlyIssuer.generate(it) }
) {
    val dao = db.dao()
    private val lock = Mutex()
    fun read(row: Server): Profile = Profile.batch(open("profile/" + row.id, row.secret)).single()

    private fun record(p: Profile, label: String, source: String?, old: Server? = null): Server {
        val id = old?.id ?: uniqueId()
        val data = seal("profile/$id", p.render())
        return Server(id, p.providerName ?: old?.label ?: label, data, p.awg, source, old?.favorite ?: false)
    }

    suspend fun add(raw: String, name: String): List<Server> = lock.withLock {
        val label = Profile.safeName(name) ?: "VPN"
        val profiles = Profile.batch(raw)
        val rows = profiles.mapIndexed { i, p ->
            record(p, label + if (profiles.size > 1) " · ${i+1}" else "", null)
        }
        dao.save(rows)
        rows
    }

    private val issuance = Mutex()

    // Serialize the entire request, but hold the database transaction only for
    // the final compare-and-replace. A user deletion wins over an in-flight job.
    suspend fun issueVoidly(region: String, city: String? = null): Server =
        requireNotNull(replaceRegion(region, null, city))

    suspend fun renewVoidly(expected: Server): Server? =
        replaceRegion(requireNotNull(expected.voidlyRegion), expected)

    private suspend fun replaceRegion(region: String, expected: Server?, city: String? = null): Server? = issuance.withLock {
        val before = dao.managed(region)
        if (expected != null && before.none { it.id == expected.id && it.secret.contentEquals(expected.secret) })
            return@withLock null
        val issued = generate(region)
        currentCoroutineContext().ensureActive()
        require(!issued.profile.awg && issued.expiry > System.currentTimeMillis())
        if (before.isNotEmpty() || expected != null) require(issued.region == region)
        val actual = issued.region
        db.withTransaction {
            val existing = dao.managed(actual)
            if (actual == region && before.isNotEmpty() && existing.none { r ->
                    before.any { it.id == r.id && it.secret.contentEquals(r.secret) }
                }) return@withTransaction null
            if (expected != null && existing.none { it.id == expected.id && it.secret.contentEquals(expected.secret) })
                return@withTransaction null
            val old = existing.firstOrNull { it.id == selected() } ?: existing.firstOrNull()
            if (old != null) {
                require(issued.expiry > (existing.maxOfOrNull { it.expiresAt ?: 0L } ?: 0L))
                // A legacy collision with unrelated credentials must be reviewed manually.
                if (existing.size > 1) require(existing.map { read(it).identity }.distinct().size == 1)
            }
            val label = Profile.safeName(issued.name) ?: Profile.safeName(city?.takeIf { region == actual })
                ?: old?.label?.takeUnless { legacyExpiry(it) != null } ?: places[actual]?.second ?: actual
            val row = record(issued.profile, label, null, old).copy(label = label, voidlyRegion = actual,
                expiresAt = issued.expiry, favorite = existing.any { it.favorite })
            dao.save(listOf(row))
            existing.filter { it.id != row.id }.forEach { dao.delete(it.id) }
            row
        }
    }

    suspend fun subscribe(input: String): List<Server> = lock.withLock {
        val url = sourceUrl(input)
        val existing = dao.feeds().firstOrNull { open("feed/" + it.id, it.url) == url }
        val id = existing?.id ?: uniqueId()
        replace(existing ?: Feed(id, seal("feed/$id", url)), url)
    }

    // Validate the entire response before changing any rows. Preserve IDs and stars
    // by exit identity, even when a subscription changes order or rotates client keys.
    private suspend fun replace(feed: Feed, url: String): List<Server> {
        val batch = Profile.batch(fetch(url))
        require(batch.distinctBy { it.identity }.size == batch.size)
        val previous = dao.bySource(feed.id)
        val old = previous.map { it to read(it) }.associateBy { it.second.identity }
        val rows = batch.mapIndexed { index, p ->
            val prior = old[p.identity]
            // Do not turn a failed server into a healthy one by downloading identical data.
            if (prior != null && prior.second.render() == p.render()) {
                val name = p.providerName
                if (name != null && name != prior.first.label) prior.first.copy(label = name) else prior.first
            }
            else record(p, "VPN " + feed.id.take(4) + " · " + (index + 1), feed.id, prior?.first)
        }
        db.withTransaction {
            previous.filter { row -> rows.none { it.id == row.id } }.forEach { dao.delete(it.id) }
            dao.saveFeed(feed.copy(error = false))
            // Leave concurrent health, latency and favorite updates on unchanged records alone.
            val writes = rows.filter { row -> previous.none { it === row } }
            if (writes.isNotEmpty()) dao.save(writes.map { row ->
                val latest = dao.get(row.id)
                when {
                    latest == null -> row
                    latest.secret.contentEquals(row.secret) -> latest.copy(label = row.label)
                    else -> row.copy(favorite = latest.favorite)
                }
            })
        }
        return rows
    }

    suspend fun refresh(id: String): Boolean = lock.withLock {
        val feed = dao.feed(id) ?: return@withLock true
        try {
            replace(feed, open("feed/$id", feed.url))
            true
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { dao.saveFeed(feed.copy(error = true)); false }
    }

    suspend fun refreshAll(): Boolean = dao.feeds().map { refresh(it.id) }.all { it }

    suspend fun removeSelected(ids: Set<String>) = lock.withLock {
        db.withTransaction {
            val sources = ids.mapNotNull { dao.get(it)?.source }.toSet()
            ids.forEach { dao.delete(it) }
            sources.filter { dao.bySource(it).isEmpty() }.forEach { dao.deleteFeed(it) }
        }
    }

    suspend fun remove(row: Server) = lock.withLock {
        db.withTransaction {
            if (row.source != null) {
                dao.bySource(row.source).forEach { dao.delete(it.id) }
                dao.deleteFeed(row.source)
            } else dao.delete(row.id)
        }
    }

    suspend fun measure(onResolved: (Server, InetAddress) -> Unit = { _, _ -> }) = coroutineScope {
        dao.observe().first().chunked(4).forEach { group ->
            group.map { row ->
                async(Dispatchers.IO) {
                    val ms = try {
                        val address = InetAddress.getByName(read(row).host)
                        onResolved(row, address)
                        val start = System.nanoTime()
                        if (address.isReachable(1600)) ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1)
                        else null
                    } catch (_: Exception) { null }
                    // A host can drop ICMP while serving WireGuard. Only a tunnel
                    // attempt changes the unavailable flag.
                    dao.latency(row.id, ms, row.secret)
                }
            }.awaitAll()
        }
    }
}
