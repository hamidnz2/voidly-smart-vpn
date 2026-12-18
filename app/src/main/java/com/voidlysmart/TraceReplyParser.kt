package com.voidlysmart

import java.net.InetAddress

internal enum class TraceReplyKind(val nativeValue: Int) {
    HOP_LIMIT_EXCEEDED(0),
    DESTINATION_REACHED(1),
    TERMINAL_ERROR(2)
}

internal data class TraceReply(val address: InetAddress, val kind: TraceReplyKind) {
    val reached: Boolean get() = kind == TraceReplyKind.DESTINATION_REACHED
    val shouldStop: Boolean get() = kind != TraceReplyKind.HOP_LIMIT_EXCEEDED
    val terminalStatus: TraceStatus? get() = when (kind) {
        TraceReplyKind.HOP_LIMIT_EXCEEDED -> null
        TraceReplyKind.DESTINATION_REACHED -> TraceStatus.REACHED
        TraceReplyKind.TERMINAL_ERROR -> TraceStatus.UNCONFIRMED
    }
}

/** Decodes native kind, address-byte-count, and the actual ICMP responder address. */
internal object TraceReplyParser {
    fun decode(bytes: ByteArray): TraceReply {
        val expectedAddressLength = when (bytes.size) {
            IPV4_RESPONSE_SIZE -> IPV4_ADDRESS_LENGTH
            IPV6_RESPONSE_SIZE -> IPV6_ADDRESS_LENGTH
            else -> throw IllegalArgumentException("Invalid traceroute response size")
        }
        val kind = TraceReplyKind.entries.firstOrNull { it.nativeValue == bytes[0].toInt() }
            ?: throw IllegalArgumentException("Invalid traceroute response kind")
        if ((bytes[1].toInt() and 0xff) != expectedAddressLength) {
            throw IllegalArgumentException("Invalid traceroute response address length")
        }
        val address = InetAddress.getByAddress(bytes.copyOfRange(2, bytes.size))
        return TraceReply(address, kind)
    }

    private const val IPV4_ADDRESS_LENGTH = 4
    private const val IPV6_ADDRESS_LENGTH = 16
    private const val IPV4_RESPONSE_SIZE = IPV4_ADDRESS_LENGTH + 2
    private const val IPV6_RESPONSE_SIZE = IPV6_ADDRESS_LENGTH + 2
}
