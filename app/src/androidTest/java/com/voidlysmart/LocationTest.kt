package com.voidlysmart

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class LocationTest {
    @Test fun bundledDataWorksOffline() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("AU", Countries.lookup(app, "1.0.0.1", "test"))
        assertEquals("JP", Countries.lookup(app, "2001:200::1", "test"))
        assertNull(Countries.lookup(app, "192.168.0.1", "test"))
        assertEquals("DE", Countries.lookup(app, "edge.de", "test"))
        assertEquals("🇯🇵", flag(places["ap-northeast-1"]?.first))
    }
}
