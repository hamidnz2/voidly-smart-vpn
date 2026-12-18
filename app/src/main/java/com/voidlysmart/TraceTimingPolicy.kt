package com.voidlysmart

/** Pure request bounds and inter-probe pacing shared by the Android engine and regression tests. */
internal object TraceRequestPolicy {
    const val MAX_HOPS = 30
    const val DEFAULT_TIMEOUT_PER_HOP_MILLIS = 1_100

    fun isValid(maxHops: Int, timeoutPerHopMillis: Int): Boolean =
        maxHops in 1..MAX_HOPS && timeoutPerHopMillis in 100..5_000
}

internal object TraceTimingPolicy {
    const val WINDOWS_MIN_PROBE_SPACING_MILLIS = 260L
    private const val WINDOWS_MIN_DELAY_MILLIS = 10L

    /** Windows waits max(10 ms, 260 ms - elapsed probe time) before the next TTL. */
    fun delayBeforeNextProbe(elapsedProbeMillis: Long): Long = maxOf(
        WINDOWS_MIN_DELAY_MILLIS,
        WINDOWS_MIN_PROBE_SPACING_MILLIS - elapsedProbeMillis.coerceAtLeast(0L)
    )
}
