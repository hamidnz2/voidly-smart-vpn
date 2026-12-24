package com.voidlysmart

import android.app.*
import android.content.Intent
import android.net.VpnService
import android.net.NetworkCapabilities
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.net.InetAddress

class TunnelService : VpnService() {
    private val app get() = application as SmartApp
    private val repo get() = app.repository
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var lastLink: LinkKind? = null
    private fun recordLink() {
        val link = runCatching {
            val cm = getSystemService(android.net.ConnectivityManager::class.java)
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            when {
                caps == null -> LinkKind.Offline
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> LinkKind.WiFi
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> LinkKind.Cellular
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> LinkKind.Ethernet
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> return
                else -> LinkKind.Other
            }
        }.getOrNull() ?: return
        if (link != lastLink) Session.note(Stage.NetworkChanged, network=link, previous=lastLink)
        lastLink = link
    }
    private var switchTo: String? = null
    private var running: Job? = null
    private var restartPolicy = START_NOT_STICKY
    private var lastShow = true
    private var latestId = 0
    @Volatile private var stopping = false
    @Volatile private var tearingDown = false
    @Volatile private var stopFailed = false
    override fun onCreate() {
        super.onCreate()
        synchronized(traceLifecycleLock) { activeInstance = this }
    }

    internal fun isTraceServiceActive(): Boolean = synchronized(traceLifecycleLock) {
        TraceTunnelServicePolicy.canOperate(activeInstance === this, stopping, tearingDown, stopFailed)
    }

    internal fun protectTraceSocket(fd: Int, expectedEngine: TraceTunnelEngine): Boolean =
        synchronized(traceLifecycleLock) {
            val status = Session.current.value
            status.phase == Phase.Connected && status.tunnelEngine == expectedEngine &&
                TraceTunnelServicePolicy.protectIfOperational(
                    activeInstance === this, stopping, tearingDown, stopFailed
                ) { protect(fd) }
        }

    internal fun sendDirectTraceProbe(expectedEngine: TraceTunnelEngine, send: () -> Unit): Boolean =
        TraceTunnelServicePolicy.runIfOperational(traceLifecycleLock, {
            val status = Session.current.value
            status.phase == Phase.Connected && status.tunnelEngine == expectedEngine &&
                TraceTunnelServicePolicy.canOperate(
                    activeInstance === this, stopping, tearingDown, stopFailed
                )
        }, send)

    private fun markStopping() = synchronized(traceLifecycleLock) { stopping = true }
    private fun markTearingDown() = synchronized(traceLifecycleLock) { tearingDown = true }
    private fun markTunnelStarted() = synchronized(traceLifecycleLock) {
        if (activeInstance === this && !stopping && !stopFailed) tearingDown = false
    }
    private fun resetTraceLifecycle() = synchronized(traceLifecycleLock) {
        stopping = false
        tearingDown = false
        stopFailed = false
    }
    private fun markStopFailed() = synchronized(traceLifecycleLock) { stopFailed = true }

    override fun onRevoke() {
        switchTo = null
        markStopping()
        scope.launch {
            running?.cancel()
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestId = startId
        if (intent?.action == SWITCH) {
            val current = Session.current.value
            val target = intent.getStringExtra("target")
            if (!stopping && running?.isActive == true && current.canSwitch(
                    intent.getStringExtra("from"), target
                )) {
                switchTo = target
                markStopping()
                Session.publish(Status(Phase.Disconnecting, current.id))
                running?.cancel()
            } else if (running?.isCompleted != false) stopSelf(startId)
            return restartPolicy
        }
        if (intent?.action == STOP) {
            switchTo = null
            markStopping()
            if (running?.isActive == true) {
                Session.publish(Session.current.value.copy(phase = Phase.Disconnecting))
                running?.cancel()
            } else stopSelf(startId)
            return START_NOT_STICKY
        }
        if (running?.isCompleted == false) return if (stopping) START_NOT_STICKY else restartPolicy
        val saved = app.settings.value
        val systemStart = intent?.action == SERVICE_INTERFACE
        val settings = if (systemStart) saved.copy(reconnect = true) else saved
        return begin(settings, startId)
    }

    private fun begin(settings: Settings, startId: Int): Int {
        resetTraceLifecycle()
        Session.clearFault()
        try {
            startForeground(17, notification(Phase.Connecting))
        } catch (_: Exception) {
            Session.fail(Problem.Foreground)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        restartPolicy = if (settings.reconnect) START_STICKY else START_NOT_STICKY
        Session.publish(Status(Phase.Connecting, settings.selected))
        running = scope.launch {
            var failure: Problem? = null
            try {
                failure = withContext(Dispatchers.IO) { runSession(settings) }
            } catch (_: CancellationException) {
                // The attempt's finally block closes the native backend before IO returns.
            } catch (e: LinkageError) { failure = Session.fault(e) }
            catch (e: Exception) { failure = Session.fault(e) }
            finally {
                // Only start the confirmed target after the previous engine has fully closed.
                val next = switchTo
                switchTo = null
                if (next != null && !stopFailed && scope.isActive && activeInstance === this@TunnelService) {
                    begin(app.settings.value.copy(selected = next), latestId)
                } else {
                    finishSession(failure)
                }
            }
        }
        return restartPolicy
    }

    private fun finishSession(failure: Problem?) {
        stopForeground(STOP_FOREGROUND_REMOVE)
        when {
            stopFailed -> Session.fail(Problem.Stop)
            failure != null && !stopping -> Session.fail(failure)
            else -> Session.publish(Status())
        }
        stopSelf(latestId)
    }

    override fun onDestroy() {
        synchronized(traceLifecycleLock) {
            stopping = true
            tearingDown = true
            if (activeInstance === this) activeInstance = null
        }
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(phase: Phase, status: Status? = null): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel("tunnel", getString(R.string.app_name),
                NotificationManager.IMPORTANCE_LOW))
        }
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val launch = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(this, 2, Intent(this, TunnelService::class.java).setAction(STOP), flags)
        val resources = app.localized(app.settings.value.language)
        @Suppress("DEPRECATION")
        val builder = if (android.os.Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "tunnel")
            else Notification.Builder(this)
        val details = if (!app.settings.value.showStatus) resources.getString(R.string.service_active)
        else buildString {
            append(resources.getString(phase.title()))
            status?.probe?.let { probe ->
                probe.displayMs?.let { append(" · " + resources.getString(probe.label, it)) }
            }
            status?.speed?.let {
                fun rate(bytes: Long) = resources.getString(R.string.per_second,
                    android.text.format.Formatter.formatShortFileSize(resources, bytes))
                append("  ↓ " + rate(it.down) + "  ↑ " + rate(it.up))
            }
        }
        return builder
            .setSmallIcon(R.drawable.ic_vpn).setOngoing(true).setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(details)
            .setContentIntent(launch)
            .addAction(Notification.Action.Builder(null, resources.getString(R.string.disconnect), stop).build())
            .build()
    }

    private suspend fun publish(status: Status) = withContext(Dispatchers.Main.immediate) {
        if (!stopping) {
            val changed = Session.current.value.phase != status.phase
            Session.publish(status)
            val show = app.settings.value.showStatus
            if (changed || show != lastShow || (show && status.seconds % 5L == 0L)) {
                lastShow = show
                getSystemService(NotificationManager::class.java).notify(17, notification(status.phase, status))
            }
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
        val recovery = Recovery(settings)
        val first = repo.dao.get(settings.selected) ?: return Problem.NoServer
        if (first.awg && !settings.allowsAwg) return Problem.DisabledAwg
        // The foreground notification is already active. A disconnect cancels startup too.
        runCatching { TraceGeo.warmUp(applicationContext) }
        val connectivity = getSystemService(android.net.ConnectivityManager::class.java)
        var network: android.net.Network? = null
        var origin: OriginRecord? = null
        currentCoroutineContext().ensureActive()
        var last = Problem.Network
        var attempted = false
        var retries = 0
        var backoff = 0L
        while (true) {
            val rows = recovery.candidates(repo.dao.observe().first())
            if (rows.isEmpty()) return if (attempted) last else Problem.NoServer
            for (candidate in rows) {
                currentCoroutineContext().ensureActive()
                val row = repo.dao.get(candidate.id) ?: continue
                if (!permitted()) return Problem.Permission
                if (row.awg && !settings.allowsAwg) continue
                if (attempted) {
                    publish(Status(Phase.Reconnecting, row.id, last))
                    // A queued failover candidate may have been removed since the list was read.
                    if (repo.dao.get(row.id) == null) continue
                    Session.note(Stage.Retry, backoff + 1200, ++retries)
                    backoff = 0
                    delay(1200)
                }
                recordLink()
                attempted = true
                val profile = try { repo.read(row) } catch (_: Exception) { return Problem.Profile }
                var connectedAt: Long? = null
                // Android may still report the previous VPN during teardown.
                var active = connectivity.directNetwork()
                for (wait in 1..10) {
                    if (active != null || connectivity.activeNetwork == null) break
                    delay(150)
                    active = connectivity.directNetwork()
                }
                if (active != network || origin == null) {
                    network = active
                    // The origin can only be captured before the tunnel
                    // starts; a single failed probe must not leave the
                    // whole connection without an origin marker.
                    origin = null
                    if (active != null && !stopping) {
                        for (probe in 1..3) {
                            origin = TraceOrigin.capture(applicationContext, active)
                            if (origin != null || stopping) break
                            delay(400)
                        }
                    }
                    origin = retainOrigin(TraceOrigin.stored(applicationContext), origin)
                    currentCoroutineContext().ensureActive()
                }
                last = attempt(row, profile, settings, origin, network) { connectedAt = SystemClock.elapsedRealtime() }
                currentCoroutineContext().ensureActive()
                if (!permitted()) return Problem.Permission
                val duration = connectedAt?.let { SystemClock.elapsedRealtime() - it } ?: 0L
                if (connectedAt != null) origin = null
                val recoverable = recovery.onFailure(row.id, last, duration)
                if (!recoverable && last != Problem.Lost) return last
                if (recoverable) publish(Status(Phase.Reconnecting, row.id, last))
                repo.dao.health(row.id, true, row.secret)
                if (!recoverable) return last
                if (row.source != null && recovery.shouldRefresh(row.source)) {
                    repo.refresh(row.source)
                }
            }
            backoff = recovery.nextDelayMs() ?: return last
            delay(backoff)
        }
    }

    private suspend fun attempt(row: Server, profile: Profile, settings: Settings, origin: OriginRecord?, network: android.net.Network?, onVerified: () -> Unit): Problem {
        val useAwg = settings.usesAwg(profile.awg)
        Session.note(if (useAwg) Stage.AWG else Stage.WG)
        Session.note(Stage.ResolveEndpoint)
        val address = try { InetAddress.getByName(profile.host).hostAddress!! }
        catch (_: Exception) { return Problem.Network }
        val text = try { profile.render(settings, address) }
        catch (_: Exception) { return Problem.Dns }
        currentCoroutineContext().ensureActive()
        if (!permitted()) return Problem.Permission
        Session.note(Stage.DnsConfigured, count = text.lineSequence().firstOrNull { it.startsWith("DNS = ") }?.split(",")?.size)
        val engine: TunnelEngine = try {
            if (useAwg) RemoteAwg.bind(applicationContext) else WireGuardEngine(applicationContext)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { return Session.fault(e) }
        val underlay = getSystemService(android.net.ConnectivityManager::class.java).directNetwork()
        val route = ConnectionRoute(origin.takeIf { network == underlay }, address, underlay)
        var routeJob: Job? = null
        var exitCheck: Deferred<String?>? = null
        var exitIp: String? = null
        var nextExitCheck = 0L
        var pending: Deferred<Long?>? = null
        var probe: TunnelProbe? = null
        var nextProbe = 0L
        try {
            if (!useAwg) applicationContext.prepareEngineService(false)
            currentCoroutineContext().ensureActive()
            if (!permitted()) return Problem.Permission
            val startWall = System.currentTimeMillis()
            engine.start(text)
            markTunnelStarted()
            Session.note(Stage.WaitHandshake)
            val start = SystemClock.elapsedRealtime()
            val meter = SpeedMeter()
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
                            onVerified()
                            Session.note(Stage.HandshakeVerified, elapsed)
                            repo.dao.health(row.id, false, row.secret)
                            app.change { it.copy(selected = row.id) }
                            verified = true
                        }
                        if (exitCheck?.isCompleted == true) {
                            exitIp = exitCheck.await()
                            nextExitCheck = elapsed + if (exitIp == null) 30_000 else 300_000
                            exitCheck = null
                        }
                        if (exitCheck == null && elapsed >= nextExitCheck) {
                            exitCheck = CoroutineScope(currentCoroutineContext()).async {
                                getSystemService(android.net.ConnectivityManager::class.java).vpnExitIp()
                            }
                        }
                        if (pending?.isCompleted == true) {
                            probe = probe.recordProbe(pending.await())
                            pending = null
                            nextProbe = elapsed + probe.retryAfterMs
                        }
                        if (pending == null && elapsed >= nextProbe) {
                            pending = CoroutineScope(currentCoroutineContext()).async {
                                getSystemService(android.net.ConnectivityManager::class.java).probeTunnel()
                            }
                        }
                        if (elapsed / 1000 % 5 == 0L) recordLink()
                        publish(Status(Phase.Connected, row.id, counters = stats, seconds = elapsed / 1000,
                            speed = meter.sample(stats, elapsed), probe = probe,
                            tunnelIp = profile.tunnelIp, exitIp = exitIp, route = route,
                            tunnelEngine = if (useAwg) TraceTunnelEngine.AMNEZIAWG else TraceTunnelEngine.WIREGUARD))
                        if (routeJob == null) {
                            routeJob = CoroutineScope(currentCoroutineContext()).launch {
                                // Let Android publish the new VPN network before selecting its underlay.
                                delay(750)
                                if (Session.current.value.route === route && isTraceServiceActive()) {
                                    route.run(applicationContext)
                                    val result = route.measurement.value
                                    Session.note(Stage.Route, count=result.hops.count { it.address != null }, trace=result.status)
                                }
                            }
                        }
                        delay(1000)
                    }
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { return Session.fault(e) }
        finally {
            routeJob?.cancel()
            exitCheck?.cancel()
            pending?.cancel()
            markTearingDown()
            try { engine.close() } catch (_: Exception) { markStopFailed(); return Problem.Stop }
        }
    }

    companion object {
        const val SWITCH = "com.voidlysmart.SWITCH"
        const val STOP = "com.voidlysmart.STOP"
        private val traceLifecycleLock = Any()
        @Volatile internal var activeInstance: TunnelService? = null
    }
}
