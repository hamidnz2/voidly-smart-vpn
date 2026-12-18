package com.voidlysmart

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Reader for the Windows GeoIPv4.bin format. Locations are estimates. */
class TraceGeoIndex(private val bytes: ByteArray) {
    private val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private val boundary: Int
    private val positions: List<Int>
    init {
        require(bytes.size >= 16)
        boundary = data.getInt(bytes.size - 4)
        require(boundary > 0 && boundary % 12 == 0 && boundary < bytes.size - 4)
        val offsets = mutableListOf(boundary)
        var p = boundary
        while (p < bytes.size - 4) {
            require(p <= bytes.size - 9)
            offsets.add(p)
            p += 5 + (bytes[p + 4].toInt() and 255)
        }
        require(p == bytes.size - 4)
        positions = offsets
    }

    fun find(address: String): TraceLocation? {
        if (!RemoteTraceroute.isPublicIpv4(address)) return null
        val key = address.split('.').fold(0L) { acc, s -> (acc shl 8) or s.toLong() }
        var low = 0
        var high = boundary / 12 - 1
        while (low <= high) {
            val mid = low + (high - low) / 2
            val offset = mid * 12
            val start = data.getInt(offset).toLong() and 0xffffffffL
            val end = data.getInt(offset + 4).toLong() and 0xffffffffL
            when {
                key < start -> high = mid - 1
                key > end -> low = mid + 1
                else -> {
                    val p = positions.getOrNull(data.getInt(offset + 8)) ?: return null
                    val lat = data.getShort(p) / 100.0
                    val lon = data.getShort(p + 2) / 100.0
                    if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
                    val city = String(bytes, p + 5, bytes[p + 4].toInt() and 255, Charsets.UTF_8)
                    return TraceLocation(
                        city,
                        lat,
                        lon,
                        TraceLocationQuality.APPROXIMATE,
                        TraceLocationGranularity.CITY
                    )
                }
            }
        }
        return null
    }
}
