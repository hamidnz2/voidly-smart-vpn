package com.voidlysmart

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.work.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class SmartApp : Application(), Configuration.Provider {
    override val workManagerConfiguration: Configuration by lazy { Configuration.Builder().build() }

    val repository by lazy {
        Repository(Room.databaseBuilder(this, AppDb::class.java, "smart.db")
            .addMigrations(MIGRATE_VOIDLY).build(), selected = { settings.value.selected })
    }
    private val prefs by lazy { getSharedPreferences("routing", MODE_PRIVATE) }
    private val preferences by lazy {
        MutableStateFlow(Settings(
            mode = Split.entries.firstOrNull { it.name == prefs.getString("mode", "") } ?: Split.Disabled,
            apps = prefs.getStringSet("packages", emptySet()).orEmpty().toSet(),
            dns = prefs.getString("dns", "").orEmpty(),
            ipv6 = prefs.getBoolean("ipv6", true),
            awg = prefs.getBoolean("awg", true),
            autoUpdate = prefs.getBoolean("autoUpdate", true),
            engine = EngineMode.entries.firstOrNull { it.name == prefs.getString("engine", "") }
                ?: when {
                    !prefs.contains("awg") -> EngineMode.AmneziaWG
                    prefs.getBoolean("awg", true) -> EngineMode.Auto
                    else -> EngineMode.WireGuard
                },
            reconnect = prefs.getBoolean("reconnect", true),
            failover = prefs.getBoolean("failover", false),
            refresh = prefs.getBoolean("refresh", false),
            renew = prefs.getBoolean("renew", true),
            showStatus = prefs.getBoolean("showStatus", true),
            theme = Theme.entries.firstOrNull { it.name == prefs.getString("theme", "") } ?: Theme.System,
            language = prefs.getString("language", "").orEmpty(),
            selected = prefs.getString("selected", "").orEmpty()
        ))
    }

    val settings by lazy { preferences.asStateFlow() }

    @Synchronized fun change(transform: (Settings) -> Settings) {
        val old = settings.value
        val s = transform(old)
        prefs.edit().putBoolean("autoUpdate", s.autoUpdate).putBoolean("showStatus", s.showStatus).putString("mode", s.mode.name).putStringSet("packages", s.apps)
            .putString("dns", s.dns).putBoolean("ipv6", s.ipv6).putBoolean("awg", s.awg).putString("engine", s.engine.name)
            .putBoolean("reconnect", s.reconnect).putBoolean("failover", s.failover)
            .putBoolean("refresh", s.refresh).putBoolean("renew", s.renew).putString("theme", s.theme.name)
            .putString("language", s.language).putString("selected", s.selected).apply()
        preferences.value = s
        if (old.autoUpdate != s.autoUpdate && !s.autoUpdate) {
            availableUpdate.value = null
            prefs.edit().remove("updateChecked").remove("updateAsset").apply()
        }
        if (old.refresh != s.refresh) schedule(s.refresh)
        if (old.renew != s.renew) scheduleRenewal(s.renew)
    }

    internal val availableUpdate = MutableStateFlow<ReleaseAsset?>(null)
    private val updateLock = kotlinx.coroutines.sync.Mutex()

    internal suspend fun checkForUpdatesIfDue() {
        if (!settings.value.autoUpdate || !updateLock.tryLock()) return
        try {
            val now = System.currentTimeMillis()
            val version = packageManager.getPackageInfo(packageName, 0).versionName ?: return
            if (!updateDue(now, prefs.getLong("updateChecked", 0))) {
                val cached = prefs.getString("updateAsset", null)
                if (cached != null) availableUpdate.value = Updates.select(cached, version, android.os.Build.SUPPORTED_ABIS.toList())
                return
            }
            val result = withContext(Dispatchers.IO) { Updates.check(version, null) }
            if (settings.value.autoUpdate) {
                availableUpdate.value = result
                prefs.edit().putLong("updateChecked", now)
                    .putString("updateAsset", result?.releaseJson()).apply()
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { /* Manual checks remain available when offline. */ }
        finally { updateLock.unlock() }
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
        // Keep failed feeds for the next scheduled cycle instead of endlessly retrying.
        if (app.repository.refreshAll() || runAttemptCount >= 1) Result.success() else Result.retry()
    }
}
