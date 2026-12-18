package com.voidlysmart

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.UnknownHostException

/** Remote measurements are public and must be explicitly approved by the user. */
class RemoteTraceroute {
    suspend fun measure(city: String, target: String, publicConsent: Boolean): TraceMeasurement =
        withContext(Dispatchers.IO) {
            val startedAt = SystemClock.elapsedRealtime()
            fun log(
                event: TraceDiagnosticEvent,
                status: TraceStatus? = null,
                error: TraceError? = null,
                hops: List<TraceHop> = emptyList()
            ) {
                TraceDiagnostics.log(event, TraceMode.REMOTE, status, error, hops,
                    (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L))
            }
            log(TraceDiagnosticEvent.REMOTE_START, status = TraceStatus.RUNNING)
            try {
                require(publicConsent) { "Public measurement requires consent" }
                require(city.matches(Regex("[\\p{L} .'-]{2,64}")))
                require(isPublicIpv4(target)) { "Public IPv4 required" }
                val measurement = withTimeout(80_000L) {
                    val location = JSONObject().put("city", city)
                    if (city.equals("Tehran", true)) location.put("country", "IR")
                    val request = JSONObject().put("type", "traceroute").put("target", target)
                        .put("locations", JSONArray().put(location)).put("limit", 1)
                        .put("measurementOptions", JSONObject().put("protocol", "ICMP"))
                    val id = exchange("", request).getString("id")
                    require(id.matches(Regex("[A-Za-z0-9_-]{8,64}")))
                    log(TraceDiagnosticEvent.REMOTE_SUBMITTED, status = TraceStatus.RUNNING)
                    var record = exchange("/" + id)
                    while (record.optString("status") == "in-progress") {
                        delay(1800)
                        record = exchange("/" + id)
                    }
                    check(record.optString("status") == "finished")
                    check(record.optString("type") == "traceroute" && record.optString("target") == target)
                    log(TraceDiagnosticEvent.REMOTE_PROVIDER_FINISHED, status = TraceStatus.RUNNING)
                    val entry = record.getJSONArray("results").getJSONObject(0)
                    val probe = entry.getJSONObject("probe")
                    val actual = probe.getString("city")
                    check(actual.equals(city, true)) { "No matching probe city" }
                    val result = entry.getJSONObject("result")
                    check(result.optString("status") == "finished")
                    val rows = mutableListOf(TraceHop(0, null, null,
                        TraceLocation(actual, probe.getDouble("latitude"), probe.getDouble("longitude"))))
                    val hops = result.getJSONArray("hops")
                    for (i in 0 until minOf(hops.length(), 40)) {
                        val hop = hops.getJSONObject(i)
                        val address = hop.optString("resolvedAddress")
                            .takeIf { it.isNotBlank() && it != "*" && it != "null" }
                        val timings = hop.optJSONArray("timings") ?: JSONArray()
                        val values = (0 until timings.length()).mapNotNull {
                            timings.optJSONObject(it)?.optDouble("rtt")?.takeIf { value ->
                                value.isFinite() && value >= 0
                            }
                        }
                        rows.add(TraceHop(i + 1, address,
                            values.takeIf { it.isNotEmpty() }?.average()))
                    }
                    TraceMeasurement(TraceMode.REMOTE, target, rows,
                        if (rows.any { it.address == target }) TraceStatus.REACHED else TraceStatus.UNCONFIRMED,
                        actual)
                }
                TraceDiagnostics.log(TraceDiagnosticEvent.REMOTE_RESULT, measurement,
                    (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L))
                measurement
            } catch (timeout: TimeoutCancellationException) {
                log(TraceDiagnosticEvent.REMOTE_TIMEOUT, TraceStatus.FAILED, TraceError.TIMEOUT)
                throw timeout
            } catch (cancelled: CancellationException) {
                log(TraceDiagnosticEvent.REMOTE_CANCELLED, TraceStatus.CANCELLED)
                throw cancelled
            } catch (failure: Exception) {
                val error = when (failure) {
                    is IllegalArgumentException -> TraceError.INVALID_OPTIONS
                    is UnknownHostException -> TraceError.DNS_FAILURE
                    is IOException -> TraceError.NETWORK_ERROR
                    else -> TraceError.NETWORK_ERROR
                }
                log(TraceDiagnosticEvent.REMOTE_FAILED, TraceStatus.FAILED, error)
                throw failure
            }
        }

    private fun exchange(path: String, payload: JSONObject? = null): JSONObject {
        val connection = URL("https://api.globalping.io/v1/measurements" + path)
            .openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.setRequestProperty("User-Agent", "Voidly-Android")
            connection.setRequestProperty("Accept", "application/json")
            if (payload != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            }
            check(connection.responseCode in 200..299) { "Globalping HTTP " + connection.responseCode }
            val bytes = connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    check(output.size() + count <= 8 * 1024 * 1024)
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            return JSONObject(String(bytes, Charsets.UTF_8))
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        internal fun isPublicIpv4(value: String): Boolean {
            val parts = value.split('.')
            if (parts.size != 4) return false
            val octets = parts.map { it.toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 } || octets.joinToString(".") != value) return false
            val (a, b, c) = octets
            return a in 1..223 && a != 10 && a != 127 &&
                !(a == 100 && b in 64..127) && !(a == 169 && b == 254) &&
                !(a == 172 && b in 16..31) && !(a == 192 && (b == 168 || b == 0 || b == 88 && c == 99)) &&
                !(a == 198 && (b in 18..19 || b == 51 && c == 100)) &&
                !(a == 203 && b == 0 && c == 113)
        }
    }
}
