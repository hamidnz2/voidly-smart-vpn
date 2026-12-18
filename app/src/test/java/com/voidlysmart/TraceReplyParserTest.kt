package com.voidlysmart

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TraceReplyParserTest {
    @Test fun decodesIpv4IntermediateReply() {
        val address = InetAddress.getByName("192.0.2.1").address
        val reply = TraceReplyParser.decode(response(reached = false, address = address))

        assertTrue(reply.address is Inet4Address)
        assertArrayEquals(address, reply.address.address)
        assertFalse(reply.reached)
    }

    @Test fun decodesIpv4DestinationReplyAsReached() {
        val address = InetAddress.getByName("192.0.2.2").address
        val reply = TraceReplyParser.decode(response(reached = true, address = address))

        assertTrue(reply.address is Inet4Address)
        assertArrayEquals(address, reply.address.address)
        assertTrue(reply.reached)
    }

    @Test fun decodesIpv6IntermediateReply() {
        val address = InetAddress.getByName("2001:db8::1").address
        val reply = TraceReplyParser.decode(response(reached = false, address = address))

        assertTrue(reply.address is Inet6Address)
        assertArrayEquals(address, reply.address.address)
        assertFalse(reply.reached)
    }

    @Test fun decodesIpv6DestinationReplyAsReached() {
        val address = InetAddress.getByName("2001:db8::2").address
        val reply = TraceReplyParser.decode(response(reached = true, address = address))

        assertTrue(reply.address is Inet6Address)
        assertArrayEquals(address, reply.address.address)
        assertTrue(reply.reached)
    }

    @Test fun rejectsOldIpv6FamilyMarkerInsteadOfAddressLength() {
        val address = InetAddress.getByName("2001:db8::1").address
        val malformed = response(reached = false, address = address, headerLength = 6)

        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            TraceReplyParser.decode(malformed)
        }
    }

    private fun response(reached: Boolean, address: ByteArray, headerLength: Int = address.size): ByteArray =
        byteArrayOf(if (reached) 1 else 0, headerLength.toByte()) + address
}
