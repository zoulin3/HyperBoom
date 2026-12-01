package com.hyperboom.ui.overlay

import com.hyperboom.core.OrbPrefs
import org.junit.Assert.*
import org.junit.Test

/** JVM timeline checks; these do not substitute for observing the actual Compose/AGSL preview. */
class OrbReleasePreviewTest {
    private val prefs = OrbPrefs.DEFAULT

    @Test fun idlePreviewIsVisibleWithoutTouch() {
        val p = OrbPreviewPlayback(prefs)
        p.step(0.016f)
        assertFalse(p.isPlaying)
        assertEquals(1f, p.scale, 0f)
        assertEquals(1f, p.alpha, 0f)
    }

    @Test fun releaseRippleDefaultsToFortyPercent() {
        val press = WaveTimeline().also { it.trigger(); it.step(0.05f, prefs) }
        val release = WaveTimeline().also { it.triggerRelease(prefs); it.step(0.05f, prefs) }
        assertEquals(26f, press.amp, 0.001f)
        assertEquals(10.4f, release.amp, 0.001f)
        assertTrue(release.amp < press.amp)
    }

    @Test fun releaseRippleEndsWithBurstDuration() {
        val p = prefs.copy(burstDur = 0.2f, waveDur = 1f)
        val release = WaveTimeline().also { it.triggerRelease(p) }
        release.step(0.15f, p)
        assertTrue(release.running())
        release.step(0.06f, p)
        assertFalse(release.running())
    }

    @Test fun newReleaseRippleDoesNotResetPressRipple() {
        val press = WaveTimeline().also { it.trigger(); it.step(0.12f, prefs) }
        val oldFront = press.front
        val release = WaveTimeline().also { it.triggerRelease(prefs); it.step(0.016f, prefs) }
        assertEquals(oldFront, press.front, 0f)
        assertTrue(press.running())
        assertTrue(release.running())
        assertTrue(press.front > release.front)
    }

    @Test fun immediateUpStillHasAnIntroBeforeRelease() {
        val p = OrbPreviewPlayback(prefs)
        p.press()
        p.release()
        repeat(5) { p.step(0.016f) }
        assertEquals(OrbSpring.Phase.HOLDING, p.phase)
        assertTrue(p.pressWave.running())
        assertFalse(p.releaseWave.running())
        repeat(6) { p.step(0.016f) }
        assertEquals(OrbSpring.Phase.RELEASING, p.phase)
        assertTrue(p.pressWave.running())
        assertTrue(p.releaseWave.running())
    }

    @Test fun longHoldHasNoElapsedTimeDismissal() {
        val p = OrbPreviewPlayback(prefs)
        p.press()
        repeat(2000) { p.step(0.02f) }
        assertTrue(p.isPlaying)
        assertEquals(OrbSpring.Phase.HOLDING, p.phase)
        assertEquals(1f, p.scale, 0.01f)
        assertEquals(1f, p.alpha, 0.001f)
    }

    @Test fun playbackReturnsToVisibleIdleAfterRelease() {
        val p = OrbPreviewPlayback(prefs)
        p.press()
        p.release()
        repeat(150) { p.step(0.016f) }
        assertFalse(p.isPlaying)
        assertFalse(p.pressWave.running())
        assertFalse(p.releaseWave.running())
        assertEquals(1f, p.scale, 0f)
        assertEquals(1f, p.alpha, 0f)
    }

    @Test fun zeroRatioDisablesReleaseRipple() {
        val release = WaveTimeline()
        release.triggerRelease(prefs.copy(releaseWaveRatio = 0f))
        assertFalse(release.running())
    }

    @Test fun releaseRatioCannotReachPressAmplitude() {
        val release = WaveTimeline()
        release.triggerRelease(prefs.copy(releaseWaveRatio = 1f))
        release.step(0.05f, prefs)
        assertEquals(prefs.waveAmp * 0.8f, release.amp, 0.001f)
        assertTrue(release.amp < prefs.waveAmp)
    }

    @Test fun previewUsesUpdatedRippleParameters() {
        val p = OrbPreviewPlayback(prefs)
        p.updatePrefs(prefs.copy(releaseWaveRatio = 0.2f))
        p.press()
        repeat(25) { p.step(0.016f) }
        p.release()
        p.step(0.016f)
        assertEquals(prefs.waveAmp * 0.2f, p.releaseWave.amp, 0.001f)
    }
}
