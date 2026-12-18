package com.voidlysmart

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.UnknownHostException
import java.time.OffsetDateTime

internal interface RemoteTracerouteTransport {
    fun create(payload: JSONObject): JSONObject
    fun get(id: String): JSONObject
}

internal class HttpRemoteTracerouteTransport : RemoteTracerouteTransport {
    override fun create(payload: JSONObject): JSONObject = exchange("", payload)

    override fun get(id: String): JSONObject = exchange("/$id")

    private fun exchange(path: String, payload: JSONObject? = null): JSONObject {
        val connection = URL(API_BASE + path).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = HTTP_TIMEOUT_MILLIS
            connection.readTimeout = HTTP_TIMEOUT_MILLIS
            connection.setRequestProperty("User-Agent", "Voidly-Android")
            connection.setRequestProperty("Accept", "application/json")
            if (payload == null) {
                connection.requestMethod = "GET"
            } else {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            }
            if (connection.responseCode !in 200..299) throw IOException("Remote service unavailable")
            val bytes = connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8_192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_RESPONSE_BYTES)
                        throw IOException("Remote response too large")
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            return JSONObject(String(bytes, Charsets.UTF_8))
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val API_BASE = "https://api.globalping.io/v1/measurements"
        const val HTTP_TIMEOUT_MILLIS = 10_000
        const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024
    }
}

/** Remote measurements are public and must be explicitly approved for new probes. */
class RemoteTraceroute internal constructor(
    private val transport: RemoteTracerouteTransport,
    private val playbackDelayMillis: Long,
    private val elapsedRealtimeMillis: () -> Long = { SystemClock.elapsedRealtime() },
    private val diagnosticLogger: (
        TraceDiagnosticEvent,
        TraceMode,
        TraceStatus?,
        TraceError?,
        List<TraceHop>,
        Long
    ) -> Unit = { event, mode, status, error, hops, durationMillis ->
        TraceDiagnostics.log(event, mode, status, error, hops, durationMillis)
    }
) {
    constructor() : this(HttpRemoteTracerouteTransport(), DEFAULT_PLAYBACK_DELAY_MILLIS)

    /** Compatibility terminal-result API. Prefer [trace] when the caller can collect progress. */
    suspend fun measure(city: String, target: String, publicConsent: Boolean): TraceMeasurement =
        trace(city, target, publicConsent).last()

    /** Starts a new public probe only when the caller supplies explicit consent. */
    fun trace(city: String, target: String, publicConsent: Boolean): Flow<TraceMeasurement> =
        resultFlow(city, target, publicConsent, replayInput = null)

    /** Replays a prior public measurement with GET only; accepts an ID or `#ID`. */
    fun replay(measurementId: String): Flow<TraceMeasurement> =
        resultFlow(city = "", target = "", publicConsent = false, replayInput = measurementId)

    private fun resultFlow(
        city: String,
        target: String,
        publicConsent: Boolean,
        replayInput: String?
    ): Flow<TraceMeasurement> = flow {
        val startedAt = elapsedRealtimeMillis()
        var diagnosticHops = emptyList<TraceHop>()
        fun log(
            event: TraceDiagnosticEvent,
            status: TraceStatus? = null,
            error: TraceError? = null,
            hops: List<TraceHop> = diagnosticHops
        ) {
            diagnosticLogger(
                event,
                TraceMode.REMOTE,
                status,
                error,
                hops,
                (elapsedRealtimeMillis() - startedAt).coerceAtLeast(0L)
            )
        }

        val initialTarget = if (replayInput == null) target else ""
        emit(TraceMeasurement(TraceMode.REMOTE, initialTarget, status = TraceStatus.RUNNING))
        log(TraceDiagnosticEvent.REMOTE_START, status = TraceStatus.RUNNING)

        val prepared = try {
            withTimeout(REMOTE_TIMEOUT_MILLIS) {
                prepare(city, target, publicConsent, replayInput) {
                    log(TraceDiagnosticEvent.REMOTE_SUBMITTED, status = TraceStatus.RUNNING)
                }.also {
                    log(TraceDiagnosticEvent.REMOTE_PROVIDER_FINISHED, status = TraceStatus.RUNNING)
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            val failed = failedMeasurement(initialTarget, replayInput, TraceError.TIMEOUT)
            emit(failed)
            log(TraceDiagnosticEvent.REMOTE_TIMEOUT, TraceStatus.FAILED, TraceError.TIMEOUT)
            return@flow
        } catch (cancelled: CancellationException) {
            log(TraceDiagnosticEvent.REMOTE_CANCELLED, TraceStatus.CANCELLED)
            throw cancelled
        } catch (failure: Exception) {
            val error = remoteError(failure)
            val failed = failedMeasurement(initialTarget, replayInput, error)
            emit(failed)
            log(TraceDiagnosticEvent.REMOTE_FAILED, TraceStatus.FAILED, error)
            return@flow
        }

        val rows = mutableListOf(prepared.origin)
        fun snapshot(status: TraceStatus, hops: List<TraceHop>) = TraceMeasurement(
            mode = TraceMode.REMOTE,
            target = prepared.target,
            hops = hops.toList(),
            status = status,
            remoteOrigin = prepared.originCity,
            remoteOriginAsn = prepared.originAsn,
            remoteMeasurementId = prepared.measurementId
        )

        try {
            diagnosticHops = rows.toList()
            emit(snapshot(TraceStatus.RUNNING, rows))
            for (hop in prepared.hops) {
                if (playbackDelayMillis > 0L) delay(playbackDelayMillis)
                rows += hop
                diagnosticHops = rows.toList()
                emit(snapshot(TraceStatus.RUNNING, rows))
            }
            val result = snapshot(prepared.status, rows)
            emit(result)
            log(TraceDiagnosticEvent.REMOTE_RESULT, result.status, result.error, result.hops)
        } catch (cancelled: CancellationException) {
            log(TraceDiagnosticEvent.REMOTE_CANCELLED, TraceStatus.CANCELLED, hops = diagnosticHops)
            throw cancelled
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun prepare(
        city: String,
        target: String,
        publicConsent: Boolean,
        replayInput: String?,
        onCreated: () -> Unit
    ): PreparedRemoteTrace {
        val replayId = replayInput?.let(::normalizeReplayId)
        if (replayInput != null && replayId == null) throw RemoteTraceFailure(TraceError.INVALID_TARGET)

        var expectedTarget: String? = null
        var expectedCity: String? = null
        val id = if (replayId != null) {
            replayId
        } else {
            if (!publicConsent) throw RemoteTraceFailure(TraceError.INVALID_OPTIONS)
            if (!city.matches(CITY_PATTERN)) throw RemoteTraceFailure(TraceError.INVALID_OPTIONS)
            if (!isPublicIpv4(target)) throw RemoteTraceFailure(TraceError.INVALID_TARGET)
            expectedTarget = target
            expectedCity = city
            val location = JSONObject().put("city", city)
            if (city.equals("Tehran", ignoreCase = true)) location.put("country", "IR")
            val payload = JSONObject()
                .put("type", "traceroute")
                .put("target", target)
                .put("locations", JSONArray().put(location))
                .put("limit", 1)
                .put("measurementOptions", JSONObject().put("protocol", "ICMP"))
            val created = transport.create(payload)
            val createdId = created.stringOrNull("id")
                ?.takeIf(ID_PATTERN::matches)
                ?: throw RemoteTraceFailure(TraceError.NETWORK_ERROR)
            onCreated()
            createdId
        }

        var record: JSONObject
        while (true) {
            record = transport.get(id)
            if (record.stringOrNull("type") != "traceroute")
                throw RemoteTraceFailure(TraceError.NETWORK_ERROR)
            if (record.has("id") && record.stringOrNull("id") != id)
                throw RemoteTraceFailure(TraceError.NETWORK_ERROR)
            when (record.stringOrNull("status")) {
                "finished" -> break
                "in-progress" -> delay(POLL_INTERVAL_MILLIS)
                else -> throw RemoteTraceFailure(TraceError.NETWORK_ERROR)
            }
        }

        val recordTarget = record.stringOrNull("target")
            ?.takeIf(::isPublicIpv4)
            ?: throw RemoteTraceFailure(TraceError.INVALID_TARGET)
        if (expectedTarget != null && recordTarget != expectedTarget)
            throw RemoteTraceFailure(TraceError.INVALID_TARGET)

        val createdAt = record.stringOrNull("createdAt")
            ?.let(::parseEpochMillis)
            ?: throw RemoteTraceFailure(TraceError.NETWORK_ERROR)
        val results = record.optJSONArray("results")
            ?: throw RemoteTraceFailure(TraceError.NETWORK_ERROR)
        if (results.length() < 1) throw RemoteTraceFailure(TraceError.NETWORK_ERROR)
        val entry = results.optJSONObject(0) ?: throw RemoteTraceFailure(TraceError.NETWORK_ERROR)
        val probe = entry.optJSONObject("probe") ?: throw RemoteTraceFailure(TraceError.NETWORK_ERROR)
        val originCity = probe.stringOrNull("city")
            ?.takeIf { it.length in 2..64 }
            ?: throw RemoteTraceFailure(TraceError.NETWORK_ERROR)
        if (expectedCity != null && !originCity.equals(expectedCity, ignoreCase = true))
            throw RemoteTraceFailure(TraceError.NETWORK_ERROR)
        val latitude = probe.finiteNumber("latitude")
            ?: throw RemoteTraceFailure(TraceError.NETWORK_ERROR)
        val longitude = probe.finiteNumber("longitude")
            ?: throw RemoteTraceFailure(TraceError.NETWORK_ERROR)
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0)
            throw RemoteTraceFailure(TraceError.NETWORK_ERROR)
        val originAsn = probe.positiveInt("asn")
            ?: throw RemoteTraceFailure(TraceError.NETWORK_ERROR)
        val result = entry.optJSONObject("result") ?: throw RemoteTraceFailure(TraceError.NETWORK_ERROR)
        if (result.stringOrNull("status") != "finished")
            throw RemoteTraceFailure(TraceError.NETWORK_ERROR)
        val rawHops = result.optJSONArray("hops") ?: throw RemoteTraceFailure(TraceError.NETWORK_ERROR)
        if (rawHops.length() > MAX_REMOTE_HOPS) throw RemoteTraceFailure(TraceError.NETWORK_ERROR)
        val originLocation = TraceLocation(
            originCity,
            latitude,
            longitude,
            TraceLocationQuality.REPORTED,
            TraceLocationGranularity.PROBE
        )
        val origin = TraceHop(
            index = 0,
            address = null,
            rttMillis = null,
            location = originLocation,
            observedAtEpochMillis = createdAt
        )
        val hops = ArrayList<TraceHop>(minOf(rawHops.length(), MAX_REMOTE_HOPS))
        for (index in 0 until minOf(rawHops.length(), MAX_REMOTE_HOPS)) {
            val rawHop = rawHops.optJSONObject(index)
                ?: throw RemoteTraceFailure(TraceError.NETWORK_ERROR)
            val address = rawHop.stringOrNull("resolvedAddress")
                ?.takeIf(::isIpv4Literal)
            if (address == null) {
                hops += TraceHop(
                    index = index + 1,
                    address = null,
                    rttMillis = null,
                    observedAtEpochMillis = createdAt
                )
                continue
            }
            val hostname = rawHop.stringOrNull("resolvedHostname")
            val timings = rawHop.optJSONArray("timings") ?: JSONArray()
            val values = (0 until timings.length()).mapNotNull { timingIndex ->
                val sample = timings.optJSONObject(timingIndex)?.finiteNumber("rtt")
                sample?.takeIf { it >= 0.0 }
            }
            val minimumRtt = values.minOrNull()
            val averageRtt = values.takeIf { it.isNotEmpty() }?.average()
            val location = TraceGeoPlausibility.remoteHopLocation(
                address = address,
                resolvedHostname = hostname,
                cityGeoIp = null,
                probe = originLocation,
                minimumRttMillis = minimumRtt
            )
            hops += TraceHop(
                index = index + 1,
                address = address,
                rttMillis = averageRtt,
                location = location,
                observedAtEpochMillis = createdAt,
                minimumRttMillis = minimumRtt,
                resolvedHostname = hostname
            )
        }
        val reached = hops.any { it.address == recordTarget }
        return PreparedRemoteTrace(
            measurementId = id,
            target = recordTarget,
            originCity = originCity,
            originAsn = originAsn,
            origin = origin,
            hops = hops,
            status = if (reached) TraceStatus.REACHED else TraceStatus.UNCONFIRMED
        )
    }

    private fun failedMeasurement(target: String, replayInput: String?, error: TraceError) =
        TraceMeasurement(
            mode = TraceMode.REMOTE,
            target = target,
            status = TraceStatus.FAILED,
            error = error,
            remoteMeasurementId = replayInput?.let(::normalizeReplayId)
        )

    private fun remoteError(failure: Exception): TraceError = when (failure) {
        is RemoteTraceFailure -> failure.error
        is UnknownHostException -> TraceError.DNS_FAILURE
        is IOException -> TraceError.NETWORK_ERROR
        else -> TraceError.NETWORK_ERROR
    }

    private fun normalizeReplayId(value: String): String? {
        val id = value.removePrefix("#")
        return id.takeIf(ID_PATTERN::matches)
    }

    private fun parseEpochMillis(value: String): Long? = try {
        OffsetDateTime.parse(value).toInstant().toEpochMilli()
    } catch (_: Exception) {
        null
    }

    private data class PreparedRemoteTrace(
        val measurementId: String,
        val target: String,
        val originCity: String,
        val originAsn: Int,
        val origin: TraceHop,
        val hops: List<TraceHop>,
        val status: TraceStatus
    )

    private class RemoteTraceFailure(val error: TraceError) : Exception()

    companion object {
        private const val REMOTE_TIMEOUT_MILLIS = 80_000L
        private const val POLL_INTERVAL_MILLIS = 1_800L
        private const val DEFAULT_PLAYBACK_DELAY_MILLIS = 180L
        private const val MAX_REMOTE_HOPS = 40
        private val CITY_PATTERN = Regex("[\\p{L} .'-]{2,64}")
        private val ID_PATTERN = Regex("[A-Za-z0-9_-]{8,64}")

        internal fun isIpv4Literal(value: String): Boolean {
            val parts = value.split('.')
            if (parts.size != 4) return false
            val octets = parts.map { it.toIntOrNull() ?: return false }
            return octets.all { it in 0..255 } && octets.joinToString(".") == value
        }

        internal fun isPublicIpv4(value: String): Boolean {
            if (!isIpv4Literal(value)) return false
            val octets = value.split('.').map(String::toInt)
            val (a, b, c) = octets
            return a in 1..223 && a != 10 && a != 127 &&
                !(a == 100 && b in 64..127) && !(a == 169 && b == 254) &&
                !(a == 172 && b in 16..31) && !(a == 192 && (b == 168 || b == 0 || b == 88 && c == 99)) &&
                !(a == 198 && (b in 18..19 || b == 51 && c == 100)) &&
                !(a == 203 && b == 0 && c == 113)
        }
    }
}

private fun JSONObject.stringOrNull(key: String): String? =
    (opt(key) as? String)?.takeIf { it.isNotBlank() && it != "null" && it != "*" }

private fun JSONObject.finiteNumber(key: String): Double? =
    (opt(key) as? Number)?.toDouble()?.takeIf(Double::isFinite)

private fun JSONObject.positiveInt(key: String): Int? {
    val value = finiteNumber(key) ?: return null
    if (value < 1.0 || value > Int.MAX_VALUE || value % 1.0 != 0.0) return null
    return value.toInt()
}
