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
