package com.voidlysmart

import android.app.*
import android.content.Intent
import android.net.VpnService
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.net.InetAddress

class TunnelService : Service() {
    private val app get() = application as SmartApp
    private val repo get() = app.repository
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var running: Job? = null
    private var latestId = 0
    @Volatile private var stopping = false
    @Volatile private var stopFailed = false
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestId = startId
        if (intent?.action == STOP) {
            stopping = true
            if (running?.isActive == true) {
                Session.publish(Session.current.value.copy(phase = Phase.Disconnecting))
                running?.cancel()
            } else stopSelf(startId)
            return START_NOT_STICKY
        }
        if (running?.isCompleted == false) return START_NOT_STICKY
        stopping = false
        stopFailed = false
        val settings = app.settings.value
        try {
            startForeground(17, notification(Phase.Connecting))
        } catch (_: Exception) {
            Session.fail(Problem.Foreground)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        Session.publish(Status(Phase.Connecting, settings.selected))
        running = scope.launch {
            var failure: Problem? = null
            try {
                failure = withContext(Dispatchers.IO) { runSession(settings) }
            } catch (_: CancellationException) {
                // The attempt's finally block closes the native backend before IO returns.
            } catch (_: LinkageError) { failure = Problem.Backend }
            catch (_: Exception) { failure = Problem.Backend }
            finally {
                stopForeground(STOP_FOREGROUND_REMOVE)
                when {
                    stopFailed -> Session.fail(Problem.Stop)
                    failure != null && !stopping -> Session.fail(failure)
                    else -> Session.publish(Status())
                }
                stopSelf(latestId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopping = true
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(phase: Phase): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("tunnel", getString(R.string.app_name),
            NotificationManager.IMPORTANCE_LOW))
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val launch = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(this, 2, Intent(this, TunnelService::class.java).setAction(STOP), flags)
        val resources = app.localized(app.settings.value.language)
        return Notification.Builder(this, "tunnel")
            .setSmallIcon(R.drawable.ic_vpn).setOngoing(true).setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(resources.getString(phase.title()))
            .setContentIntent(launch)
            .addAction(Notification.Action.Builder(null, resources.getString(R.string.disconnect), stop).build())
            .build()
    }

    private suspend fun publish(status: Status) = withContext(Dispatchers.Main.immediate) {
        if (!stopping) {
            val changed = Session.current.value.phase != status.phase
            Session.publish(status)
            if (changed) startForeground(17, notification(status.phase))
        }
    }

    private fun permitted() = VpnService.prepare(this) == null

    private suspend fun runSession(settings: Settings): Problem {
        if (!permitted()) return Problem.Permission
        if (settings.mode != Split.Disabled) {
            if (settings.mode == Split.Include && settings.apps.isEmpty()) return Problem.MissingApps
            val installed = launcherApps(this).map { it.pkg }.toSet()
            if (!installed.containsAll(settings.apps)) return Problem.MissingApps
        }
        val candidates = order(repo.dao.observe().first(), settings)
        val first = candidates.firstOrNull() ?: return Problem.NoServer
        if (first.awg && !settings.awg) return Problem.DisabledAwg
        var last = Problem.Network
        var attempted = false
        val refreshed = mutableSetOf<String>()
        var round = 0
        while (true) {
            val rows = if (round == 0) candidates else {
                val current = repo.dao.observe().first()
                val choice = current.firstOrNull { it.id == settings.selected }
                    ?: current.firstOrNull { it.source != null && it.source == first.source && (!it.awg || settings.awg) }
                    ?: return last
                order(current, settings.copy(selected = choice.id))
            }
            for (candidate in rows) {
                currentCoroutineContext().ensureActive()
                val row = repo.dao.get(candidate.id) ?: continue
                if (!permitted()) return Problem.Permission
                if (row.awg && !settings.awg) continue
                if (attempted) {
                    publish(Status(Phase.Reconnecting, row.id, last))
                    delay(1200)
                }
                attempted = true
                val profile = try { repo.read(row) } catch (_: Exception) { return Problem.Profile }
                last = attempt(row, profile, settings)
                currentCoroutineContext().ensureActive()
                if (!permitted()) return Problem.Permission
                if (last == Problem.Stop || last == Problem.Dns || last == Problem.Permission) return last
                repo.dao.health(row.id, true, row.secret)
                if (row.source != null && settings.refresh && refreshed.add(row.source)) {
                    publish(Status(Phase.Reconnecting, row.id, last))
                    repo.refresh(row.source)
                }
                if (last == Problem.Lost) {
                    if (!settings.reconnect) return last
                    round = 0
                    refreshed.clear()
                }
            }
            if (!settings.reconnect || ++round >= 3) return last
            publish(Status(Phase.Reconnecting, first.id, last))
            delay(2500L * round)
        }
    }

    private suspend fun attempt(row: Server, profile: Profile, settings: Settings): Problem {
        val address = try { InetAddress.getByName(profile.host).hostAddress!! }
        catch (_: Exception) { return Problem.Network }
        val text = try { profile.render(settings, address) }
        catch (_: Exception) { return Problem.Dns }
        currentCoroutineContext().ensureActive()
        if (!permitted()) return Problem.Permission
        val engine: TunnelEngine = if (profile.awg) AwgEngine(applicationContext) else WireGuardEngine(applicationContext)
        try {
            val startWall = System.currentTimeMillis()
            engine.start(text)
            val start = SystemClock.elapsedRealtime()
            var verified = false
            while (true) {
                currentCoroutineContext().ensureActive()
                if (!permitted()) return Problem.Permission
                val stats = engine.counters()
                val elapsed = SystemClock.elapsedRealtime() - start
                when (verify(stats, startWall, elapsed, System.currentTimeMillis(), verified)) {
                    Check.Lost -> return if (verified) Problem.Lost else Problem.Backend
                    Check.TimedOut -> return Problem.Timeout
                    Check.Waiting -> delay(400)
                    Check.Verified -> {
                        if (!verified) {
                            repo.dao.health(row.id, false, row.secret)
                            app.change { it.copy(selected = row.id) }
                            verified = true
                        }
                        publish(Status(Phase.Connected, row.id, counters = stats, seconds = elapsed / 1000))
                        delay(1500)
                    }
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { return Problem.Backend }
        finally {
            try { engine.close() } catch (_: Exception) { stopFailed = true; return Problem.Stop }
        }
    }

    companion object { const val STOP = "com.voidlysmart.STOP" }
}
