package com.voidlysmart

import java.net.InetAddress

/**
 * When a traceroute may stop before max TTL.
 *
 * The native layer reports DESTINATION_REACHED only for an ICMP
 * port-unreachable from the target itself. Many endpoints/firewalls drop
 * the UDP probe or answer with another ICMP type, so the trace used to run
 * to hop 30 even after the destination had already answered. Any ICMP reply
 * whose responder is the target address proves the destination was reached.
 *
 * A long run of silent hops after the last reply also ends the trace as
 * UNCONFIRMED instead of always probing to hop 30; the limit is generous
 * so routes with a few filtered hops in the middle still complete.
 */
internal object TraceStopPolicy {
    const val MAX_CONSECUTIVE_SILENT_HOPS = 8

    /** True when [responder] is the trace target itself, in any notation. */
    fun isDestination(responder: String?, target: InetAddress?): Boolean {
        if (responder == null || target == null) return false
        val bytes = runCatching { InetAddress.getByName(responder).address }.getOrNull()
            ?: return false
        return bytes.contentEquals(target.address)
    }

    /** True after [MAX_CONSECUTIVE_SILENT_HOPS] silent hops following a reply. */
    fun silentRunExhausted(hops: List<TraceHop>): Boolean {
        var silent = 0
        var answered = false
        for (hop in hops) {
            if (hop.address != null) { answered = true; silent = 0 } else silent++
        }
        return answered && silent >= MAX_CONSECUTIVE_SILENT_HOPS
    }
}
