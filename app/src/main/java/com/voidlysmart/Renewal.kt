package com.voidlysmart

import android.content.Context
import androidx.work.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.IOException
import java.util.concurrent.TimeUnit

private const val WORK = "voidly-auto-renew"
private const val WINDOW_MS = 24 * 60 * 60 * 1000L

fun SmartApp.scheduleRenewal(enabled: Boolean) {
    val manager = WorkManager.getInstance(this)
    if (!enabled) {
        manager.cancelUniqueWork(WORK)
        return
    }
    val request = PeriodicWorkRequestBuilder<RenewalWorker>(4, TimeUnit.HOURS)
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
        .build()
    manager.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
}

fun dueProfiles(rows: List<Server>, now: Long): List<Server> =
    rows.filter { it.source == null && !it.awg && it.voidlyRegion != null && it.expiresAt != null }
        .groupBy { it.voidlyRegion }
        .values.map { group -> group.maxBy { it.expiresAt!! } }
        .filter { it.expiresAt!! <= now + WINDOW_MS }
        .sortedBy { it.expiresAt }

suspend fun renewDue(repo: Repository, now: Long, enabled: () -> Boolean,
    pause: suspend () -> Unit = { delay(6000) }): Boolean {
    val due = dueProfiles(repo.dao.observe().first(), now)
    var retry = false
    for ((index, row) in due.withIndex()) {
        if (index > 0) pause()
        currentCoroutineContext().ensureActive()
        if (!enabled()) break
        try {
            repo.renewVoidly(row)
        } catch (e: CancellationException) { throw e }
        catch (e: IssuanceError) {
            when (e.status) {
                401, 403, 429 -> return false
                in 500..599 -> return true
            }
        } catch (_: IOException) { retry = true }
        catch (_: Exception) {
            // Invalid or rerouted responses leave credentials in place.
            // Other locations may still be renewable.
        }
    }
    return retry
}

class RenewalWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork() = withContext(Dispatchers.IO) {
        val app = applicationContext as SmartApp
        if (!app.settings.value.renew) return@withContext Result.success()
        val retry = renewDue(app.repository, System.currentTimeMillis(), { app.settings.value.renew })
        if (retry && runAttemptCount < 2) Result.retry() else Result.success()
    }
}
