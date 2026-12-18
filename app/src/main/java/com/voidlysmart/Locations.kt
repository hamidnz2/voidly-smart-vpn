package com.voidlysmart

import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.wireguard.config.InetAddresses
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

internal val places = mapOf(
    "eu-west-1" to ("DE" to "Frankfurt"), "us-east-1" to ("US" to "New York"),
    "ap-south-1" to ("IN" to "Bangalore"), "ap-northeast-1" to ("JP" to "Tokyo"),
    "ap-southeast-1" to ("SG" to "Singapore"), "eu-west-2" to ("GB" to "London"),
    "us-central-1" to ("US" to "Chicago"), "ca-central-1" to ("CA" to "Toronto"),
    "na-south-1" to ("MX" to "Mexico City"), "ap-southeast-2" to ("AU" to "Sydney"),
    "eu-west-3" to ("NL" to "Amsterdam"), "sa-east-1" to ("BR" to "São Paulo"),
    "eu-south-1" to ("ES" to "Madrid"), "ap-northeast-2" to ("KR" to "Seoul"),
    "af-south-1" to ("ZA" to "Johannesburg")
)

internal fun flag(code: String?): String =
    if (code == null || code.length != 2 || !code.all { it in 'A'..'Z' }) "🌐"
    else code.map { String(Character.toChars(0x1f1e6 + (it - 'A'))) }.joinToString("")

internal fun countryAt(data: ByteArray, ip: ByteArray): String? {
    val stride = ip.size + 2
    require(ip.size == 4 || ip.size == 16)
    require(data.size % stride == 0)
    var lo = 0
    var hi = data.size / stride
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        var cmp = 0
        for (i in ip.indices) {
            cmp = (data[mid * stride + i].toInt() and 255) - (ip[i].toInt() and 255)
            if (cmp != 0) break
        }
        if (cmp <= 0) lo = mid + 1 else hi = mid
    }
    if (lo == 0) return null
    return data.decodeToString(lo * stride - 2, lo * stride).takeUnless { it == "--" }
}

internal object Countries {
    private val measured = kotlinx.coroutines.flow.MutableStateFlow<Map<String, String>>(emptyMap())
    val estimates: kotlinx.coroutines.flow.StateFlow<Map<String, String>> = measured
    fun rememberAddress(context: Context, row: Server, ip: java.net.InetAddress) {
        val country = lookup(context, ip.hostAddress ?: return, "") ?: return
        val key = row.id + "/" + row.secret.contentHashCode()
        synchronized(measured) { measured.value = measured.value + (key to country) }
    }
    private val cache = mutableMapOf<Int, ByteArray>()
    private val codes = Locale.getISOCountries().toSet()
    private val names = codes.associateBy { Locale.Builder().setRegion(it).build().getDisplayCountry(Locale.ENGLISH).lowercase() }
    @Synchronized private fun table(context: Context, version: Int) =
        cache.getOrPut(version) { context.assets.open("country$version.bin").use { it.readBytes() } }

    fun warmUp(context: Context) {
        table(context, 4)
        table(context, 6)
    }

    fun lookup(context: Context, host: String, label: String): String? {
        // Numeric parser only. Do not send endpoint names to a resolver on screen load.
        val ip = runCatching { InetAddresses.parse(host) }.getOrNull()
        if (ip != null) {
            if (ip.isLoopbackAddress || ip.isSiteLocalAddress || ip.isLinkLocalAddress) return null
            return countryAt(table(context, if (ip.address.size == 4) 4 else 6), ip.address)
        }
        val suffix = host.substringAfterLast('.', "").uppercase().let { if (it == "UK") "GB" else it }
        if (suffix in codes && suffix !in setOf("IO","AI","ME","TV","CO","CC","TO","IS")) return suffix
        val words = ("$label " + host.substringBefore('.')).lowercase().split(Regex("[^a-z]+"))
        return words.firstNotNullOfOrNull { names[it] ?: it.uppercase().takeIf { c -> c in codes && c !in setOf("IN","IS","NO","TO","IT","ME","AT") } }
    }
}

internal fun Server.regionId() = voidlyRegion

@Composable
internal fun location(row: Server): String {
    val context = LocalContext.current
    val known = places[row.regionId()]
    if (known != null) return flag(known.first) + " " + known.second
    val code by produceState<String?>(null, row.id, row.secret.contentHashCode()) {
        value = withContext(Dispatchers.IO) {
            try {
                val host = (context.applicationContext as SmartApp).repository.read(row).host
                Countries.lookup(context, host, row.label)
            } catch (_: Exception) { null }
        }
    }
    val estimates by Countries.estimates.collectAsState()
    val detected = estimates[row.id + "/" + row.secret.contentHashCode()] ?: code
    val country = detected?.let { Locale.Builder().setRegion(it).build().getDisplayCountry(androidx.compose.ui.platform.LocalConfiguration.current.locales[0]) }
    return flag(detected) + " " + (country ?: context.getString(R.string.place_unknown))
}
