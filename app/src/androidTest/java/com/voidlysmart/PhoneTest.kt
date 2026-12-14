package com.voidlysmart

import android.content.Intent
import android.net.VpnService
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Explicit opt-in only. Do not send profile contents, identifiers or addresses to adb. */
@RunWith(AndroidJUnit4::class)
class PhoneTest {
    @Test fun ordinaryProfileViaAwg() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("authorizedProfileTest") == "yes")
        val inst = InstrumentationRegistry.getInstrumentation()
        val app = inst.targetContext.applicationContext as SmartApp
        val old = app.settings.value
        val service = Intent(app, TunnelService::class.java)
        val activity = inst.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            runBlocking(Dispatchers.IO) {
                val rows = app.repository.dao.observe().first().filterNot { it.awg }
                val row = rows.firstOrNull { it.id == old.selected } ?: rows.firstOrNull()
                    ?: error("NoStandardProfile")
                val permission = VpnService.prepare(app)
                if (permission != null) {
                    inst.runOnMainSync { activity.startActivity(permission) }
                    check(withTimeoutOrNull(90000) {
                        while (VpnService.prepare(app) != null) delay(1000)
                        true
                    } == true) { "PermissionPending" }
                }
                check(!Session.current.value.busy)
                try {
                    app.change { old.copy(selected = row.id, engine = EngineMode.AmneziaWG, awg = true,
                        reconnect = false, failover = false, refresh = false) }
                    app.startForegroundService(service)
                    val result = withTimeout(55000) {
                        Session.current.first { it.phase == Phase.Failed || it.phase == Phase.Connected }
                    }
                    check(result.phase == Phase.Connected) { "SessionFailure ${result.problem}" }
                    check(Session.events.value.any { it.stage == Stage.AWG })
                    check(result.counters!!.handshake > 0)
                    inst.sendStatus(0, android.os.Bundle().apply { putString("stream", "VerifiedAwgHandshake") })
                } finally {
                    app.startService(Intent(service).setAction(TunnelService.STOP))
                    withTimeout(15000) { Session.current.first { !it.busy } }
                }
            }
        } finally {
            app.change { old }
            inst.runOnMainSync { activity.finish() }
        }
    }
}
