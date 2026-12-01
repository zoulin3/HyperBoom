package com.hyperboom.ui.overlay

import com.hyperboom.core.OrbPrefs
import org.junit.Assert.*
import org.junit.Test

/** Checks production styling and sequencing, not a screenshot or GPU-appearance guarantee. */
class OrbReleaseFinishTest {
    private val prefs = OrbPrefs.DEFAULT

    @Test fun heldSphereDoesNotBlurOrBrighten() {
        val spring = OrbSpring(prefs)
        spring.startHold()
        repeat(2500) { spring.step(0.016f) }
        assertEquals(0f, spring.releaseProgress, 0f)
        assertEquals(0f, OrbReleaseFinish.blurRadius(160f, spring.releaseProgress), 0f)
        assertEquals(0f, OrbReleaseFinish.glowAlpha(spring.releaseProgress, spring.alpha()), 0f)
    }

    @Test fun zeroReleaseProgressPreservesTheOriginalSharpEdge() {
        assertEquals(0.985f, OrbReleaseFinish.edgeInner(0f), 0f)
        assertEquals(1.02f, OrbReleaseFinish.edgeOuter(0f), 0f)
    }

    @Test fun releaseFeatherGetsWiderSmoothlyNotInASingleJump() {
        var lastAmount = 0f
        var lastWidth = 0.035f
        for (i in 0..100) {
            val progress = i / 100f
            val amount = OrbReleaseFinish.amount(progress)
            val width = OrbReleaseFinish.edgeOuter(progress) - OrbReleaseFinish.edgeInner(progress)
            assertTrue(amount >= lastAmount - 0.00001f)
            assertTrue(width >= lastWidth - 0.00001f)
            assertTrue(width - lastWidth < 0.02f)
            lastAmount = amount
            lastWidth = width
        }
        assertEquals(0.33f, lastWidth, 0.0001f)
        assertTrue(OrbReleaseFinish.edgeOuter(0.3f) > 1.1f)
    }

    @Test fun actualTextureBlurIsSmallAndBounded() {
        assertEquals(5.5f, OrbReleaseFinish.blurRadius(100f, 0.5f), 0.0001f)
        assertEquals(12f, OrbReleaseFinish.blurRadius(2000f, 1f), 0f)
        assertTrue(OrbReleaseFinish.blurRadius(100f, 0.1f) < 2f)
    }

    @Test fun glowStaysLocalAndDoesNotLightUpTheWholeScreen() {
        assertEquals(0f, OrbReleaseFinish.glowFalloff(1.65f), 0f)
        assertEquals(0f, OrbReleaseFinish.glowFalloff(5f), 0f)
        assertEquals(1f, OrbReleaseFinish.glowFalloff(0.2f), 0f)
        assertTrue(OrbReleaseFinish.glowFalloff(1.2f) in 0.1f..0.5f)
    }

    @Test fun glowFadesAwayWithTheSphereWithoutAResidualHalo() {
        assertEquals(0f, OrbReleaseFinish.glowAlpha(1f, 0f), 0f)
        assertEquals(0.06f, OrbReleaseFinish.glowAlpha(0.5f, 0.5f), 0.0001f)
        assertEquals(0.12f, OrbReleaseFinish.glowAlpha(1f, 2f), 0f)
    }

    @Test fun roundBackOccursBeforeAnyReleaseVisualsBegin() {
        val playback = OrbPreviewPlayback(prefs)
        val body = OrbBodyDynamics(0f, 0f, prefs)
        playback.press()
        repeat(80) {
            body.targetX += 15f
            body.step(0.016f)
            playback.step(0.016f)
        }
        body.setHeld(false)
        playback.release()
        repeat(6) {
            body.step(0.016f)
            playback.step(0.016f, bodyIsRound = body.releaseShapeReady)
            assertEquals(0f, playback.releaseProgress, 0f)
            assertEquals(0f, OrbReleaseFinish.glowAlpha(playback.releaseProgress, playback.alpha), 0f)
        }
        body.step(0.016f)
        assertTrue(body.releaseShapeReady)
        playback.step(0.016f, bodyIsRound = body.releaseShapeReady)
        assertTrue(playback.releaseProgress > 0f)
        assertTrue(OrbReleaseFinish.blurRadius(160f, playback.releaseProgress) > 0f)
    }

    @Test fun finishReturnsToTheUnblurredPersistentPreview() {
        val playback = OrbPreviewPlayback(prefs)
        playback.press()
        playback.release()
        repeat(200) { playback.step(0.016f) }
        assertFalse(playback.isPlaying)
        assertEquals(1f, playback.scale, 0f)
        assertEquals(1f, playback.alpha, 0f)
        assertEquals(0f, playback.releaseProgress, 0f)
    }

    @Test fun newGestureClearsThePreviousReleaseStyling() {
        val spring = OrbSpring(prefs)
        spring.startHold()
        repeat(40) { spring.step(0.016f) }
        spring.startRelease()
        spring.step(0.1f)
        assertTrue(spring.releaseProgress > 0f)
        spring.startHold()
        assertEquals(0f, spring.releaseProgress, 0f)
    }

    @Test fun shadowIsBroaderButLighterAndStillHollow() {
        assertTrue(OrbVisualGeometry.SHADOW_OUTER_RADIUS > 1.6f)
        assertTrue(OrbVisualGeometry.SHADOW_OUTER_RADIUS - OrbVisualGeometry.SHADOW_INNER_CLEAR_RADIUS > 1f)
        assertTrue(OrbVisualGeometry.SHADOW_PEAK_ALPHA < 0.08f)
        assertEquals(0f, OrbVisualGeometry.shadowOpacity(0f), 0f)
        assertEquals(0f, OrbVisualGeometry.shadowOpacity(0.5f), 0f)
        assertTrue(OrbVisualGeometry.shadowOpacity(1.10f) > 0.05f)
        assertEquals(0f, OrbVisualGeometry.shadowOpacity(1.66f), 0f)
    }

    @Test fun shaderHasRealEdgeSamplingBlurAndSoftShapeRatherThanOnlyLowerAlpha() {
        val shader = GlassShader.FRAGMENT
        assertTrue(shader.contains("float edgeBlur = smoothstep(0.60, 0.98, r) * soften"))
        assertTrue(shader.contains("gp + float2(blurPx, 0.0)"))
        assertTrue(shader.contains("gp - float2(0.0, blurPx)"))
        assertTrue(shader.contains("mix(0.985, 0.87, soften)"))
        assertTrue(shader.contains("float shape = sphereShape(r)"))
        assertTrue(shader.contains("0.12 * releaseSoftening() * uBallA"))
        assertTrue(shader.contains("smoothstep(0.45, 1.65, ballDistance)"))
    }
}
