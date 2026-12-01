package com.hyperboom.ui.overlay

/** A short overlap, after round-back, so both the sphere exit and panel entrance remain visible. */
internal object OrbPanelHandoff {
    const val RELEASE_SPEED = 1.6f
    const val PANEL_START_PROGRESS = 0.78f

    fun animationDelta(dt: Float, phase: OrbSpring.Phase): Float =
        dt.coerceIn(0f, 0.05f) * if (phase == OrbSpring.Phase.RELEASING) RELEASE_SPEED else 1f

    fun shouldReveal(phase: OrbSpring.Phase, progress: Float): Boolean =
        phase == OrbSpring.Phase.RELEASING && progress >= PANEL_START_PROGRESS
}
