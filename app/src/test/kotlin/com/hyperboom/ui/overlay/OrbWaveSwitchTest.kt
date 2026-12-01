package com.hyperboom.ui.overlay

import com.hyperboom.core.OrbPrefs
import org.junit.Assert.*
import org.junit.Test

/** Tests the production switch/timelines. UI persistence is implemented by SharedPreferences. */
class OrbWaveSwitchTest {
    private val enabled = OrbPrefs.DEFAULT
    private val disabled = enabled.copy(waveEnabled = false)

    @Test fun existingInstallDefaultsToEnabled() {
        assertTrue(enabled.waveEnabled)
    }

    @Test fun offPreventsBothPressAndReleaseRipples() {
        val press = WaveTimeline().also { it.triggerPress(disabled) }
        val release = WaveTimeline().also { it.triggerRelease(disabled) }
        assertFalse(press.running())
        assertFalse(release.running())
        press.step(0.016f, disabled)
        release.step(0.016f, disabled)
        assertEquals(0f, press.amp, 0f)
        assertEquals(0f, release.amp, 0f)
        assertEquals(0f, press.fade, 0f)
        assertEquals(0f, release.fade, 0f)
    }

    @Test fun offCancelsBothWavesAlreadyInFlight() {
        val press = WaveTimeline().also { it.triggerPress(enabled); it.step(0.1f, enabled) }
        val release = WaveTimeline().also { it.triggerRelease(enabled); it.step(0.1f, enabled) }
        assertTrue(press.running())
        assertTrue(release.running())
        press.step(0.016f, disabled)
        release.step(0.016f, disabled)
        assertFalse(press.running())
        assertFalse(release.running())
        assertEquals(0f, press.front, 0f)
        assertEquals(0f, release.front, 0f)
        assertEquals(0f, press.fade, 0f)
        assertEquals(0f, release.fade, 0f)
    }

    @Test fun reenableDoesNotReplayCancelledWavesWithoutANewGesture() {
        val wave = WaveTimeline().also { it.triggerPress(enabled); it.step(0.1f, enabled) }
        wave.step(0.016f, disabled)
        wave.step(0.016f, enabled)
        assertFalse(wave.running())
        wave.triggerPress(enabled)
        wave.step(0.016f, enabled)
        assertTrue(wave.running())
    }

    @Test fun togglePreservesConfiguredStrengthAndRange() {
        val configured = enabled.copy(waveAmp = 39f, releaseWaveRatio = 0.3f, waveRange = 4.5f)
        val restored = configured.copy(waveEnabled = false).copy(waveEnabled = true)
        val press = WaveTimeline().also { it.triggerPress(restored); it.step(0.016f, restored) }
        val release = WaveTimeline().also { it.triggerRelease(restored); it.step(0.016f, restored) }
        assertEquals(39f, press.amp, 0.001f)
        assertEquals(11.7f, release.amp, 0.001f)
        assertEquals(4.5f, restored.waveRange, 0f)
    }

    @Test fun disablingWavesDoesNotDisableTheSphereReleaseOrBlur() {
        val preview = OrbPreviewPlayback(disabled)
        preview.press()
        repeat(40) { preview.step(0.016f) }
        assertEquals(OrbSpring.Phase.HOLDING, preview.phase)
        assertTrue(preview.scale > 0.9f)
        assertFalse(preview.pressWave.running())
        preview.release()
        preview.step(0.016f, bodyIsRound = true)
        assertEquals(OrbSpring.Phase.RELEASING, preview.phase)
        assertFalse(preview.pressWave.running())
        assertFalse(preview.releaseWave.running())
        assertTrue(preview.releaseProgress > 0f)
        assertTrue(OrbReleaseFinish.blurRadius(160f, preview.releaseProgress) > 0f)
        repeat(100) { preview.step(0.016f) }
        assertFalse(preview.isPlaying)
        assertEquals(1f, preview.scale, 0f)
        assertEquals(1f, preview.alpha, 0f)
    }

    @Test fun previewImmediatelyUsesUpdatedTotalSwitchOnNextFrame() {
        val preview = OrbPreviewPlayback(enabled)
        preview.press()
        preview.step(0.016f)
        assertTrue(preview.pressWave.running())
        preview.updatePrefs(disabled)
        preview.step(0.016f)
        assertFalse(preview.pressWave.running())
        preview.release()
        repeat(12) { preview.step(0.016f) }
        assertFalse(preview.releaseWave.running())
        assertEquals(OrbSpring.Phase.RELEASING, preview.phase)
    }
}
