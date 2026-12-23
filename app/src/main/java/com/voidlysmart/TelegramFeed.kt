package com.voidlysmart

import java.net.URI
import java.net.URLDecoder

/** Only public channel previews. No login, pagination, attachment requests or linked feeds. */
internal object TelegramFeed {
    const val LIMIT = 10
    const val SAMPLE = "https://t.me/WireVpnGuard"
    private val channel = Regex("""(?i)(?:@|(?:https://)?(?:t\.me|telegram\.me)/(?:s/)?)([a-z][a-z0-9_]{3,31})/?""")
    private val post = Regex("""data-post="([a-zA-Z0-9_]+)/(\d{1,18})"""")
    private val uri = Regex("""(?i)wireguard://[^\s<>]+""")
    private val header = Regex("""(?im)^[ \t]*\[interface][ \t]*$""")
    private val breaks = Regex("""(?i)<(?:br\s*/?|/pre|/p)>""")
    private val tag = Regex("""<[^<>]{1,512}>""")

    fun url(input: String): String? {
        if (input.length > 128) return null
        val name = channel.matchEntire(input.trim())?.groupValues?.get(1)?.lowercase() ?: return null
        if (name in setOf("joinchat", "share", "proxy", "socks", "login", "addstickers")) return null
        return "https://t.me/s/$name"
    }

    private fun decode(raw: String): String =
        URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8").also { value ->
            require(value.none { it.isISOControl() || it == '#' })
        }

    private fun fromLink(raw: String): Profile {
        require(raw.length <= 4096)
        val link = URI(raw)
        require(link.rawPath.isNullOrEmpty() && link.host != null && link.port in 1..65535)
        val privateKey = decode(requireNotNull(link.rawUserInfo))
        val params = mutableMapOf<String,String>()
        for (pair in requireNotNull(link.rawQuery).split('&')) {
            require('=' in pair)
            val key = pair.substringBefore('=').lowercase()
            require(params.put(key, decode(pair.substringAfter('='))) == null)
        }
        val address = params.getValue("address")
        val routes = params["allowedips"] ?: if (':' in address) "0.0.0.0/0, ::/0" else "0.0.0.0/0"
        val label = link.rawFragment?.let { Profile.safeName(decode(it)) }
        val config = buildString {
            label?.let { appendLine("# Name: $it") }
            appendLine("[Interface]")
            appendLine("PrivateKey = $privateKey")
            appendLine("Address = $address")
            appendLine("DNS = " + (params["dns"] ?: "1.1.1.1, 1.0.0.1"))
            params["mtu"]?.let { appendLine("MTU = $it") }
            appendLine("[Peer]")
            appendLine("PublicKey = " + params.getValue("publickey"))
            params["presharedkey"]?.let { appendLine("PresharedKey = $it") }
            params["keepalive"]?.let { appendLine("PersistentKeepalive = $it") }
            appendLine("AllowedIPs = $routes")
            appendLine("Endpoint = " + link.rawAuthority.substringAfterLast('@'))
        }
        return Profile.batch(config).single()
    }

    fun parse(url: String, html: String): List<Profile> {
        require(html.length in 1..MAX_BODY && url == TelegramFeed.url(url))
        val name = url.substringAfterLast('/')
        val posts = post.findAll(html).take(100).toList()
        val found = linkedMapOf<String, Profile>()
        var attempts = 0
        fun accept(parse: () -> Profile) {
            if (attempts++ >= 40 || found.size >= LIMIT) return
            val profile = try { parse() } catch (_: Exception) { return }
            found.putIfAbsent(profile.render(), profile)
        }
        val recent = posts.indices.filter { posts[it].groupValues[1].equals(name, true) }
            .sortedByDescending { posts[it].groupValues[2].toLong() }.take(20)
        for (i in recent) {
            if (found.size >= LIMIT || attempts >= 40) break
            val start = posts[i].range.last + 1
            val end = posts.getOrNull(i+1)?.range?.first ?: html.length
            val block = html.substring(start, minOf(end, start + 65536))
            val body = block.substringAfter("tgme_widget_message_text", "").substringAfter('>', "")
                .substringBefore("</div>").take(32768)
            val text = tag.replace(breaks.replace(body, "\n"), "").replace("&amp;", "&")
                .replace("&#43;", "+").replace("&#x2F;", "/").replace("&nbsp;", " ")
                .replace("&#61;", "=").replace("\r", "")
            for (match in uri.findAll(text).take(LIMIT)) accept { fromLink(match.value) }
            val headers = header.findAll(text).take(LIMIT + 1).map { it.range.first }.toList()
            for ((index, offset) in headers.take(LIMIT).withIndex()) {
                val section = text.substring(offset, headers.getOrNull(index + 1) ?: text.length)
                    .lineSequence().takeWhile { line ->
                        val field = line.trim()
                        field.isBlank() || field.startsWith('#') || field.startsWith('[') || '=' in field
                    }.joinToString("\n")
                val label = text.substring(0, offset).trimEnd().substringAfterLast('\n')
                accept { Profile.batch((if (label.startsWith('#')) "$label\n" else "") + section).single() }
            }
        }
        require(found.isNotEmpty())
        return found.values.toList()
    }
}
