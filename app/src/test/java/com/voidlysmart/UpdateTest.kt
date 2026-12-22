package com.voidlysmart

import org.junit.Test
import org.junit.Assert.*
import org.json.*

class UpdateTest {
    @Test fun dailyCheckHandlesFirstLaunchAndClockChanges() {
        assertTrue(updateDue(100, 0))
        assertTrue(updateDue(100, 500))
        assertFalse(updateDue(86_400_099, 100))
        assertTrue(updateDue(86_400_100, 100))
    }

    @Test fun validatesFallbackRedirect() {
        val base = "https://github.com/hamidnz2/voidly-smart-vpn/releases/tag/v"
        assertEquals("0.6.4", Updates.releaseTag(base + "0.6.4"))
        for (bad in listOf(base + "0.6.4-beta", base + "../", base.replace("hamidnz2","other") + "0.6.4"))
            assertTrue(runCatching { Updates.releaseTag(bad) }.isFailure)
    }

    @Test fun realTcpProbeClosesSocket() {
        java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val client = java.net.Socket()
            assertTrue(measureTcp(client, server.localSocketAddress as java.net.InetSocketAddress) >= 1)
            assertTrue(client.isClosed)
        }
    }

    private fun release(vararg variants: String) = JSONObject().put("tag_name","v0.10.0")
        .put("draft",false).put("prerelease",false).put("assets",JSONArray(variants.map {
            JSONObject().put("name","Voidly-Smart-VPN-v0.10.0-$it.apk")
                .put("size",12345678).put("digest","sha256:"+"a".repeat(64))
        }))
    @Test fun picksBestAbiAndSkipsOlderVersions() {
        val raw = release("universal-android7plus","armeabi-v7a","arm64-v8a").toString()
        val abis = listOf("arm64-v8a","armeabi-v7a")
        assertTrue(Updates.select(raw,"0.9.9",abis)!!.name.endsWith("arm64-v8a.apk"))
        assertTrue(Updates.select(raw,"0.9.9",listOf("x86"))!!.name.endsWith("universal-android7plus.apk"))
        assertNull(Updates.select(raw,"0.10.0",abis))
        assertNull(Updates.select(raw,"1.0.0",abis))
    }
    @Test fun cachedAssetIsRevalidatedForCurrentInstall() {
        val abis = listOf("arm64-v8a")
        val item = requireNotNull(Updates.select(release(abis.single()).toString(), "0.6.5", abis))
        assertEquals(item, Updates.select(item.releaseJson(), "0.6.5", abis))
        assertNull(Updates.select(item.releaseJson(), "0.10.0", abis))
    }

    @Test fun rejectsBadReleases() {
        fun rejected(obj: JSONObject) = check(runCatching {
            Updates.select(obj.toString(),"0.6.3",listOf("arm64-v8a"))
        }.isFailure)
        rejected(release("arm64-v8a").put("draft",true))
        rejected(release("arm64-v8a").put("prerelease",true))
        rejected(release("x86"))
        val bad = release("arm64-v8a")
        bad.getJSONArray("assets").getJSONObject(0).put("digest","sha256:abc")
        rejected(bad)
    }
}
