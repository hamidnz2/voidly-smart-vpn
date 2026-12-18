package com.voidlysmart

/** Fail-closed policy for the sole permitted protect() exception: direct endpoint tracing. */
internal object TraceDirectBypassPolicy {
    fun canBypass(
        apiLevel: Int,
        ownerUid: Int?,
        appUid: Int,
        sessionConnected: Boolean,
        lockdownEnabled: Boolean?
    ): Boolean {
        if (apiLevel < 29 || !sessionConnected || lockdownEnabled != false) return false
        if (apiLevel >= 30 && ownerUid != appUid) return false
        return true
    }
}

/**
 * A VPN transport alone does not prove it belongs to this app. On API 30+, require Android's
 * positive owner UID; on API 24–29, require this app's live TunnelService and matching session.
 */
internal object TraceVpnOwnershipPolicy {
    fun canUseNetwork(
        apiLevel: Int,
        ownerUid: Int?,
        appUid: Int,
        serviceActive: Boolean,
        sessionConnected: Boolean,
        sessionEngine: TraceTunnelEngine?,
        selectedEngine: TraceTunnelEngine?
    ): Boolean {
        if (!serviceActive || !sessionConnected || selectedEngine == null ||
            sessionEngine != selectedEngine) return false
        return apiLevel < 30 || ownerUid == appUid
    }
}

/** Serializes socket protection and DIRECT probe sends with stop/revoke/teardown transitions. */
internal object TraceTunnelServicePolicy {
    fun canOperate(
        activeInstance: Boolean,
        stopping: Boolean,
        tearingDown: Boolean,
        stopFailed: Boolean
    ): Boolean = activeInstance && !stopping && !tearingDown && !stopFailed

    fun protectIfOperational(
        activeInstance: Boolean,
        stopping: Boolean,
        tearingDown: Boolean,
        stopFailed: Boolean,
        protect: () -> Boolean
    ): Boolean = canOperate(activeInstance, stopping, tearingDown, stopFailed) && protect()

    /** Run a single direct probe while lifecycle transitions are excluded by the shared lock. */
    fun runIfOperational(lock: Any, isOperational: () -> Boolean, send: () -> Unit): Boolean =
        synchronized(lock) {
            if (!isOperational()) false else {
                send()
                true
            }
        }
}

/** Orders asynchronous Network invalidation against the last validation and packet send. */
internal class TraceNetworkChangeGate {
    private val lock = Any()
    private var changed = false

    fun markChanged() = synchronized(lock) { changed = true }

    fun isChanged(): Boolean = synchronized(lock) { changed }

    fun runIfUnchanged(isValid: () -> Boolean, action: () -> Unit): Boolean =
        synchronized(lock) {
            if (changed || !isValid()) false else {
                action()
                true
            }
        }
}

/** Small close-once owner used by the engine's finally block and cancellation tests. */
internal class TraceSocketHandle(private val closeDescriptor: (Int) -> Unit) : AutoCloseable {
    private var descriptor = -1
    val fd: Int get() = descriptor

    fun attach(fd: Int) {
        check(descriptor < 0 && fd >= 0)
        descriptor = fd
    }

    override fun close() {
        val current = descriptor
        descriptor = -1
        if (current >= 0) closeDescriptor(current)
    }
}
