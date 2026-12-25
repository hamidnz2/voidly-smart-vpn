package com.voidlysmart

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.work.*
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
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
            updateState.update { it.copy(asset = null, ready = false) }
            prefs.edit().remove("updateChecked").remove("updateAsset").apply()
        }
        if (old.refresh != s.refresh) schedule(s.refresh)
        if (old.renew != s.renew) scheduleRenewal(s.renew)
    }

    internal val updateState = MutableStateFlow(UpdateState())
    private val updateLock = kotlinx.coroutines.sync.Mutex()

    // Application-scoped: an update check/download keeps running when the
    // user leaves the Settings page or backgrounds the app (process alive),
    // instead of dying with the page's composition.
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    internal fun runUpdate(version: String, outside: Boolean) {
        if (updateState.value.busy) return
        val item = updateState.value.asset
        updateState.update { it.copy(direct = outside, retry = false, busy = true, message = 0) }
        appScope.launch {
            try {
                val network = if (outside) Updates.directNetwork(this@SmartApp) else null
                if (item == null) {
                    val found = withContext(Dispatchers.IO) { Updates.check(version, network) }
                    updateState.update {
                        it.copy(asset = found,
                            message = if (found == null) R.string.update_latest else 0)
                    }
                } else {
                    val file = withContext(Dispatchers.IO) {
                        Updates.download(this@SmartApp, item, network) { fraction ->
                            updateState.update { s ->
                                if ((fraction * 100).toInt() != (s.progress * 100).toInt() || fraction >= 1f)
                                    s.copy(progress = fraction) else s
                            }
                        }
                    }
                    updateState.update { it.copy(ready = true, progress = 1f) }
                    launchInstall(file)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val manager = getSystemService(ConnectivityManager::class.java)
                val canRetry = !outside && e is IOException &&
                    Session.current.value.phase == Phase.Connected &&
                    manager.getNetworkCapabilities(manager.activeNetwork)
                        ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
                updateState.update {
                    it.copy(retry = canRetry, message = R.string.update_error,
                        direct = false, asset = null, ready = false, progress = 0f)
                }
            } finally {
                updateState.update { it.copy(busy = false) }
            }
        }
    }

    private fun launchInstall(file: File) {
        try {
            if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
                updateState.update { it.copy(message = R.string.update_access) }
                startActivity(Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } else {
                val uri = FileProvider.getUriForFile(this, "$packageName.update", file)
                startActivity(Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        } catch (_: Exception) {
            // Background activity start may be blocked; the ready state and
            // banner remain, and tapping Install in Settings retries this.
            updateState.update { it.copy(message = R.string.update_ready_note) }
        }
    }

    internal suspend fun checkForUpdatesIfDue() {
        if (!settings.value.autoUpdate || !updateLock.tryLock()) return
        try {
            val now = System.currentTimeMillis()
            val version = packageManager.getPackageInfo(packageName, 0).versionName ?: return
            if (!updateDue(now, prefs.getLong("updateChecked", 0))) {
                val cached = prefs.getString("updateAsset", null)
                if (cached != null) updateState.update { it.copy(asset = Updates.select(cached, version, android.os.Build.SUPPORTED_ABIS.toList())) }
                return
            }
            val result = withContext(Dispatchers.IO) { Updates.check(version, null) }
            if (settings.value.autoUpdate) {
                updateState.update { it.copy(asset = result) }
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
