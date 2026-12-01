package com.hyperboom.ui.overlay

import com.hyperboom.core.OrbPrefs
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

/** Tests the shared production physics, not a separate animation mock. */
class OrbBodyDynamicsTest {
    private val p = OrbPrefs.DEFAULT.copy(beatAmp = 0.06f, beatPeriod = 1.2f)
    private val dt = 1f / 120f

    private fun model(prefs: OrbPrefs.Orb = p) = OrbBodyDynamics(0f, 0f, prefs)
    private fun advance(m: OrbBodyDynamics, frames: Int) { repeat(frames) { m.step(dt) } }
    private fun drag(m: OrbBodyDynamics, frames: Int, vx: Float, vy: Float = 0f) {
        repeat(frames) {
            m.targetX += vx * dt
            m.targetY += vy * dt
            m.step(dt)
        }
    }

    @Test fun breathAmplitudeActuallyChangesTheBodySize() {
        val m = model()
        advance(m, 36) // quarter of a 1.2 second cycle
        assertEquals(1.06f, m.breathScale, 0.0001f)
        advance(m, 72) // three quarters of the cycle
        assertEquals(0.94f, m.breathScale, 0.0001f)
    }

    @Test fun configuredPeriodIsOneFullCycleNotTwo() {
        val m = model()
        advance(m, 144)
        assertEquals(1f, m.breathScale, 0.0001f)
        advance(m, 36)
        assertEquals(1.06f, m.breathScale, 0.0001f)
    }

    @Test fun shorterPeriodBreathesFaster() {
        val fast = model(p.copy(beatPeriod = 0.6f))
        val slow = model(p.copy(beatPeriod = 1.2f))
        advance(fast, 18)
        advance(slow, 18)
        assertTrue(fast.breathScale > slow.breathScale + 0.01f)
    }

    @Test fun zeroAmplitudeDisablesBodyBreathing() {
        val m = model(p.copy(beatAmp = 0f))
        repeat(500) {
            m.step(dt)
            assertEquals(1f, m.breathScale, 0f)
        }
    }

    @Test fun breathingDoesNotMoveTheSphereCenter() {
        val m = OrbBodyDynamics(100f, 200f, p)
        advance(m, 1000)
        assertEquals(100f, m.x, 0f)
        assertEquals(200f, m.y, 0f)
        assertEquals(1f, m.stretchX, 0f)
        assertEquals(1f, m.stretchY, 0f)
    }

    @Test fun releaseSmoothlyReturnsToAnExactCircleBeforeBecomingReady() {
        val m = model()
        drag(m, 41, 500f)
        val breath = m.breathScale
        val sx = m.stretchX
        val sy = m.stretchY
        val rotation = m.rotationDegrees
        m.setHeld(false)
        assertEquals(sx, m.stretchX, 0f) // no instantaneous snap on UP
        assertEquals(sy, m.stretchY, 0f)
        assertFalse(m.releaseShapeReady)
        m.step(0.05f)
        assertTrue(m.stretchX > 1f && m.stretchX < sx)
        assertFalse(m.releaseShapeReady)
        advance(m, 8)
        assertTrue(m.releaseShapeReady)
        assertEquals(1f, m.stretchX, 0f)
        assertEquals(1f, m.stretchY, 0f)
        assertEquals(breath, m.breathScale, 0f)
        assertEquals(rotation, m.rotationDegrees, 0f)
        advance(m, 180)
        assertEquals(1f, m.stretchX, 0f)
        assertEquals(1f, m.stretchY, 0f)
        assertEquals(breath, m.breathScale, 0f)
    }

    @Test fun alreadyRoundReleaseNeedsNoRoundBackDelay() {
        val m = model()
        advance(m, 144)
        m.setHeld(false)
        assertTrue(m.releaseShapeReady)
        assertFalse(m.returningToRound)
    }

    @Test fun evenMaximumDeformationReturnsToTheCircleQuicklyAndMonotonically() {
        val m = model(p.copy(stretchMax = 0.35f, stretchDiv = 1200f))
        drag(m, 100, 2500f)
        assertTrue(m.stretchX > 1.25f)
        m.setHeld(false)
        var previous = m.stretchX
        repeat(7) {
            m.step(0.016f)
            assertTrue(m.stretchX <= previous)
            assertTrue(m.stretchX >= 1f)
            assertEquals(1f, m.stretchX * m.stretchY, 0.0001f)
            previous = m.stretchX
        }
        assertTrue(m.releaseShapeReady)
        assertEquals(1f, m.stretchX, 0f)
        assertEquals(1f, m.stretchY, 0f)
    }

    @Test fun horizontalDragStretchesAndNarrowsTheWholeSphere() {
        val m = model()
        drag(m, 120, 500f)
        assertTrue(m.stretchX > 1.1f)
        assertTrue(m.stretchY < 0.92f)
        assertEquals(1f, m.stretchX * m.stretchY, 0.0001f)
        assertEquals(0f, m.rotationDegrees, 0.01f)
    }

    @Test fun verticalDragTurnsTheDeformationAxis() {
        val m = model()
        drag(m, 120, 0f, 500f)
        assertTrue(m.stretchX > 1.1f)
        assertEquals(90f, abs(m.rotationDegrees), 0.1f)
    }

    @Test fun reversingDragDoesNotRotateAnEllipseAFullTurn() {
        val m = model()
        drag(m, 90, 600f)
        drag(m, 90, -600f)
        assertTrue(abs(m.rotationDegrees) < 1f)
    }

    @Test fun stretchLimitIsEffectiveEvenAtHighSpeedAndDroppedFrames() {
        val m = model(p.copy(stretchMax = 0.1f, stretchDiv = 1200f))
        repeat(120) {
            m.targetX += 400f
            m.step(0.05f)
            assertTrue(m.stretchX <= 1.10001f)
            assertTrue(m.stretchX >= 0.96499f)
            assertTrue(m.stretchY.isFinite())
        }
    }

    @Test fun zeroStretchLimitDisablesDeformationWithoutDisablingFollow() {
        val m = model(p.copy(stretchMax = 0f))
        drag(m, 120, 600f)
        assertEquals(1f, m.stretchX, 0f)
        assertEquals(1f, m.stretchY, 0f)
        assertTrue(m.x > 500f)
    }

    @Test fun lowerSpeedDivisorMakesDeformationStronger() {
        val strong = model(p.copy(stretchDiv = 1200f, stretchMax = 0.35f))
        val weak = model(p.copy(stretchDiv = 10000f, stretchMax = 0.35f))
        drag(strong, 120, 400f)
        drag(weak, 120, 400f)
        assertTrue(strong.stretchX > weak.stretchX + 0.2f)
    }

    @Test fun followDampingActuallyChangesLag() {
        val fast = model(p.copy(tau = 0.02f))
        val slow = model(p.copy(tau = 0.25f))
        fast.targetX = 100f
        slow.targetX = 100f
        advance(fast, 12)
        advance(slow, 12)
        assertTrue(fast.x > 99f)
        assertTrue(slow.x < 40f)
    }

    @Test fun stoppingDragSettlesBackToARoundSphere() {
        val m = model()
        drag(m, 120, 500f)
        advance(m, 360)
        assertEquals(1f, m.stretchX, 0.0005f)
        assertEquals(1f, m.stretchY, 0.0005f)
    }

    @Test fun changedParametersTakeEffectWithoutRecreatingTheModel() {
        val m = model()
        drag(m, 90, 500f)
        val beforeX = m.x
        m.updatePrefs(p.copy(beatAmp = 0f, stretchMax = 0f, tau = 0.02f))
        m.step(dt)
        assertEquals(1f, m.breathScale, 0f)
        assertEquals(1f, m.stretchX, 0f)
        assertTrue(m.x >= beforeX)
    }

    @Test fun longHoldNeverTimesOutOrLosesTheSphere() {
        val m = model()
        advance(m, 4800) // 40 seconds, longer than both former forced-dismiss timeouts
        assertTrue(m.breathScale in 0.9399f..1.0601f)
        assertEquals(1f, m.stretchX, 0f)
        assertTrue(m.timeSeconds > 39f)
    }
}
