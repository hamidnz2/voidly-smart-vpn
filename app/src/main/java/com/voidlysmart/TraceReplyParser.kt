package com.voidlysmart

import java.net.InetAddress

internal data class TraceReply(val address: InetAddress, val reached: Boolean)

/** Decodes the native response: reached flag, address byte count, then the responder address. */
internal object TraceReplyParser {
    fun decode(bytes: ByteArray): TraceReply {
        val expectedAddressLength = when (bytes.size) {
            IPV4_RESPONSE_SIZE -> IPV4_ADDRESS_LENGTH
            IPV6_RESPONSE_SIZE -> IPV6_ADDRESS_LENGTH
            else -> throw IllegalArgumentException("Invalid traceroute response size")
        }
        if (bytes[0].toInt() !in 0..1 || (bytes[1].toInt() and 0xff) != expectedAddressLength) {
            throw IllegalArgumentException("Invalid traceroute response header")
        }
        val address = InetAddress.getByAddress(bytes.copyOfRange(2, bytes.size))
        return TraceReply(address, bytes[0].toInt() == 1)
    }

    private const val IPV4_ADDRESS_LENGTH = 4
    private const val IPV6_ADDRESS_LENGTH = 16
    private const val IPV4_RESPONSE_SIZE = IPV4_ADDRESS_LENGTH + 2
    private const val IPV6_RESPONSE_SIZE = IPV6_ADDRESS_LENGTH + 2
}
