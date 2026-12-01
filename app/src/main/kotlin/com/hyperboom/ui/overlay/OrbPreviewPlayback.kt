package com.hyperboom.ui.overlay

import com.hyperboom.core.OrbPrefs

/**
 * Settings-only playback: idle keeps a full-size visible sphere.
 * Gesture physics and both ripple timelines are the same as the real overlay.
 */
internal class OrbPreviewPlayback(private var prefs: OrbPrefs.Orb) {
    private val spring = OrbSpring(prefs)
    val pressWave = WaveTimeline()
    val releaseWave = WaveTimeline()
    private var introElapsed = 0f
    private var releaseRequested = false

    var isPlaying = false
        private set
    var scale = 1f
        private set
    var alpha = 1f
        private set
    val phase: OrbSpring.Phase get() = spring.phase
    val releaseProgress: Float get() = spring.releaseProgress

    fun updatePrefs(next: OrbPrefs.Orb) {
        prefs = next
        spring.updatePrefs(next)
    }

    fun press() {
        introElapsed = 0f
        releaseRequested = false
        spring.startHold()
        pressWave.triggerPress(prefs)
        releaseWave.reset()
        scale = 0f
        alpha = 0f
        isPlaying = true
    }

    fun release() {
        if (isPlaying && spring.phase == OrbSpring.Phase.HOLDING) releaseRequested = true
    }

    fun step(dt: Float, bodyIsRound: Boolean = true) {
        if (!isPlaying) return
        val delta = dt.coerceIn(0f, 0.05f)
        introElapsed += delta
        if (releaseRequested && introElapsed >= 0.16f && bodyIsRound) {
            releaseRequested = false
            spring.startRelease()
            releaseWave.triggerRelease(prefs)
        }
        val animationDt = OrbPanelHandoff.animationDelta(delta, spring.phase)
        spring.step(animationDt)
        pressWave.step(animationDt, prefs)
        releaseWave.step(animationDt, prefs)
        scale = spring.scale
        alpha = spring.alpha()
        if (spring.isDone() && !pressWave.running() && !releaseWave.running()) {
            spring.finish()
            isPlaying = false
            // Return to the persistent parameter preview, not an empty black stage.
            scale = 1f
            alpha = 1f
        }
    }
}
