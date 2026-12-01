package com.hyperboom.ui.overlay

import com.hyperboom.core.OrbPrefs
import org.junit.Assert.*
import org.junit.Test

/** Production geometry and release sequencing, not a separate UI-animation mock. */
class ReleaseRingRoundBackTest {
    @Test fun releaseRangeIsThreeQuarterRadiusBeyondPressRange() {
        for (range in listOf(1.5f, 3.2f, 6f)) {
            for (radius in listOf(40f, 140f, 300f)) {
                val reach = OrbVisualGeometry.releaseReach(range, radius)
                assertEquals(radius * 0.75f, reach - range * radius, 0.001f)
                assertEquals(reach, OrbVisualGeometry.releaseFrontPx(range, range, reach, radius), 0.001f)
            }
        }
    }

    @Test fun releaseRangeIsNotThePhoneDiagonalAnymore() {
        val reach = OrbVisualGeometry.releaseReach(3.2f, 140f)
        assertEquals(553f, reach, 0.001f)
        assertTrue(reach < 1280f)
    }

    @Test fun ringCenterIsEmptyAndBothEdgesAreFeathered() {
        for (d in listOf(0f, 0.3f, 0.5f, 0.58f)) assertEquals(0f, OrbVisualGeometry.shadowOpacity(d), 0f)
        assertEquals(0.070f, OrbVisualGeometry.shadowOpacity(1.10f), 0.00001f)
        assertEquals(0f, OrbVisualGeometry.shadowOpacity(1.66f), 0f)
        assertEquals(0f, OrbVisualGeometry.shadowOpacity(2f), 0f)
        var previous = 0f
        for (i in 0..200) {
            val next = OrbVisualGeometry.shadowOpacity(i / 100f)
            assertTrue(next in 0f..0.070001f)
            assertTrue(kotlin.math.abs(next - previous) < 0.012f)
            previous = next
        }
    }

    @Test fun shadowUpperArcIsAtTheBodyMiddleNotAroundItsPerimeter() {
        val radius = 150f
        val ballY = 400f
        val shadowY = ballY + OrbVisualGeometry.SHADOW_OFFSET_RADIUS * radius
        val ringUpperArc = shadowY - OrbVisualGeometry.SHADOW_PEAK_RADIUS * radius
        assertEquals(ballY, ringUpperArc, 0f)
        assertEquals(0f, OrbVisualGeometry.shadowOpacity(0f), 0f) // hollow at shadow center
    }

    @Test fun shadowIsLessThanHalfThePreviousDarkness() {
        assertTrue(OrbVisualGeometry.SHADOW_PEAK_ALPHA < 0.32f / 2f)
    }

    @Test fun shaderRingIsCircularAndDoesNotTintInsideTheBall() {
        val shader = GlassShader.FRAGMENT
        assertTrue(shader.contains("float d = length(v) / R"))
        assertTrue(shader.contains("float2(0.0, R * 1.10)"))
        assertTrue(shader.contains("smoothstep(0.58, 1.10, d)"))
        assertTrue(shader.contains("(1.0 - ballShape)"))
        assertFalse(shader.contains("length(ballLocal(v))"))
        assertFalse(shader.contains("uReleaseReach + R * 1.44"))
    }

    @Test fun playbackDoesNotBurstUntilTheDisplayedBodyHasRounded() {
        val p = OrbPrefs.DEFAULT.copy(stretchMax = 0.35f, stretchDiv = 1200f)
        val body = OrbBodyDynamics(0f, 0f, p)
        val playback = OrbPreviewPlayback(p)
        playback.press()
        repeat(80) {
            body.targetX += 1800f * 0.016f
            body.step(0.016f)
            playback.step(0.016f)
        }
        assertTrue(body.stretchX > 1.25f)
        playback.release()
        body.setHeld(false)
        repeat(6) {
            body.step(0.016f)
            playback.step(0.016f, bodyIsRound = body.releaseShapeReady)
            assertEquals(OrbSpring.Phase.HOLDING, playback.phase)
            assertFalse(playback.releaseWave.running())
        }
        body.step(0.016f)
        assertTrue(body.releaseShapeReady)
        assertEquals(1f, body.stretchX, 0f)
        assertEquals(1f, body.stretchY, 0f)
        playback.step(0.016f, bodyIsRound = body.releaseShapeReady)
        assertEquals(OrbSpring.Phase.RELEASING, playback.phase)
        assertTrue(playback.releaseWave.running())
    }

    @Test fun waitingForRoundBackDoesNotSkipTheQuickPressRippleIntro() {
        val p = OrbPreviewPlayback(OrbPrefs.DEFAULT)
        p.press()
        p.release()
        repeat(7) { p.step(0.016f, bodyIsRound = false) }
        assertEquals(OrbSpring.Phase.HOLDING, p.phase)
        assertTrue(p.pressWave.running())
        assertFalse(p.releaseWave.running())
        repeat(4) { p.step(0.016f, bodyIsRound = true) }
        assertEquals(OrbSpring.Phase.RELEASING, p.phase)
        assertTrue(p.releaseWave.running())
    }

    @Test fun repeatedReleaseRequestsCannotRestartTheRoundBack() {
        val body = OrbBodyDynamics(0f, 0f, OrbPrefs.DEFAULT)
        repeat(100) { body.targetX += 10f; body.step(0.016f) }
        body.setHeld(false)
        repeat(10) { body.setHeld(false); body.step(0.016f) }
        assertTrue(body.releaseShapeReady)
        assertEquals(1f, body.stretchX, 0f)
        assertEquals(1f, body.stretchY, 0f)
    }
}
