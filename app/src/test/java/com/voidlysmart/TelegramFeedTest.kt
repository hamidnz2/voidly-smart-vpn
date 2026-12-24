package com.voidlysmart

import java.net.URLEncoder
import org.junit.Assert.*
import org.junit.Test

internal fun channelPost(n: Int, body: String, channel: String = "WireVpnGuard") =
    """<div data-post="$channel/$n"><div class="tgme_widget_message_text js-message_text">${body.replace("\n","<br/>")}</div></div>"""

internal fun wgLink(peer: String, name: String = "Provider") =
    "wireguard://" + URLEncoder.encode(randomKey(), "UTF-8") +
        "@192.0.2.1:500?address=172.16.0.2%2F32%2Cfd00%3A%3A1%2F128&amp;reserved=206,20,252" +
        "&amp;publickey=" + URLEncoder.encode(peer, "UTF-8") + "&amp;mtu=1420#" + URLEncoder.encode(name, "UTF-8")

class TelegramFeedTest {
    private val url = "https://t.me/s/wirevpnguard"

    @Test fun onlyCanonicalPublicChannels() {
        for (link in listOf("@WireVpnGuard", TelegramFeed.SAMPLE, "t.me/WireVpnGuard/", url))
            assertEquals(url, TelegramFeed.url(link))
        for (link in listOf("https://t.me/+invite", "https://t.me/name/123", "https://t.me@other.test/name",
            "https://t.me/share?url=test", "https://t.me/s/%2Fprivate", "https://t.me/proxy"))
            assertNull(TelegramFeed.url(link))
    }

    @Test fun newestDistinctProfilesEvenWithSharedPeer() {
        val peer = randomKey()
        val latest = wgLink(peer, "Latest")
        val page = (1..25).joinToString("") { channelPost(it, wgLink(peer, "WG-$it")) } +
            channelPost(26, latest) + channelPost(27, latest) + channelPost(28, "wireguard://invalid") +
            channelPost(29, wgLink(peer, "Other"), "OtherChannel")
        val profiles = TelegramFeed.parse(url, page)
        assertEquals(10, profiles.size)
        assertEquals("Latest", profiles.first().providerName)
        assertEquals("WG-17", profiles.last().providerName)
        assertTrue(profiles.all { it.identity == peer && it.render(Settings()).contains("DNS = 1.1.1.1") })
    }

    @Test fun boundedPageNoRecursiveLookupAndNoFieldInjection() {
        val html = channelPost(1, profile()) + (2..21).joinToString("") { channelPost(it, TelegramFeed.SAMPLE) }
        assertThrows(IllegalArgumentException::class.java) { TelegramFeed.parse(url, html) }
        val invalid = wgLink(randomKey()).replace("1420", "1420%0ADNS%20%3D%209.9.9.9")
        assertThrows(IllegalArgumentException::class.java) { TelegramFeed.parse(url, channelPost(1, invalid)) }
        val valid = channelPost(50, "# Name: Example\n" + profile() + "\n@channel")
        assertEquals("Example", TelegramFeed.parse(url, valid).single().providerName)
    }
}
