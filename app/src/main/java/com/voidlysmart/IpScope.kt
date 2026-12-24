package com.voidlysmart

import java.net.InetAddress

/** Address scope of a traceroute responder; only [PUBLIC] may be geolocated. */
internal enum class IpScope { PUBLIC, PRIVATE, SHARED_CGNAT, LOCAL, RESERVED, UNKNOWN }

/**
 * Classifies a numeric IP literal. Private, shared (CGNAT), local and
 * reserved responders are real hops but have no public location; they must
 * be labelled as such instead of "location unknown" or a fabricated GeoIP
 * country. Non-numeric input is [IpScope.UNKNOWN].
 */
internal fun ipScope(address: String?): IpScope {
    val text = address?.trim()?.substringBefore('%') ?: return IpScope.UNKNOWN
    val bytes = parseIpLiteral(text) ?: return IpScope.UNKNOWN
    return if (bytes.size == 4) ipv4Scope(bytes) else ipv6Scope(bytes)
}

private fun ipv4Scope(b: ByteArray): IpScope {
    val a = b[0].toInt() and 0xff
    val c = b[1].toInt() and 0xff
    val d = b[2].toInt() and 0xff
    return when {
        a == 10 || (a == 172 && c in 16..31) || (a == 192 && c == 168) -> IpScope.PRIVATE
        a == 100 && c in 64..127 -> IpScope.SHARED_CGNAT
        a == 127 || (a == 169 && c == 254) || a == 0 -> IpScope.LOCAL
        a >= 224 || (a == 192 && c == 0 && d <= 2) || (a == 198 && c in 18..19) ||
            (a == 198 && c == 51 && d == 100) || (a == 203 && c == 0 && d == 113) ->
            IpScope.RESERVED
        else -> IpScope.PUBLIC
    }
}

private fun ipv6Scope(b: ByteArray): IpScope {
    val first = b[0].toInt() and 0xff
    val second = b[1].toInt() and 0xff
    val loopback = b.all { it == 0.toByte() } || (b.dropLast(1).all { it == 0.toByte() } && b[15] == 1.toByte())
    return when {
        loopback || (first == 0xfe && second and 0xc0 == 0x80) -> IpScope.LOCAL
        first and 0xfe == 0xfc -> IpScope.PRIVATE // fc00::/7 unique local
        first == 0xff || (first == 0x20 && second == 0x01 && (b[2].toInt() and 0xff) == 0x0d &&
            (b[3].toInt() and 0xff) == 0xb8) -> IpScope.RESERVED // multicast / documentation
        // IPv4-mapped ::ffff:a.b.c.d inherits the IPv4 scope.
        b.take(10).all { it == 0.toByte() } && b[10] == 0xff.toByte() && b[11] == 0xff.toByte() ->
            ipv4Scope(b.copyOfRange(12, 16))
        else -> IpScope.PUBLIC
    }
}

/** Strict numeric literal parse; never triggers DNS. */
private fun parseIpLiteral(text: String): ByteArray? {
    if (text.contains(':')) {
        // Reject zone ids and anything InetAddress would resolve by name.
        if (!text.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }) return null
        val parsed = runCatching { InetAddress.getByName(text).address }.getOrNull()
            ?: return null
        if (parsed.size == 16) return parsed
        // InetAddress collapses ::ffff:a.b.c.d to 4 bytes; rebuild the mapped form.
        if (parsed.size == 4 && text.lowercase().startsWith("::ffff:")) {
            return ByteArray(16).also {
                it[10] = 0xff.toByte(); it[11] = 0xff.toByte()
                parsed.copyInto(it, 12)
            }
        }
        return null
    }
    val parts = text.split('.')
    if (parts.size != 4) return null
    val bytes = ByteArray(4)
    for ((index, part) in parts.withIndex()) {
        if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return null
        val value = part.toInt()
        if (value > 255) return null
        bytes[index] = value.toByte()
    }
    return bytes
}
