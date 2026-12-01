package com.hyperboom.ui.overlay

/** No timers or extra callbacks. Read current hold state, never an effect's stale captured value. */
internal object OrbFrameLifetime {
    fun shouldContinue(holding: Boolean, alive: Boolean, pressWave: Boolean, releaseWave: Boolean): Boolean =
        holding || alive || pressWave || releaseWave
}
