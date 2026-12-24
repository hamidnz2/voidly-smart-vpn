package com.voidlysmart

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class ScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun waitForLookup(ops: Operations) {
        ui.waitUntil(5000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            !ops.working.value
        }
    }

    private fun availableRegion(city: String) = """
        {"schema":"voidly-vpn-availability/v1","scope":"node-control-health",
         "observed_at":"${java.time.Instant.now()}","fresh_for_seconds":15,
         "regions":[{"id":"test","city":"$city","status":"available"}]}
    """.trimIndent()

    @Test fun firstConnectionSelectsTheIssuedProfileAndRequestsVpnOnce() {
        val app = ui.activity.app
        val ops = Operations()
        val original = app.settings.value.selected
        val row = Server("first", "Provider title", byteArrayOf(), false, voidlyRegion = "test")
        try {
            ui.runOnIdle {
                ops.downloadAll(app, connectOnFirst = true, fetch = { availableRegion("Berlin") }) { id, city ->
                    check(id == row.voidlyRegion && city == "Berlin")
                    app.repository.dao.save(listOf(row))
                    row
                }
            }
            waitForLookup(ops)
            check(ops.batch.value?.added == 1)
            check(app.settings.value.selected == row.id)
            check(ops.connectRequests.tryReceive().getOrNull() == row.id)
            check(ops.connectRequests.tryReceive().isFailure)
        } finally {
            app.change { it.copy(selected = original) }
            kotlinx.coroutines.runBlocking { app.repository.dao.delete(row.id) }
        }
    }

    @Test fun regionLookupCanRetryAfterFailure() {
        val ops = ui.activity.ops
        ui.runOnIdle { ops.regions { throw java.io.IOException() } }
        waitForLookup(ops)
        ui.runOnIdle { ops.regions { availableRegion("Retry") } }
        waitForLookup(ops)
        check(ops.regions.value?.cities == listOf("Retry"))
    }

    @Test fun regionLookupCanRefreshAsSoonAsResultsExpire() {
        val ops = ui.activity.ops
        ui.runOnIdle { ops.regions { availableRegion("First") } }
        waitForLookup(ops)
        check(ops.regions.value?.cities == listOf("First"))
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(16, java.util.concurrent.TimeUnit.SECONDS)
        check(ops.regions.value == null)
        ui.runOnIdle { ops.regions { availableRegion("Second") } }
        waitForLookup(ops)
        check(ops.regions.value?.cities == listOf("Second"))
    }

    private fun checkFit() {
        ui.onAllNodes(hasScrollAction()).assertCountEquals(0)
        val frame = ui.onNodeWithTag("homeBody").fetchSemanticsNode().boundsInRoot
        for (text in listOf("Disconnected", "Add servers", "↓ Download", "↑ Upload", "00:00:00")) {
            val node = ui.onNodeWithText(text).assertIsDisplayed().fetchSemanticsNode()
            val rect = node.boundsInRoot
            check(rect.top >= frame.top - 1 && rect.bottom <= frame.bottom + 1)
        }
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h568dp-port")
    fun smallPortrait() {
        checkFit()
        ui.runOnIdle { ui.activity.ops.batch.value = BatchState(4, 15, 2, 2, false, R.string.issue_login) }
        checkFit()
        ui.onNodeWithText("Get all Voidly profiles").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "en-rUS-w740dp-h360dp-land")
    fun shortLandscape() = checkFit()

    @Test @Config(qualifiers = "en-rUS-w360dp-h780dp-port")
    fun a55Persian() {
        checkFit()
        ui.runOnIdle {
            ui.activity.app.change { it.copy(language = "fa") }
            ui.activity.ops.batch.value = BatchState(3, 15, 2, 1, true)
        }
        ui.onAllNodes(hasScrollAction()).assertCountEquals(0)
        val context = ui.activity.localized("fa")
        listOf(R.string.disconnected, R.string.add, R.string.download_speed, R.string.upload_speed, R.string.cancel)
            .forEach { ui.onNodeWithText(context.getString(it)).assertIsDisplayed() }
    }

    @Test fun directDownloadAboutAndOfflineLookup() {
        ui.onNodeWithText("Get all Voidly profiles").assertDoesNotExist()
        ui.onNodeWithText("Settings").performClick()
        ui.onNodeWithText("About").performScrollTo().assertIsDisplayed()
        val context = ui.activity
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        ui.onNodeWithText("Version $version").performScrollTo().assertIsDisplayed()
        check(Countries.lookup(context, "1.0.0.1", "VPN") == "AU")
        check(Countries.lookup(context, "2001:200::1", "VPN") == "JP")
        check(Countries.lookup(context, "192.168.1.1", "VPN") == null)
        check(Countries.lookup(context, "node.example.de", "VPN") == "DE")
    }

    @Test fun telegramImportOffersTheSampleAndRejectsInviteLinks() {
        ui.onNodeWithText("Servers").performClick()
        ui.onNodeWithText("Telegram channel").performClick()
        ui.onNodeWithText(TelegramFeed.SAMPLE).performTextReplacement("https://t.me/+private")
        ui.onNodeWithText("Import from Telegram").assertIsNotEnabled()
        ui.onNodeWithText("Cancel").performClick()
    }

    @Test fun selectAllSkipsConnectedProfile() {
        val dao = ui.activity.app.repository.dao
        val rows = listOf("active", "other", "spare").map { Server(it, it, byteArrayOf(), false) }
        kotlinx.coroutines.runBlocking { dao.save(rows) }
        try {
            ui.runOnIdle { Session.publish(Status(Phase.Connected, "active")) }
            ui.onNodeWithText("Servers").performClick()
            ui.waitUntil(5000) { ui.onAllNodesWithText("Select multiple").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Select multiple").performScrollTo().performClick()
            ui.onNodeWithText("Select all").performClick()
            ui.onNodeWithText("Remove (2)").assertIsEnabled()
            ui.onNodeWithText("active").assertIsNotEnabled()
            ui.onNodeWithText("other").assertIsEnabled()
        } finally {
            ui.runOnIdle { Session.publish(Status()) }
            kotlinx.coroutines.runBlocking { rows.forEach { dao.delete(it.id) } }
        }
    }

    @Test fun cancellingServerSwitchKeepsCurrentSession() {
        val dao = ui.activity.app.repository.dao
        val current = Server("syd", "Sydney 01", byteArrayOf(), false)
        val other = Server("par", "Paris 02", byteArrayOf(), false)
        kotlinx.coroutines.runBlocking { dao.save(listOf(current, other)) }
        try {
            ui.runOnIdle { Session.publish(Status(Phase.Connecting, current.id)) }
            ui.onNodeWithText("Servers").performClick()
            ui.waitUntil(5000) { ui.onAllNodesWithText(other.label).fetchSemanticsNodes().isNotEmpty() }
            for (phase in listOf(Phase.Connecting, Phase.Reconnecting, Phase.Connected)) {
                ui.runOnIdle { Session.publish(Status(phase, current.id)) }
                ui.onNodeWithText(other.label).performScrollTo().performClick()
                ui.onNodeWithText("Switch and connect").assertIsEnabled()
                ui.onNodeWithText("Cancel").performClick()
                ui.onNodeWithText("Change server?").assertDoesNotExist()
                check(Session.current.value.id == current.id && Session.current.value.phase == phase)
            }
        } finally {
            ui.runOnIdle { Session.publish(Status()) }
            kotlinx.coroutines.runBlocking { dao.delete(current.id); dao.delete(other.id) }
        }
    }

    @Test fun latencySurvivesNavigationAndMissedProbes() {
        val dao = ui.activity.app.repository.dao
        val row = Server("test", "Local", byteArrayOf(), false)
        val connected = Status(Phase.Connected, row.id)
        kotlinx.coroutines.runBlocking { dao.save(listOf(row)) }
        try {
            val first = connected.probe.recordProbe(112L)
            ui.runOnIdle { Session.publish(connected.copy(probe = first)) }
            ui.waitUntil(5000) { ui.onAllNodesWithText("112 ms").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Settings").performClick()
            val missed = first.recordProbe(null).recordProbe(null)
            check(missed.retryAfterMs == 10_000L)
            ui.runOnIdle { Session.publish(connected.copy(probe = missed)) }
            ui.onNodeWithText("Connection").performClick()
            ui.onNodeWithText("Last 112 ms").assertIsDisplayed()
            ui.onNodeWithText("No reply").assertDoesNotExist()
            ui.runOnIdle { Session.publish(connected.copy(probe = missed.recordProbe(83L))) }
            ui.onNodeWithText("83 ms").assertIsDisplayed()
            ui.runOnIdle { Session.publish(connected.copy(probe = connected.probe.recordProbe(null))) }
            ui.onNodeWithText("No reply").assertIsDisplayed()
        } finally {
            ui.runOnIdle { Session.publish(Status()) }
            kotlinx.coroutines.runBlocking { dao.delete(row.id) }
        }
    }

    @Test fun dashboardAndRouting() {
        ui.onNodeWithText("Disconnected").assertExists()
        ui.onNodeWithText("Settings").performClick()
        ui.onNodeWithText("Separate apps").performScrollTo().performClick()
        ui.onNodeWithText("Include · Only selected apps use VPN").performClick()
        ui.runOnIdle { check(ui.activity.app.settings.value.mode == Split.Include) }
        ui.onNodeWithText("Exclude · Selected apps bypass VPN").performClick()
        ui.runOnIdle { check(ui.activity.app.settings.value.mode == Split.Exclude) }
        ui.onNodeWithText("Disabled · All apps use VPN").performClick()
        ui.runOnIdle { check(ui.activity.app.settings.value.mode == Split.Disabled) }
        ui.onNodeWithText("Servers").performClick()
        ui.onNodeWithText("Add servers").performClick()
        ui.onNodeWithText("Get all Voidly profiles").assertIsDisplayed()
        ui.onNodeWithText("Choose files").performScrollTo().assertIsDisplayed()
    }

    @Test fun persianLogWithEvents() {
        ui.runOnIdle {
            ui.activity.app.change { it.copy(language = "fa") }
            Session.note(Stage.WG)
        }
        ui.onNodeWithText("رویدادها").performClick()
        ui.onNodeWithText("کپی گزارش").assertIsDisplayed()
        ui.onNodeWithText("WG").assertIsDisplayed()
        ui.runOnIdle { Session.clearHistory() }
    }

    @Test fun chooseEngineFromOneRow() {
        ui.onNodeWithText("Settings").performClick()
        ui.onNodeWithText("AmneziaWG").performScrollTo().performClick()
        ui.onNodeWithText("Auto").performClick()
        ui.runOnIdle { check(ui.activity.app.settings.value.engine == EngineMode.Auto) }
    }

    @Test fun homeMapReplacesTraceTabAndUpdateChecksCanBeDisabled() {
        ui.onNodeWithTag("geoBackground").assertIsDisplayed()
        ui.onNodeWithText("Traceroute").assertDoesNotExist()
        ui.onNodeWithText("GeoTrace").assertDoesNotExist()
        val map = ui.onNodeWithTag("routeArea").fetchSemanticsNode().boundsInRoot
        val button = ui.onNodeWithTag("power").fetchSemanticsNode().boundsInRoot
        check(map.top >= button.bottom && map.height > 0)
        ui.onNodeWithText("Settings").performClick()
        ui.onNodeWithText("Automatic update checks").performScrollTo().performClick()
        ui.runOnIdle { check(!ui.activity.app.settings.value.autoUpdate) }
        ui.onNodeWithText("Check for updates").performScrollTo().assertIsEnabled()
        ui.onNodeWithText("Email feedback").performScrollTo().assertIsDisplayed()
    }

    @Test fun estimatedLegendNeedsMappedLocationsAndClearsWithSession() {
        // Public (non-documentation) address: reserved IPs are never geolocated.
        val route = ConnectionRoute(OriginRecord("IR", 35.7, 51.4, 1, "Tehran"), "203.0.114.9")
        val status = Status(Phase.Connected, "demo", route = route)
        try {
            ui.runOnIdle { Session.publish(status) }
            ui.onNodeWithTag("routeLegend").assertDoesNotExist()
            kotlinx.coroutines.runBlocking {
                val hop = TraceHop(3, "203.0.114.9", 42.0, TraceLocation("Frankfurt", 50.1, 8.67))
                route.collect({
                    kotlinx.coroutines.flow.flowOf(TraceMeasurement(TraceMode.DIRECT, route.endpoint,
                        listOf(hop), TraceStatus.REACHED))
                }) { null }
            }
            ui.waitUntil(5000) { ui.onAllNodesWithTag("routeLegend").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Estimated path").assertIsDisplayed()
            ui.runOnIdle { Session.publish(Status()) }
            ui.onNodeWithTag("routeLegend").assertDoesNotExist()
        } finally {
            ui.runOnIdle { Session.publish(Status()) }
        }
    }

    @Test fun connectedHomeShowsTotalsAndOnlyPublicAddress() {
        val route = ConnectionRoute(OriginRecord("IR", 35.7, 51.4, 1, "Tehran"), "192.0.2.9")
        val status = Status(Phase.Connected, "test-secret", counters = Counters(1, 8192, 4096),
            seconds = 123, speed = Speed(25, 10), tunnelIp = "10.0.0.7", exitIp = "203.0.113.1", route = route)
        try {
            ui.runOnIdle { Session.publish(status) }
            ui.onNodeWithText("00:02:03").assertIsDisplayed()
            ui.onNodeWithText("203.0.113.1", substring = true).assertIsDisplayed()
            ui.onNodeWithText("10.0.0.7", substring = true).assertDoesNotExist()
            ui.onNodeWithText("Received ", substring = true).assertIsDisplayed()
            ui.onNodeWithText("Sent ", substring = true).assertIsDisplayed()
            ui.runOnIdle {
                Session.note(Stage.Retry, 2500, 2)
                Session.note(Stage.NetworkChanged, network = LinkKind.Cellular, previous = LinkKind.WiFi)
                Session.fail(Problem.Timeout)
                val report = Session.events.value.report()
                check("2500 ms" in report && "WiFi → Cellular" in report)
                check(listOf("test-secret", "10.0.0.7", "203.0.113.1", "192.0.2.9").none { it in report })
                check(Session.samples.value.isEmpty())
            }
            ui.onNodeWithText("Activity").performClick()
            ui.onNodeWithText("Errors").performClick()
            ui.onNodeWithText("No handshake within 20 seconds.").assertIsDisplayed()
            ui.onNodeWithText("Network").assertDoesNotExist()
        } finally {
            ui.runOnIdle { Session.publish(Status()); Session.clearHistory() }
        }
    }

    @Test fun changeLanguageAndTheme() {
        ui.onNodeWithText("Settings").performClick()
        ui.onNodeWithTag("cycleTheme").performClick()
        ui.onNodeWithText("Light").performClick()
        ui.onNodeWithText("Dark").assertExists()
        ui.onNodeWithText("فارسی").performClick()
        ui.onNodeWithText("تفکیک برنامه‌ها").assertExists()
        ui.runOnIdle {
            val settings = ui.activity.app.settings.value
            check(settings.theme == Theme.Dark && settings.language == "fa")
            check(ui.activity.localized("fa").resources.configuration.layoutDirection == 1)
        }
    }
}
