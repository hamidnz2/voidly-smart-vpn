package com.voidlysmart

/** Native UDP probes use IP_RECVERR/IPV6_RECVERR, not privileged raw sockets. */
internal object TraceNative {
    init { System.loadLibrary("voidlytrace") }

    @JvmStatic external fun openSocket(addressLength: Int, networkHandle: Long): Int
    @JvmStatic external fun sendProbe(fd: Int, address: ByteArray, scopeId: Int, ttl: Int, destinationPort: Int)
    @JvmStatic external fun awaitReply(fd: Int, address: ByteArray, destinationPort: Int, timeoutMs: Int): ByteArray?
    @JvmStatic external fun closeSocket(fd: Int)
}
