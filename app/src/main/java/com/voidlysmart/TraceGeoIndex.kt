package com.voidlysmart

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Reader for the Windows GeoIPv4.bin format. Locations are estimates. */
class TraceGeoIndex private constructor(private val data: ByteBuffer) {
    constructor(bytes: ByteArray) : this(ByteBuffer.wrap(bytes))
    private val boundary: Int
    private val positions: IntArray

    init {
        data.order(ByteOrder.LITTLE_ENDIAN)
        val end = data.limit() - 4
        require(end >= 12)
        boundary = data.getInt(end)
        require(boundary > 0 && boundary % 12 == 0 && boundary < end)
        var count = 1
        var p = boundary
        while (p < end) {
            require(p <= end - 5)
            count++
            p += 5 + (data.get(p + 4).toInt() and 255)
        }
        require(p == end)
        positions = IntArray(count)
        p = boundary
        positions[0] = p
        for (i in 1 until count) {
            positions[i] = p
            p += 5 + (data.get(p + 4).toInt() and 255)
        }
    }

    companion object {
        internal fun map(file: java.io.File) = file.inputStream().channel.use { channel ->
            TraceGeoIndex(channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, channel.size()))
        }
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
                    val name = ByteArray(data.get(p + 4).toInt() and 255)
                    data.duplicate().apply { position(p + 5); get(name) }
                    val city = name.decodeToString()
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
