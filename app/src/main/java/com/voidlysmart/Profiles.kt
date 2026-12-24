package com.voidlysmart

import com.wireguard.config.Config as WireConfig
import com.wireguard.config.InetAddresses
import org.amnezia.awg.config.Config as AmneziaConfig
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import kotlin.io.encoding.Base64

enum class Split { Disabled, Include, Exclude }
enum class EngineMode { Auto, WireGuard, AmneziaWG }
enum class Theme { System, Light, Dark }

data class Settings(
    val mode: Split = Split.Disabled,
    val apps: Set<String> = emptySet(),
    val dns: String = "",
    val ipv6: Boolean = true,
    val awg: Boolean = false,
    val reconnect: Boolean = true,
    val failover: Boolean = false,
    val refresh: Boolean = false,
    val renew: Boolean = true,
    val showStatus: Boolean = true,
    val autoUpdate: Boolean = true,
    val theme: Theme = Theme.System,
    val language: String = "",
    val selected: String = "",
    val engine: EngineMode = if (awg) EngineMode.Auto else EngineMode.WireGuard
) {
    val allowsAwg get() = engine != EngineMode.WireGuard
    fun usesAwg(nativeProfile: Boolean): Boolean {
        require(!nativeProfile || allowsAwg)
        return nativeProfile || engine == EngineMode.AmneziaWG
    }
}

const val MAX_BODY = 1024 * 1024
fun InputStream.bounded(max: Int = MAX_BODY): ByteArray = use {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = read(buffer)
        if (n < 0) break
        require(result.size() + n <= max)
        result.write(buffer, 0, n)
    }
    result.toByteArray()
}

fun sourceUrl(value: String): String {
    require(value.length <= 4096)
    val uri = URI(value.trim())
    require(uri.scheme.equals("https", true) && uri.host != null && uri.userInfo == null &&
        uri.fragment == null && uri.port in listOf(-1, 443))
    val decoded = uri.path + "?" + uri.query.orEmpty()
    require(decoded.none { it.isISOControl() })
    require(!Regex("(?i)(private|pre[_+ -]*shared)[_+ -]*key|\\[(interface|peer)]").containsMatchIn(decoded))
    require(!Regex("(?i)%[0-9a-f]{2}").containsMatchIn(decoded))
    if (uri.host.equals("github.com", true)) {
        val parts = uri.rawPath.removePrefix("/").split("/")
        require(parts.size >= 5 && parts[2] == "blob" && uri.query == null)
        return "https://raw.githubusercontent.com/" + parts.filterIndexed { i, _ -> i != 2 }.joinToString("/")
    }
    return uri.toASCIIString()
}

fun dnsServers(value: String): List<String> {
    if (value.isBlank()) return emptyList()
    return value.split(",").map { part ->
        val ip = part.trim()
        require('%' !in ip && ip.length <= 45)
        val address = InetAddresses.parse(ip)
        require(!address.isAnyLocalAddress && !address.isMulticastAddress && !address.isLoopbackAddress)
        ip
    }.distinct().also { require(it.size <= 4) }
}

// Each client profile represents one independently verifiable exit. Reject commands,
// proxy sections, ambiguous duplicate keys and partial routes instead of executing or
// silently widening them. Never include a field value in an exception message.
class Profile private constructor(
    private val iface: Map<String, String>,
    private val peer: Map<String, String>,
    val providerName: String?
) {
    val awg = iface.keys.any { it in extras }
    val host = peer.getValue("endpoint").substringBeforeLast(':').removeSurrounding("[", "]")
    val tunnelIp get() = listOfIps(iface.getValue("address")).first { ':' !in it }.substringBefore('/')
    val identity get() = peer.getValue("publickey")
    private val port = peer.getValue("endpoint").substringAfterLast(':')
    private fun listOfIps(value: String) = value.split(',').map { it.trim() }

    internal fun v2rayLink(label: String): String {
        require(!awg)
        fun escape(value: String) = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")
        val params = linkedMapOf(
            "publickey" to identity, "address" to iface.getValue("address"),
            "presharedkey" to peer["presharedkey"], "mtu" to iface["mtu"], "dns" to iface["dns"]
        ).mapNotNull { (k, v) -> v?.let { k + "=" + escape(it.filterNot(Char::isWhitespace)) } }
        return "wireguard://" + escape(iface.getValue("privatekey")) + "@" + peer.getValue("endpoint") +
            "?" + params.joinToString("&") + "#" + escape(label)
    }

    fun render(settings: Settings? = null, resolvedHost: String? = null): String {
        val client = iface.toMutableMap()
        val remote = peer.toMutableMap()
        if (settings != null) {
            if (settings.usesAwg(awg) && !awg) {
                client["jc"] = "2"
                client["jmin"] = "48"
                client["jmax"] = "64"
                normalizeAwg(client)
            }
            val addresses = listOfIps(iface.getValue("address"))
            val routes = listOfIps(peer.getValue("allowedips"))
            val useV6 = settings.ipv6 && addresses.any { ':' in it } && "::/0" in routes
            if (!useV6) {
                client["address"] = addresses.filterNot { ':' in it }.joinToString(", ")
                remote["allowedips"] = routes.filterNot { ':' in it }.joinToString(", ")
            }
            val dns = dnsServers(settings.dns.ifBlank { iface["dns"].orEmpty() })
            val usable = dns.filter { useV6 || ':' !in it }
            require(usable.isNotEmpty()) // never silently inherit a physical network resolver
            client["dns"] = usable.joinToString(", ")
            when (settings.mode) {
                Split.Disabled -> Unit
                Split.Include, Split.Exclude -> {
                    require(settings.mode != Split.Include || settings.apps.isNotEmpty())
                    require(settings.apps.all { it.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*")) })
                    if (settings.apps.isNotEmpty()) {
                        val key = if (settings.mode == Split.Include) "includedapplications" else "excludedapplications"
                        client[key] = settings.apps.sorted().joinToString(", ")
                    }
                }
            }
            // Keep rekeying even if Include mode does not route this app's own traffic.
            remote["persistentkeepalive"] = (remote["persistentkeepalive"]?.toIntOrNull()
                ?.takeIf { it in 1..25 } ?: 25).toString()
        }
        if (resolvedHost != null) {
            val ip = InetAddresses.parse(resolvedHost).hostAddress!!
            remote["endpoint"] = if (':' in ip) "[$ip]:$port" else "$ip:$port"
        }
        return buildString {
            appendLine("[Interface]")
            for ((k, v) in client) appendLine(names.getValue(k) + " = " + v)
            appendLine()
            appendLine("[Peer]")
            for ((k, v) in remote) appendLine(names.getValue(k) + " = " + v)
        }
    }

    companion object {
        // QR and link imports accept one profile. Preserve its safe title only for import.
        internal fun singleForImport(raw: String): String {
            val profile = batch(raw).single()
            return (profile.providerName?.let { "# Name: $it\n" } ?: "") + profile.render()
        }

        private val labelPattern = Regex("""(?i)^#\s*(?:profile[ _-]?)?(?:name|title|remarks?)\s*[:=]\s*(.+)$""")
        fun safeName(value: String?): String? = value?.trim()?.takeIf { name ->
            name.length in 1..160 && name.none { it.isISOControl() || it in '\u202A'..'\u202E' } &&
                "://" !in name && !Regex("""(?i)(private|preshared)key|[a-z0-9+/]{43}=""").containsMatchIn(name)
        }

        private val extras = "Jc Jmin Jmax S1 S2 S3 S4 H1 H2 H3 H4 I1 I2 I3 I4 I5".split(' ').associateBy { it.lowercase() }
        private val remoteFields = "PublicKey PresharedKey AllowedIPs Endpoint PersistentKeepalive".split(' ').associateBy { it.lowercase() }
        private val names = "Address DNS PrivateKey ListenPort MTU IncludedApplications ExcludedApplications".split(' ')
            .associateBy { it.lowercase() } + extras + remoteFields
        private val header = Regex("(?im)^\\s*\\[interface]\\s*$")
        private val keyFields = setOf("privatekey", "publickey", "presharedkey")

        // The native AWG 2.x parser requires a complete header set even in
        // compatibility mode. Never guess a missing member of a custom set.
        private fun normalizeAwg(fields: MutableMap<String, String>) {
            if (fields.keys.none { it in extras }) return
            val headers = (1..4).map { "h$it" }
            if (headers.none { it in fields }) {
                headers.forEachIndexed { index, key -> fields[key] = (index + 1).toString() }
            }
            val ranges = headers.map { key ->
                val value = requireNotNull(fields[key])
                require(value.matches(Regex("[0-9]{1,10}(-[0-9]{1,10})?")))
                val lo = value.substringBefore('-').toLong()
                val hi = value.substringAfter('-').toLong()
                require(lo <= hi && hi <= 0xffff_ffffL)
                lo..hi
            }.sortedBy { it.first }
            require(ranges.zipWithNext().all { (left, right) -> left.last < right.first })
            if ((fields["jc"]?.toInt() ?: 0) > 0) {
                require(fields.getValue("jmin").toInt() > 0 && fields.getValue("jmax").toInt() > 0)
            }
        }

        fun batch(raw: String): List<Profile> {
            require(raw.length in 1..MAX_BODY)
            val text = raw.removePrefix("\uFEFF").lineSequence().map { it.substringBefore('#').trim() }
                .filter { it.isNotEmpty() && it != "---" }.joinToString("\n")
            val decoded = if ('[' !in text) {
                Base64.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL).decode(text.replace("\n", "")).decodeToString(throwOnInvalidSequence = true)
            } else raw
            val labels = mutableListOf<String?>()
            var pending: String? = null
            var inInterface = false
            val clean = decoded.removePrefix("\uFEFF").lineSequence().map { line ->
                val field = line.substringBefore('#').trim()
                val name = labelPattern.matchEntire(line.trim())?.groupValues?.get(1)?.let(::safeName)
                when {
                    field.equals("[Interface]", true) -> {
                        require(labels.size < 64)
                        labels.add(pending)
                        pending = null
                        inInterface = true
                    }
                    field.equals("[Peer]", true) -> inInterface = false
                    name != null && inInterface -> labels[labels.lastIndex] = name
                    name != null -> pending = name
                }
                field
            }.filter { it.isNotEmpty() && it != "---" }.joinToString("\n")
            val indices = header.findAll(clean).take(65).map { it.range.first }.toList()
            require(indices.size in 1..64 && indices.first() == 0)
            return (indices + clean.length).zipWithNext().mapIndexed { i, (a, b) ->
                parse(clean.substring(a, b).trim(), labels[i])
            }
        }

        private fun parse(text: String, providerName: String?): Profile {
            require(text.length <= 32768)
            val iface = linkedMapOf<String, String>()
            val peer = linkedMapOf<String, String>()
            var inPeer = false
            for (line in text.lines().drop(1)) {
                if (line.equals("[Peer]", true)) {
                    require(!inPeer)
                    inPeer = true
                    continue
                }
                require('=' in line && line.length <= 4096 && line.none { it.isISOControl() && it != '\t' })
                val key = line.substringBefore('=').trim().lowercase()
                val value = line.substringAfter('=').trim()
                if (key == "includedapplications" || key == "excludedapplications") continue
                require(key in names && (key in remoteFields) == inPeer && value.isNotBlank())
                if (key in keyFields) {
                    require(value.length == 44 && Base64.decode(value).let { bytes ->
                        bytes.size == 32 && bytes.any { it != 0.toByte() }
                    })
                }
                val section = if (inPeer) peer else iface
                if (key in section) {
                    require(key in setOf("address", "dns", "allowedips"))
                    section[key] = section.getValue(key) + ", " + value
                } else section[key] = value
            }
            require("privatekey" in iface && "publickey" in peer && "endpoint" in peer)
            for (field in listOf("jc", "jmin", "jmax", "s1", "s2", "s3", "s4")) {
                iface[field]?.let { require(it.toInt() in 0..if (field == "jc") 128 else 4096) }
            }
            if ("jmin" in iface && "jmax" in iface) require(iface.getValue("jmin").toInt() <= iface.getValue("jmax").toInt())
            normalizeAwg(iface)
            require('@' !in peer.getValue("endpoint") && '%' !in peer.getValue("endpoint"))
            require(iface.getValue("address").split(',').any { ':' !in it })
            require("0.0.0.0/0" in peer.getValue("allowedips").split(',').map { it.trim() })
            require(peer.getValue("endpoint").substringAfterLast(':').toInt() in 1..65535)
            dnsServers(iface["dns"].orEmpty())
            iface["mtu"]?.let { require(it.toInt() in 1280..9000) }
            val profile = Profile(iface, peer, providerName)
            val stream = profile.render().byteInputStream()
            if (profile.awg) AmneziaConfig.parse(stream) else WireConfig.parse(stream)
            return profile
        }
    }
}
