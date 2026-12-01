package com.hyperboom.ui.overlay

/** Atomic, gesture-owned animation state. It is independent of the capture result.
 * An UP before the first composition remains pending; a completed/failed gesture
 * can never mount a fresh sphere on top of its panel. No clocks or background work.
 */
data class OrbAnimationState(
    val holdTick: Int = 0,
    val releaseTick: Int = 0,
    val releasedHoldTick: Int = 0,
    val completedReleaseTick: Int = 0,
    val holding: Boolean = false,
    val active: Boolean = false,
) {
    fun beginHold(): OrbAnimationState = if (holding && active) this else copy(
        holdTick = holdTick + 1,
        holding = true,
        active = true,
    )

    fun release(): OrbAnimationState = if (!holding || !active) this else copy(
        releaseTick = releaseTick + 1,
        releasedHoldTick = holdTick,
        holding = false,
    )

    /** This is an unconsumed CURRENT gesture's UP, not historical state. */
    val pendingReleaseTick: Int get() = if (
        active && !holding && releasedHoldTick == holdTick &&
        releaseTick > completedReleaseTick
    ) releaseTick else 0

    fun complete(tick: Int): OrbAnimationState = if (
        tick <= 0 || holding || !active || tick != releaseTick || releasedHoldTick != holdTick
    ) this else copy(completedReleaseTick = tick, active = false)

    /** Failure, dismissal and fallback expansion stop rendering, without inventing an UP. */
    fun stop(): OrbAnimationState = copy(holding = false, active = false)

    fun shouldMount(presentationReady: Boolean): Boolean = presentationReady && active && holdTick > 0
}
