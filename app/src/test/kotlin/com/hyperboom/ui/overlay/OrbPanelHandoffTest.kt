package com.hyperboom.ui.overlay

import com.hyperboom.core.OrbPrefs
import org.junit.Assert.*
import org.junit.Test

class OrbPanelHandoffTest {
    @Test fun holdAndRoundBackAreNotAcceleratedOrRevealed() {
        assertEquals(0.016f, OrbPanelHandoff.animationDelta(0.016f, OrbSpring.Phase.HOLDING), 0f)
        assertFalse(OrbPanelHandoff.shouldReveal(OrbSpring.Phase.HOLDING, 1f))
        assertFalse(OrbPanelHandoff.shouldReveal(OrbSpring.Phase.IDLE, 1f))
    }

    @Test fun panelOverlapsTheLastPartWithoutCuttingOffTheSphere() {
        val spring = OrbSpring(OrbPrefs.DEFAULT)
        spring.startHold()
        repeat(60) { spring.step(0.016f) }
        spring.startRelease()
        var elapsed = 0f
        while (!OrbPanelHandoff.shouldReveal(spring.phase, spring.releaseProgress)) {
            spring.step(OrbPanelHandoff.animationDelta(0.008f, spring.phase))
            elapsed += 0.008f
            assertTrue(elapsed < 1f)
        }
        assertFalse(spring.isDone())
        assertTrue(spring.alpha() > 0f)
        assertTrue(spring.alpha() < 0.15f)
        assertTrue(elapsed < OrbPrefs.DEFAULT.burstDur * 0.6f)
        while (!spring.isDone()) spring.step(OrbPanelHandoff.animationDelta(0.008f, spring.phase))
        assertEquals(0f, spring.alpha(), 0f)
    }

    @Test fun releaseWaterAndSphereUseTheSameFasterClock() {
        val prefs = OrbPrefs.DEFAULT
        val wave = WaveTimeline().also { it.triggerRelease(prefs) }
        var elapsed = 0f
        while (wave.running()) {
            wave.step(OrbPanelHandoff.animationDelta(0.008f, OrbSpring.Phase.RELEASING), prefs)
            elapsed += 0.008f
        }
        assertEquals(prefs.burstDur / 1.6f, elapsed, 0.01f)
    }
}
