package com.voidlysmart

import org.json.JSONObject
import java.net.URL
import java.time.Instant
import javax.net.ssl.HttpsURLConnection

fun fetchHttps(url: String): String {
    val telegram = TelegramFeed.url(url) == url
    val deadline = System.nanoTime() + 18_000_000_000L
    val connection = URL(sourceUrl(url)).openConnection() as HttpsURLConnection
    return try {
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = 8_000
        connection.readTimeout = if (telegram) 6_000 else 12_000
        connection.setRequestProperty("Accept", if (telegram) "text/html" else "text/plain, application/json, application/octet-stream")
        require(connection.responseCode == 200 && connection.contentLengthLong <= MAX_BODY)
        val stream = connection.inputStream
        val bytes = if (telegram) stream.use {
            val result = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                require(System.nanoTime() - deadline < 0)
                val count = it.read(buffer)
                if (count < 0) break
                require(count > 0 && result.size() + count <= MAX_BODY)
                result.write(buffer, 0, count)
            }
            result.toByteArray()
        } else stream.bounded()
        bytes.decodeToString(throwOnInvalidSequence = true)
    } finally { connection.disconnect() }
}

data class Observation(val cities: List<String>, val expiresAt: Long, val ids: List<String> = emptyList()) {
    fun cityFor(id: String) = cities.getOrNull(ids.indexOf(id))
}
fun availability(raw: String, now: Long): Observation {
    val obj = JSONObject(raw)
    require(obj.getString("schema") == "voidly-vpn-availability/v1" &&
        obj.getString("scope") == "node-control-health")
    val time = Instant.parse(obj.getString("observed_at")).toEpochMilli()
    val ttl = obj.getLong("fresh_for_seconds").also { require(it in 1..300) }
    val expires = time + ttl * 1000
    require(now in time - 2000 until expires)
    val rows = obj.getJSONArray("regions")
    val available = (0 until rows.length()).map { rows.getJSONObject(it) }
        .filter { it.getString("status") == "available" }
    return Observation(available.map { it.getString("city").take(50) }, expires,
        available.map { it.optString("id") })
}
