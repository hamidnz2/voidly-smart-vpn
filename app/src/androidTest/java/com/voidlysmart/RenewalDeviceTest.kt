package com.voidlysmart

import android.content.Intent
import android.net.VpnService
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Opt in on a device with a backed-up legacy duplicate. Never log identifiers or secrets. */
class RenewalDeviceTest {
    @Test fun renewOneLegacyRegion() {
        val mode = InstrumentationRegistry.getArguments().getString("authorizedRenewal")
        assumeTrue(mode == "one" || mode == "verify")
        val inst = InstrumentationRegistry.getInstrumentation()
        val app = inst.targetContext.applicationContext as SmartApp
        val activity = inst.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val repo = app.repository
        val prefs = app.settings.value
        fun report(value: String) {
            inst.sendStatus(0,android.os.Bundle().apply { putString("stream", "CHECK_$value\n") })
        }
        try {
            runBlocking(Dispatchers.IO) {
                val rows = repo.dao.observe().first()
                val managed = rows.filter { it.voidlyRegion != null }
                val groups = managed.groupBy { it.voidlyRegion }
                val now = System.currentTimeMillis()
                check(dueProfiles(rows,now).isEmpty())
                report("BEFORE_${rows.size}_MANAGED_${managed.size}")
                val wm = WorkManager.getInstance(app)
                check(wm.getWorkInfosForUniqueWork("voidly-auto-renew").get(15,TimeUnit.SECONDS).count { !it.state.isFinished } == 1)
                val request = OneTimeWorkRequestBuilder<RenewalWorker>().build()
                wm.enqueue(request).result.get(10,TimeUnit.SECONDS)
                withTimeout(45000) {
                    while (true) {
                        val state = wm.getWorkInfoById(request.id).get()!!.state
                        if (state.isFinished) { check(state == WorkInfo.State.SUCCEEDED); break }
                        delay(250)
                    }
                }
                check(repo.dao.observe().first().all { a -> rows.any { it.id==a.id && it.secret.contentEquals(a.secret) } })
                report("WORKER_NOT_DUE_UNCHANGED")
                val stored = if (mode == "verify") {
                    check(groups.values.all { it.size == 1 })
                    report("READBACK_NO_DUPLICATES")
                    managed.single { it.expiresAt!! % 86400000L != 0L }
                } else {
                    val group = groups.values.single { it.size == 2 }
                    check(group.map { repo.read(it).identity }.distinct().size == 1)
                    // Advance only the eligibility check for this one group, never the system clock.
                    val early = group.maxOf { it.expiresAt!! } - 86400000
                    val candidate = dueProfiles(group,early).single()
                    val renewed = requireNotNull(repo.renewVoidly(candidate))
                    val stored = repo.dao.managed(candidate.voidlyRegion!!).single()
                    check(renewed.id == stored.id && group.any { it.id == stored.id })
                    check(stored.expiresAt!! > candidate.expiresAt!!)
                    check(group.none { repo.read(it).render() == repo.read(stored).render() })
                    check(stored.favorite == group.any { it.favorite })
                    val after = repo.dao.observe().first()
                    check(after.size == rows.size - 1 && after.any { it.id == prefs.selected })
                    check(rows.filter { it.voidlyRegion != candidate.voidlyRegion }.all { old ->
                        after.any { it.id == old.id && it.secret.contentEquals(old.secret) }
                    })
                    check(dueProfiles(after,now).isEmpty())
                    check(repo.renewVoidly(candidate) == null)
                    check(prefs == app.settings.value)
                    report("REPLACED_${after.size}_MANAGED_${after.count { it.voidlyRegion != null }}_NO_DUPLICATE")
                    stored
                }
                check(VpnService.prepare(app) == null)
                val service = Intent(app,TunnelService::class.java)
                try {
                    app.change { prefs.copy(selected=stored.id,engine=EngineMode.AmneziaWG,awg=true,
                        failover=false,reconnect=false) }
                    androidx.core.content.ContextCompat.startForegroundService(app,service)
                    val status = withTimeout(50000) { Session.current.first { it.phase==Phase.Connected || it.phase==Phase.Failed } }
                    check(status.phase==Phase.Connected && status.id==stored.id && status.counters!!.handshake>0)
                    report("RENEWED_HANDSHAKE")
                    val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
                    val vpn = requireNotNull(cm.activeNetwork)
                    check(cm.getNetworkCapabilities(vpn)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)==true)
                    val probes = listOf("https://connectivitycheck.gstatic.com/generate_204",
                        "https://api.voidly.ai/v1/vpn/availability", "https://www.cloudflare.com/robots.txt",
                        "https://1.1.1.1/robots.txt")
                    delay(6000)
                    val outcomes = probes.mapIndexed { i, url ->
                        async(Dispatchers.IO) {
                            try {
                                val conn = vpn.openConnection(java.net.URL(url)) as javax.net.ssl.HttpsURLConnection
                                try {
                                    conn.connectTimeout=12000
                                    conn.readTimeout=12000
                                    conn.instanceFollowRedirects=false
                                    conn.useCaches=false
                                    val code = conn.responseCode
                                    report("PROBE_${i}_HTTPS_$code")
                                    code in 200..399
                                } finally { conn.disconnect() }
                            } catch (e: java.io.IOException) {
                                report("PROBE_${i}_${e.javaClass.simpleName}")
                                false
                            }
                        }
                    }.awaitAll()
                    check(outcomes.any { it })
                } finally {
                    if (Session.current.value.busy) app.startService(service.setAction(TunnelService.STOP))
                    withTimeoutOrNull(12000) { Session.current.first { !it.busy } }
                    app.change { prefs }
                }
            }
        } catch(e: Exception) {
            if(e is IssuanceError) report("HTTP_${e.status}")
            val line=e.stackTrace.firstOrNull { it.fileName=="RenewalDeviceTest.kt" }?.lineNumber
            error("CheckFailed_${e.javaClass.simpleName}_$line")
        } finally { inst.runOnMainSync { activity.finish() } }
    }
}
