package com.voidlysmart

import androidx.room.*
import kotlinx.coroutines.flow.Flow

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
    val measured: Boolean = false,
    val voidlyRegion: String? = null,
    val expiresAt: Long? = null
)

@Entity(tableName = "feeds")
data class Feed(@PrimaryKey val id: String, val url: ByteArray, val error: Boolean = false)

@Dao
interface ServerDao {
    @Query("SELECT * FROM servers ORDER BY failed, latency IS NULL, latency, label")
    fun observe(): Flow<List<Server>>
    @Query("SELECT * FROM servers WHERE id = :id") suspend fun get(id: String): Server?
    @Query("SELECT * FROM servers WHERE source = :source") suspend fun bySource(source: String): List<Server>
    @Query("SELECT * FROM servers WHERE voidlyRegion = :region AND source IS NULL AND awg = 0 ORDER BY expiresAt DESC, id")
    suspend fun managed(region: String): List<Server>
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

// Version 1 saved only a UTC date in the generated label. Use its earliest
// possible expiry. Never infer ownership from a filename on new imports.
internal fun legacyExpiry(label: String): Pair<String, Long>? {
    val fields = label.split(' ')
    if (fields.size != 3 || fields[0] != "Voidly" || fields[1] !in places || fields[2].length != 10) return null
    val day = runCatching { java.time.LocalDate.parse(fields[2]) }.getOrNull() ?: return null
    return fields[1] to day.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
}

val MIGRATE_VOIDLY = object : androidx.room.migration.Migration(1, 2) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE servers ADD COLUMN voidlyRegion TEXT")
        db.execSQL("ALTER TABLE servers ADD COLUMN expiresAt INTEGER")
        db.query("SELECT id,label FROM servers WHERE source IS NULL AND awg=0 AND label LIKE 'Voidly %'").use { c ->
            while (c.moveToNext()) {
                val (region, expires) = legacyExpiry(c.getString(1)) ?: continue
                db.execSQL("UPDATE servers SET voidlyRegion=?, expiresAt=? WHERE id=?",
                    arrayOf(region, expires, c.getString(0)))
            }
        }
    }
}

@Database(entities = [Server::class, Feed::class], version = 2)
abstract class AppDb : RoomDatabase() { abstract fun dao(): ServerDao }
