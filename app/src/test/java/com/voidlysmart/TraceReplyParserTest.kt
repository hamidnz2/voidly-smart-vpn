package com.voidlysmart

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TraceReplyParserTest {
    @Test fun decodesIpv4TtlExceededReply() {
        val address = InetAddress.getByName("192.0.2.1").address
        val reply = TraceReplyParser.decode(response(TraceReplyKind.HOP_LIMIT_EXCEEDED, address))

        assertTrue(reply.address is Inet4Address)
        assertArrayEquals(address, reply.address.address)
        assertEquals(TraceReplyKind.HOP_LIMIT_EXCEEDED, reply.kind)
        assertFalse(reply.shouldStop)
    }

    @Test fun decodesIpv4DestinationReplyAsReached() {
        val address = InetAddress.getByName("192.0.2.2").address
        val reply = TraceReplyParser.decode(response(TraceReplyKind.DESTINATION_REACHED, address))

        assertTrue(reply.address is Inet4Address)
        assertArrayEquals(address, reply.address.address)
        assertTrue(reply.reached)
        assertTrue(reply.shouldStop)
    }

    @Test fun decodesIpv4TerminalIcmpError() {
        val address = InetAddress.getByName("192.0.2.3").address
        val reply = TraceReplyParser.decode(response(TraceReplyKind.TERMINAL_ERROR, address))

        assertEquals(TraceReplyKind.TERMINAL_ERROR, reply.kind)
        assertTrue(reply.shouldStop)
        assertFalse(reply.reached)
        assertEquals(TraceStatus.UNCONFIRMED, reply.terminalStatus)
    }

    @Test fun decodesIpv6TtlExceededReply() {
        val address = InetAddress.getByName("2001:db8::1").address
        val reply = TraceReplyParser.decode(response(TraceReplyKind.HOP_LIMIT_EXCEEDED, address))

        assertTrue(reply.address is Inet6Address)
        assertArrayEquals(address, reply.address.address)
        assertEquals(TraceReplyKind.HOP_LIMIT_EXCEEDED, reply.kind)
        assertFalse(reply.shouldStop)
    }

    @Test fun decodesIpv6DestinationReplyAsReached() {
        val address = InetAddress.getByName("2001:db8::2").address
        val reply = TraceReplyParser.decode(response(TraceReplyKind.DESTINATION_REACHED, address))

        assertTrue(reply.address is Inet6Address)
        assertArrayEquals(address, reply.address.address)
        assertTrue(reply.reached)
        assertTrue(reply.shouldStop)
    }

    @Test fun decodesIpv6TerminalIcmpError() {
        val address = InetAddress.getByName("2001:db8::3").address
        val reply = TraceReplyParser.decode(response(TraceReplyKind.TERMINAL_ERROR, address))

        assertEquals(TraceReplyKind.TERMINAL_ERROR, reply.kind)
        assertTrue(reply.shouldStop)
        assertFalse(reply.reached)
        assertEquals(TraceStatus.UNCONFIRMED, reply.terminalStatus)
    }

    @Test fun rejectsOldIpv6FamilyMarkerInsteadOfAddressLength() {
        val address = InetAddress.getByName("2001:db8::1").address
        val malformed = response(TraceReplyKind.HOP_LIMIT_EXCEEDED, address, headerLength = 6)

        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            TraceReplyParser.decode(malformed)
        }
    }

    @Test fun rejectsUnknownNativeReplyKind() {
        val address = InetAddress.getByName("192.0.2.1").address
        val malformed = byteArrayOf(3, address.size.toByte()) + address

        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            TraceReplyParser.decode(malformed)
        }
    }

    private fun response(
        kind: TraceReplyKind,
        address: ByteArray,
        headerLength: Int = address.size
    ): ByteArray = byteArrayOf(kind.nativeValue.toByte(), headerLength.toByte()) + address
}
