package com.hyperboom.capture

/** Only observed, native-dependent failed presses can request a bounded soft repair. No timers. */
internal class PortalRecoveryPolicy {
    companion object {
        const val MISS_THRESHOLD = 2
        const val COOLDOWN_MS = 45_000L
        const val MAX_REFRESHES_WITHOUT_NATIVE = 2
        const val REQUEST_MAX_AGE_MS = 3_000L

        fun authorized(senderUid: Int, expectedUid: Int, source: String?, producedAt: Long, now: Long): Boolean =
            expectedUid >= 0 && senderUid == expectedUid && PortalRoutingPolicy.supports(source) &&
                producedAt > 0L && now - producedAt in 0L..REQUEST_MAX_AGE_MS
    }

    private data class State(var lastRun: Long = -1L, var misses: Int = 0,
        var refreshedAt: Long = 0L, var refreshes: Int = 0)
    private val states = mutableMapOf<String, State>() // at most the two explicitly supported apps

    @Synchronized
    fun observe(packageName: String?, run: Long, now: Long, nativeReceived: Boolean,
        rootReadable: Boolean, confirmedImage: Boolean, reason: String?): Boolean {
        if (!PortalRoutingPolicy.supports(packageName) || now <= 0L) return false
        val state = states.getOrPut(packageName!!) { State() }
        if (run <= state.lastRun) return false
        state.lastRun = run
        if (nativeReceived) {
            state.misses = 0
            state.refreshes = 0
            return false
        }
        if (rootReadable || confirmedImage || reason != "no_text") {
            state.misses = 0
            return false
        }
        state.misses++
        if (state.misses < MISS_THRESHOLD || state.refreshes >= MAX_REFRESHES_WITHOUT_NATIVE) return false
        if (state.refreshedAt > 0L && now - state.refreshedAt < COOLDOWN_MS) return false
        state.misses = 0
        state.refreshedAt = now
        state.refreshes++
        return true
    }
}
