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

    private val downloading = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    suspend fun subscribe(input: String): List<Server> {
        val channel = TelegramFeed.url(input)
        if (channel != null) return channelUpdate(channel)
        val url = sourceUrl(input)
        require(java.net.URI(url).host.lowercase() !in setOf("t.me", "telegram.me"))
        return lock.withLock {
            val existing = dao.feeds().firstOrNull { open("feed/" + it.id, it.url) == url }
            val id = existing?.id ?: uniqueId()
            replace(existing ?: Feed(id, seal("feed/$id", url)), Profile.batch(fetch(url)))
        }
    }

    private suspend fun channelUpdate(url: String, expected: String? = null): List<Server> {
        check(downloading.add(url))
        try {
            // No repository lock during Telegram I/O. A concurrent delete wins over refresh.
            val batch = withContext(Dispatchers.IO) { TelegramFeed.parse(url, fetch(url)) }
            return lock.withLock {
                val existing = dao.feeds().firstOrNull { open("feed/" + it.id, it.url) == url }
                if (expected != null && existing?.id != expected) return@withLock emptyList()
                val id = existing?.id ?: "tg_" + uniqueId()
                replace(existing ?: Feed(id, seal("feed/$id", url)), batch, telegram = true)
            }
        } finally { downloading.remove(url) }
    }

    // Public channels can share a peer key across many different client credentials.
    private suspend fun replace(feed: Feed, batch: List<Profile>, telegram: Boolean = false): List<Server> {
        fun identity(p: Profile) = if (telegram) p.render() else p.identity
        require(batch.distinctBy(::identity).size == batch.size)
        val previous = dao.bySource(feed.id)
        val old = previous.map { it to read(it) }.associateBy { identity(it.second) }
        val updated = batch.mapIndexed { index, p ->
            val prior = old[identity(p)]
            // Do not turn a failed server into a healthy one by downloading identical data.
            if (prior != null && prior.second.render() == p.render()) {
                val name = p.providerName
                if (name != null && name != prior.first.label) prior.first.copy(label = name) else prior.first
            }
            else record(p, "VPN " + feed.id.take(4) + " · " + (index + 1), feed.id, prior?.first)
        }
        // Keep a selected or active profile usable during rolling refreshes.
        val rows = if (telegram) {
            val pinned = setOf(selected(), Session.current.value.id)
            val keep = previous.filter { row -> row.id in pinned && updated.none { it.id == row.id } }
            (updated + keep).sortedByDescending { it.id in pinned }.take(TelegramFeed.LIMIT)
        } else updated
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

    suspend fun refresh(id: String): Boolean {
        val feed = dao.feed(id) ?: return true
        return try {
            val url = open("feed/$id", feed.url)
            if (TelegramFeed.url(url) == url) channelUpdate(url, id)
            else lock.withLock {
                if (dao.feed(id) != null) replace(feed, Profile.batch(fetch(url)))
            }
            true
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            lock.withLock { dao.feed(id)?.let { dao.saveFeed(it.copy(error = true)) } }
            false
        }
    }

    suspend fun refreshAll(): Boolean = dao.feeds().map { refresh(it.id) }.all { it }

    suspend fun removeSelected(ids: Set<String>) = lock.withLock {
        db.withTransaction {
            // The active attempt can change while a confirmation or a database write is pending.
            check(ids.all(Session.current.value::canRemove))
            val sources = ids.mapNotNull { dao.get(it)?.source }.toSet()
            ids.forEach { dao.delete(it) }
            sources.filter { dao.bySource(it).isEmpty() }.forEach { dao.deleteFeed(it) }
            check(ids.all(Session.current.value::canRemove))
        }
    }

    // A row action must never expand to its entire subscription.
    suspend fun remove(row: Server) = removeSelected(setOf(row.id))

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
