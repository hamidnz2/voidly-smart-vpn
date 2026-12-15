package com.voidlysmart

import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PersianLogTest {
    @Test fun openLogWithoutChangingSavedLanguage() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val app = inst.targetContext.applicationContext as SmartApp
        val fa = app.localized("fa")
        val activity = inst.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            inst.runOnMainSync {
                Session.note(Stage.WG)
                val prefs = app.settings.value.copy(language = "fa")
                activity.setContent { SmartScreen(activity, prefs) }
            }
            fun find(id: Int): AccessibilityNodeInfo {
                val label = fa.getString(id)
                repeat(40) {
                    val root = inst.uiAutomation.rootInActiveWindow
                    if (root?.packageName == app.packageName) {
                        root.findAccessibilityNodeInfosByText(label)?.firstOrNull { it.text?.toString() == label }?.let { return it }
                    }
                    Thread.sleep(150)
                }
                error("Expected app control unavailable")
            }
            var tab = find(R.string.log)
            while (!tab.isClickable) tab = requireNotNull(tab.parent)
            check(tab.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            find(R.string.copy_log)
            find(R.string.save)
        } finally {
            inst.runOnMainSync { activity.finish() }
        }
    }
}
