package com.voidlysmart

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class IssueTest {
    @Test fun oneRequestedProfile() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("requestedIssue") == "one")
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as SmartApp
        runBlocking(Dispatchers.IO) {
            var step = "availability"
            try {
                val raw = fetchHttps("https://api.voidly.ai/v1/vpn/availability")
                val regions = availability(raw, System.currentTimeMillis())
                val id = regions.ids.firstOrNull { it == "eu-west-1" } ?: regions.ids.first()
                step = "issue"
                val row = VoidlyIssuer.issue(app.repository, id)
                step = "verify"
                val stored = requireNotNull(app.repository.dao.get(row.id))
                check(!app.repository.read(stored).awg)
                app.change { it.copy(selected = row.id) }
            } catch (e: IssuanceError) { error("HTTP_${e.status}") }
            catch (e: Exception) { val line = e.stackTrace.firstOrNull { it.fileName in setOf("Profiles.kt", "VoidlyIssuer.kt", "Sources.kt") }
                error("Failure_${step}_${e.javaClass.simpleName} ${line?.fileName}:${line?.lineNumber}") }
        }
    }
}
