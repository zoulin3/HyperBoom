package com.hyperboom.ui.overlay

import com.hyperboom.core.OrbPrefs
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

/** Shared, platform-independent body physics for AGSL, Canvas and the settings preview. */
internal class OrbBodyDynamics(
    startX: Float,
    startY: Float,
    private var prefs: OrbPrefs.Orb,
    private val density: Float = 1f,
    held: Boolean = true,
) {
    var targetX = startX
    var targetY = startY
    var x = startX
        private set
    var y = startY
        private set
    var stretchX = 1f
        private set
    var stretchY = 1f
        private set
    var rotationDegrees = 0f
        private set
    var breathScale = 1f
        private set
    var timeSeconds = 0f
        private set

    private var isHeld = held
    private var breathPhase = 0.0
    private var smoothVx = 0f
    private var smoothVy = 0f
    private var targetRotation = 0f
    private var stretch = 0f
    private var stretchVelocity = 0f
    private var roundStartStretch = 0f
    private var roundElapsed = 0f
    var returningToRound = false
        private set
    val releaseShapeReady: Boolean
        get() = !isHeld && !returningToRound && stretchX == 1f && stretchY == 1f

    companion object {
        const val ROUND_BACK_SECONDS = 0.10f
    }

    fun updatePrefs(next: OrbPrefs.Orb) { prefs = next }

    fun setHeld(held: Boolean) {
        if (held == isHeld) return
        isHeld = held
        if (held) {
            returningToRound = false
            breathPhase = 0.0
            breathScale = 1f
        } else {
            // Capture the displayed ellipse without snapping. Freeze uniform breathing,
            // but interpolate both axes back to the original circle before burst starts.
            roundStartStretch = stretchX - 1f
            stretch = roundStartStretch
            roundElapsed = 0f
            stretchVelocity = 0f
            smoothVx = 0f
            smoothVy = 0f
            returningToRound = stretchX != 1f || stretchY != 1f
            if (!returningToRound) {
                stretchX = 1f
                stretchY = 1f
            }
        }
    }

    fun step(deltaSeconds: Float) {
        val dt = deltaSeconds.coerceIn(0f, 0.05f)
        if (dt <= 0f) return
        timeSeconds += dt
        val tau = prefs.tau.coerceIn(0.02f, 0.25f)
        val follow = 1f - exp(-dt / tau)
        val oldX = x
        val oldY = y
        x += (targetX - x) * follow
        y += (targetY - y) * follow

        if (!isHeld) {
            if (returningToRound) {
                roundElapsed += dt
                val u = (roundElapsed / ROUND_BACK_SECONDS).coerceIn(0f, 1f)
                val eased = u * u * (3f - 2f * u)
                stretch = roundStartStretch * (1f - eased)
                stretchX = 1f + stretch
                stretchY = 1f / stretchX
                if (u >= 1f) {
                    // Exact unit axes, not a spring merely approaching a circle.
                    stretch = 0f
                    stretchX = 1f
                    stretchY = 1f
                    returningToRound = false
                }
            }
            return
        }

        val period = prefs.beatPeriod.coerceIn(0.3f, 3f)
        breathPhase = (breathPhase + dt / period) % 1.0
        breathScale = 1f + prefs.beatAmp.coerceIn(0f, 0.08f) *
            sin(breathPhase * 2.0 * PI).toFloat()

        val velocityBlend = 1f - exp(-dt / 0.09f)
        smoothVx += ((x - oldX) / dt - smoothVx) * velocityBlend
        smoothVy += ((y - oldY) / dt - smoothVy) * velocityBlend
        val dpScale = density.coerceAtLeast(0.1f)
        val speed = hypot(smoothVx, smoothVy).coerceAtMost(9000f * dpScale)
        val limit = prefs.stretchMax.coerceIn(0f, 0.35f)
        val want = (speed / (prefs.stretchDiv.coerceIn(1200f, 10000f) * dpScale))
            .coerceIn(0f, limit)

        if (limit == 0f) {
            stretch = 0f
            stretchVelocity = 0f
        } else {
            // A damped spring, not an instantaneous ellipse: drag, stop and reverse
            // have a small jelly-like overshoot. Substeps keep dropped frames stable.
            val steps = ceil(dt * 120f).toInt().coerceAtLeast(1)
            val h = dt / steps
            repeat(steps) {
                val acceleration = 28f * 28f * (want - stretch) - 2f * 0.50f * 28f * stretchVelocity
                stretchVelocity += acceleration * h
                stretch += stretchVelocity * h
                val bounded = stretch.coerceIn(-limit * 0.35f, limit)
                if (bounded != stretch) stretchVelocity = 0f
                stretch = bounded
            }
        }
        stretchX = 1f + stretch
        // Preserve area: a stretched sphere narrows across the drag direction.
        stretchY = 1f / stretchX

        if (speed > 26f * dpScale) {
            val raw = (atan2(smoothVy, smoothVx) * 180f / PI).toFloat()
            // An ellipse repeats every 180 degrees; reversing must not spin it a full turn.
            val nearestAxis = (((raw - targetRotation + 90f) % 180f) + 180f) % 180f - 90f
            targetRotation += nearestAxis
        }
        val turn = 1f - exp(-dt / 0.11f)
        rotationDegrees += (targetRotation - rotationDegrees) * turn
    }
}
