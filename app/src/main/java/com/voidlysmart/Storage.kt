package com.voidlysmart

import android.app.Application
import android.content.Context
import androidx.room.*
import androidx.work.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.net.InetAddress
import java.net.URL
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

@Entity(tableName = "servers")
data class Server(
    @PrimaryKey val id: String,
    val label: String,
    val secret: ByteArray,
    val awg: Boolean,
    val source: String? = null,
    val favorite: Boolean = false,
    val latency: Long? = null,
    val failed: Boolean = false,
    val measured: Boolean = false
)

@Entity(tableName = "feeds")
data class Feed(@PrimaryKey val id: String, val url: ByteArray, val error: Boolean = false)

@Dao
interface ServerDao {
    @Query("SELECT * FROM servers ORDER BY failed, latency IS NULL, latency, label")
    fun observe(): Flow<List<Server>>
    @Query("SELECT * FROM servers WHERE id = :id") suspend fun get(id: String): Server?
    @Query("SELECT * FROM servers WHERE source = :source") suspend fun bySource(source: String): List<Server>
    @Query("SELECT * FROM feeds") suspend fun feeds(): List<Feed>
    @Query("SELECT * FROM feeds WHERE id = :id") suspend fun feed(id: String): Feed?
    @Query("SELECT id FROM feeds WHERE error = 1") fun stale(): Flow<List<String>>
    @Upsert suspend fun save(records: List<Server>)
    @Upsert suspend fun saveFeed(feed: Feed)
    @Query("DELETE FROM servers WHERE id = :id") suspend fun delete(id: String)
    @Query("DELETE FROM feeds WHERE id = :id") suspend fun deleteFeed(id: String)
    @Query("UPDATE servers SET favorite = NOT favorite WHERE id = :id") suspend fun star(id: String)
    @Query("UPDATE servers SET latency = :ms, measured = 1 WHERE id = :id AND secret = :secret")
    suspend fun latency(id: String, ms: Long?, secret: ByteArray)
    @Query("UPDATE servers SET failed = :failed WHERE id = :id AND secret = :secret")
    suspend fun health(id: String, failed: Boolean, secret: ByteArray)
}

@Database(entities = [Server::class, Feed::class], version = 1)
abstract class AppDb : RoomDatabase() { abstract fun dao(): ServerDao }

private fun uniqueId() = UUID.randomUUID().toString()

fun fetchHttps(url: String): String {
    val connection = URL(sourceUrl(url)).openConnection() as HttpsURLConnection
    return try {
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = 8_000
        connection.readTimeout = 12_000
        connection.setRequestProperty("Accept", "text/plain, application/json, application/octet-stream")
        require(connection.responseCode == 200 && connection.contentLengthLong <= MAX_BODY)
        connection.inputStream.bounded().decodeToString(throwOnInvalidSequence = true)
    } finally { connection.disconnect() }
}

data class Observation(val cities: List<String>, val expiresAt: Long)
fun availability(raw: String, now: Long): Observation {
    val obj = JSONObject(raw)
    require(obj.getString("schema") == "voidly-vpn-availability/v1" &&
        obj.getString("scope") == "node-control-health")
    val time = Instant.parse(obj.getString("observed_at")).toEpochMilli()
    val ttl = obj.getLong("fresh_for_seconds").also { require(it in 1..300) }
    val expires = time + ttl * 1000
    require(now in time - 2000 until expires)
    val rows = obj.getJSONArray("regions")
    return Observation((0 until rows.length()).map { rows.getJSONObject(it) }
        .filter { it.getString("status") == "available" }
        .map { it.getString("city").take(50) }, expires)
}

class Repository(
    private val db: AppDb,
    private val fetch: (String) -> String = ::fetchHttps,
    private val seal: (String, String) -> ByteArray = Vault::seal,
    private val open: (String, ByteArray) -> String = Vault::open
) {
    val dao = db.dao()
    private val lock = Mutex()
    fun read(row: Server): Profile = Profile.batch(open("profile/" + row.id, row.secret)).single()

    private fun record(p: Profile, label: String, source: String?, old: Server? = null): Server {
        val id = old?.id ?: uniqueId()
        val data = seal("profile/$id", p.render())
        return Server(id, old?.label ?: label, data, p.awg, source, old?.favorite ?: false)
    }

    suspend fun add(raw: String, name: String): List<Server> = lock.withLock {
        val label = name.filter { it.isLetterOrDigit() || it in " ._-" }.trim().take(35).ifEmpty { "VPN" }
        val profiles = Profile.batch(raw)
        val rows = profiles.mapIndexed { i, p ->
            record(p, label + if (profiles.size > 1) " · ${i+1}" else "", null)
        }
        dao.save(rows)
        rows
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
        val old = previous.associateBy { read(it).identity }
        val rows = batch.mapIndexed { index, p ->
            record(p, "VPN " + feed.id.take(4) + " · " + (index + 1), feed.id, old[p.identity])
        }
        db.withTransaction {
            previous.filter { row -> rows.none { it.id == row.id } }.forEach { dao.delete(it.id) }
            dao.saveFeed(feed.copy(error = false))
            dao.save(rows)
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

    suspend fun remove(row: Server) = lock.withLock {
        db.withTransaction {
            if (row.source != null) {
                dao.bySource(row.source).forEach { dao.delete(it.id) }
                dao.deleteFeed(row.source)
            } else dao.delete(row.id)
        }
    }

    suspend fun measure() = coroutineScope {
        dao.observe().first().chunked(4).forEach { group ->
            group.map { row ->
                async(Dispatchers.IO) {
                    val ms = try {
                        val address = InetAddress.getByName(read(row).host)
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

class SmartApp : Application() {
    val repository by lazy {
        Repository(Room.databaseBuilder(this, AppDb::class.java, "smart.db").build())
    }
    private val prefs by lazy { getSharedPreferences("routing", MODE_PRIVATE) }
    val settings by lazy {
        MutableStateFlow(Settings(
            mode = Split.entries.firstOrNull { it.name == prefs.getString("mode", "") } ?: Split.Disabled,
            apps = prefs.getStringSet("packages", emptySet()).orEmpty().toSet(),
            dns = prefs.getString("dns", "").orEmpty(),
            ipv6 = prefs.getBoolean("ipv6", true),
            awg = prefs.getBoolean("awg", false),
            reconnect = prefs.getBoolean("reconnect", true),
            failover = prefs.getBoolean("failover", false),
            refresh = prefs.getBoolean("refresh", false),
            theme = Theme.entries.firstOrNull { it.name == prefs.getString("theme", "") } ?: Theme.System,
            language = prefs.getString("language", "").orEmpty(),
            selected = prefs.getString("selected", "").orEmpty()
        ))
    }

    @Synchronized fun change(transform: (Settings) -> Settings) {
        val old = settings.value
        val s = transform(old)
        prefs.edit().putString("mode", s.mode.name).putStringSet("packages", s.apps)
            .putString("dns", s.dns).putBoolean("ipv6", s.ipv6).putBoolean("awg", s.awg)
            .putBoolean("reconnect", s.reconnect).putBoolean("failover", s.failover)
            .putBoolean("refresh", s.refresh).putString("theme", s.theme.name)
            .putString("language", s.language).putString("selected", s.selected).apply()
        settings.value = s
        if (old.refresh != s.refresh) schedule(s.refresh)
    }

    private fun schedule(enabled: Boolean) {
        val manager = WorkManager.getInstance(this)
        val name = "subscription-refresh"
        if (!enabled) { manager.cancelUniqueWork(name); return }
        val request = PeriodicWorkRequestBuilder<RefreshWorker>(6, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        manager.enqueueUniquePeriodicWork(name, ExistingPeriodicWorkPolicy.KEEP, request)
    }
}

class RefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork() = withContext(Dispatchers.IO) {
        val app = applicationContext as SmartApp
        if (!app.settings.value.refresh || Session.current.value.busy) return@withContext Result.success()
        if (app.repository.refreshAll()) Result.success() else Result.retry()
    }
}
