package com.voidlysmart

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as tr
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.time.Instant

data class BatchState(val done: Int, val total: Int, val added: Int, val skipped: Int,
                      val running: Boolean, val message: Int? = null)

internal fun currentRegions(rows: List<Server>, now: Instant): Set<String> =
    rows.filter { !it.failed && it.source == null && (it.expiresAt ?: 0L) > now.toEpochMilli() }
        .mapNotNull { it.voidlyRegion }.toSet()

internal suspend fun fetchBatch(ids: List<String>, existing: Set<String>,
    stop: () -> Boolean, emit: (BatchState) -> Unit, pause: suspend () -> Unit = { delay(6000) },
    issue: suspend (String) -> String?) {
    val items = ids.filter { it.isNotBlank() }.distinct()
    val seen = existing.toMutableSet()
    var done = 0
    var added = 0
    var skipped = 0
    var sent = false
    var error: Int? = null
    fun report(running: Boolean) = emit(BatchState(done, items.size, added, skipped, running, error))
    report(true)
    for (id in items) {
        if (stop()) break
        if (id in seen) skipped++ else {
            if (sent) pause()
            if (stop()) break
            sent = true
            try {
                issue(id)?.let { seen.add(it) }
                added++
            } catch (e: CancellationException) { throw e }
            catch (e: IssuanceError) {
                error = when (e.status) {
                    401, 403 -> R.string.issue_login
                    429 -> R.string.issue_limit
                    else -> R.string.issue_failed
                }
                if (e.status != 404 && e.status != 409) break
            } catch (_: Exception) { error = R.string.issue_failed; break }
        }
        done++
        report(true)
    }
    if (stop()) error = R.string.batch_stopped
    if (items.isEmpty()) error = R.string.none
    report(false)
}

internal fun Operations.downloadAll(
    app: SmartApp,
    connectOnFirst: Boolean = false,
    fetch: (String) -> String = ::fetchHttps,
    issue: suspend (String, String?) -> Server = app.repository::issueVoidly
) = run(R.string.issue_failed) {
    stopBatch = false
    batch.value = BatchState(0,0,0,0,true)
    try {
        val rows = app.repository.dao.observe().first()
        if (connectOnFirst && rows.isNotEmpty()) {
            val current = rows.firstOrNull { it.id == app.settings.value.selected }
                ?: return@run R.string.no_server
            connectRequests.trySend(current.id)
            return@run 0
        }
        val raw = fetch("https://api.voidly.ai/v1/vpn/availability")
        val available = availability(raw, System.currentTimeMillis())
        val ids = available.ids
        val known = currentRegions(rows, Instant.now())
        var choose = rows.none { it.id == app.settings.value.selected }
        fetchBatch(ids, known, { stopBatch }, { batch.value = it }) { id ->
            val row = issue(id, available.cityFor(id))
            if (choose) {
                app.change { it.copy(selected = row.id) }
                choose = false
                if (connectOnFirst && !stopBatch) connectRequests.trySend(row.id)
            }
            row.regionId()
        }
        if (connectOnFirst && choose && !stopBatch) batch.value?.message ?: R.string.issue_failed else 0
    } finally {
        if (batch.value?.running == true) batch.value = null
    }
}

@Composable
fun DownloadAll(activity: MainActivity, enabled: Boolean, inline: Boolean = false) {
    val ops = activity.ops
    val current by ops.batch.collectAsStateWithLifecycle()
    val active = current?.running == true
    if (!active && !inline) {
        Button({ ops.downloadAll(activity.app) }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
            Text(tr(R.string.batch_action))
        }
    }
    current?.takeIf { !inline || it.running }?.let { progress ->
        if (active && progress.total > 0) {
            LinearProgressIndicator(progress = { progress.done.toFloat() / progress.total }, modifier = Modifier.fillMaxWidth())
        }
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(if (inline) Modifier.weight(1f) else Modifier.weight(1f, fill = false)) {
                Hint(tr(R.string.batch_summary, progress.done, progress.total, progress.added, progress.skipped))
                progress.message?.let { Hint(tr(it)) }
            }
            TextButton(onClick = { if (active) ops.stopBatch = true else ops.batch.value = null }) {
                Text(tr(if (active) R.string.cancel else R.string.ok))
            }
        }
    }
}
