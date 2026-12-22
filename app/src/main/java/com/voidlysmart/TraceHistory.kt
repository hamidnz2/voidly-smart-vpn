package com.voidlysmart

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** One past trace run, persisted locally for the inline history list. */
internal data class TraceHistoryEntry(
    val atMillis: Long,
    val originCountry: String?,
    val originLatitude: Double?,
    val originLongitude: Double?,
    val destination: String,
    val measurement: TraceMeasurement
) {
    val answered: Int get() = measurement.hops.count { it.index > 0 && it.answered }
    val mapped: Int get() = measurement.hops.count { it.location != null }
}

internal fun historyEntry(
    atMillis: Long,
    origin: OriginRecord?,
    destination: String,
    measurement: TraceMeasurement
): TraceHistoryEntry = TraceHistoryEntry(
    atMillis, origin?.country, origin?.latitude, origin?.longitude,
    destination, measurement
)

internal fun encodeHistory(entries: List<TraceHistoryEntry>): String {
    val array = JSONArray()
    entries.take(TraceHistory.MAX).forEach { e ->
        val hops = JSONArray()
        e.measurement.hops.forEach { h ->
            hops.put(JSONObject().apply {
                put("i", h.index)
                h.address?.let { put("a", it) }
                h.rttMillis?.let { put("r", it) }
                h.location?.let {
                    put("c", it.city); put("la", it.latitude); put("lo", it.longitude)
                    put("precision", it.granularity.name)
                    put("quality", it.quality.name)
                }
            })
        }
        array.put(JSONObject().apply {
            put("at", e.atMillis)
            e.originCountry?.let { put("oc", it) }
            e.originLatitude?.let { put("ola", it) }
            e.originLongitude?.let { put("olo", it) }
            put("dest", e.destination)
            put("mode", e.measurement.mode.name)
            put("target", e.measurement.target)
            put("status", e.measurement.status.name)
            e.measurement.remoteMeasurementId?.let { put("remoteId", it) }
            e.measurement.remoteOrigin?.let { put("remoteCity", it) }
            e.measurement.remoteOriginAsn?.let { put("asn", it) }
            e.measurement.error?.let { put("error", it.name) }
            put("hops", hops)
        })
    }
    return array.toString()
}

internal fun decodeHistory(text: String?): List<TraceHistoryEntry> {
    if (text.isNullOrBlank()) return emptyList()
    return runCatching {
        val array = JSONArray(text)
        (0 until array.length()).mapNotNull { idx ->
            val o = array.optJSONObject(idx) ?: return@mapNotNull null
            val hopsJson = o.optJSONArray("hops") ?: JSONArray()
            val hops = (0 until hopsJson.length()).mapNotNull { hi ->
                val h = hopsJson.optJSONObject(hi) ?: return@mapNotNull null
                TraceHop(
                    index = h.optInt("i"),
                    address = h.optString("a").ifBlank { null },
                    rttMillis = if (h.has("r")) h.optDouble("r") else null,
                    location = if (h.has("la") && h.has("lo")) TraceLocation(
                        h.optString("c"), h.optDouble("la"), h.optDouble("lo"),
                        TraceLocationQuality.entries.find { it.name == h.optString("quality") }
                            ?: TraceLocationQuality.APPROXIMATE,
                        TraceLocationGranularity.entries.find { it.name == h.optString("precision") }
                            ?: TraceLocationGranularity.UNKNOWN
                    ) else null
                )
            }
            TraceHistoryEntry(
                atMillis = o.optLong("at"),
                originCountry = o.optString("oc").ifBlank { null },
                originLatitude = if (o.has("ola")) o.optDouble("ola") else null,
                originLongitude = if (o.has("olo")) o.optDouble("olo") else null,
                destination = o.optString("dest"),
                measurement = TraceMeasurement(
                    mode = runCatching {
                        TraceMode.valueOf(o.optString("mode"))
                    }.getOrDefault(TraceMode.DIRECT),
                    target = o.optString("target"),
                    remoteMeasurementId = o.optString("remoteId").ifBlank { null },
                    remoteOrigin = o.optString("remoteCity").ifBlank { null },
                    remoteOriginAsn = o.optInt("asn").takeIf { it > 0 },
                    hops = hops,
                    status = runCatching {
                        TraceStatus.valueOf(o.optString("status"))
                    }.getOrDefault(TraceStatus.FAILED),
                    error = runCatching {
                        TraceError.valueOf(o.optString("error"))
                    }.getOrNull()
                )
            )
        }
    }.getOrDefault(emptyList())
}

internal object TraceHistory {
    const val MAX = 30
    private const val PREFS = "trace_history"
    private const val KEY = "entries"

    fun load(context: Context): List<TraceHistoryEntry> = decodeHistory(
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
    )

    fun add(context: Context, entry: TraceHistoryEntry): List<TraceHistoryEntry> {
        val entries = (listOf(entry) + load(context)).take(MAX)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, encodeHistory(entries)).apply()
        return entries
    }
}
