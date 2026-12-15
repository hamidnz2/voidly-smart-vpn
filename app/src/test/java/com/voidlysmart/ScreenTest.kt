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

    private fun checkFit() {
        ui.onAllNodes(hasScrollAction()).assertCountEquals(0)
        val frame = ui.onNodeWithTag("homeBody").fetchSemanticsNode().boundsInRoot
        for (text in listOf("Disconnected", "Add servers", "↓ Download", "↑ Upload", "00:00:00", "Get all Voidly profiles")) {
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
        ui.onNodeWithText("Continue").assertIsDisplayed().performClick()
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
        ui.onNodeWithText("Get all Voidly profiles").assertExists()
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
        ui.onNodeWithText("Choose files").assertExists()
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

    @Test fun changeLanguageAndTheme() {
        ui.onNodeWithText("Settings").performClick()
        ui.onNodeWithText("Dark").performClick()
        ui.onNodeWithText("فارسی").performClick()
        ui.onNodeWithText("تفکیک برنامه‌ها").assertExists()
        ui.runOnIdle {
            val settings = ui.activity.app.settings.value
            check(settings.theme == Theme.Dark && settings.language == "fa")
            check(ui.activity.localized("fa").resources.configuration.layoutDirection == 1)
        }
    }
}
