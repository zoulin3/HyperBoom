package com.hyperboom.ui.overlay

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalDensity
import com.hyperboom.core.OrbPrefs

/** Only draw lambdas read these values; body animation does not recompose the panel tree. */
internal class OrbBodyState(val dynamics: OrbBodyDynamics) {
    var x by mutableFloatStateOf(dynamics.x)
    var y by mutableFloatStateOf(dynamics.y)
    var stretchX by mutableFloatStateOf(1f)
    var stretchY by mutableFloatStateOf(1f)
    var rotationDegrees by mutableFloatStateOf(0f)
    var breathScale by mutableFloatStateOf(1f)
    var timeSeconds by mutableFloatStateOf(0f)

    fun step(dt: Float) {
        dynamics.step(dt)
        x = dynamics.x
        y = dynamics.y
        stretchX = dynamics.stretchX
        stretchY = dynamics.stretchY
        rotationDegrees = dynamics.rotationDegrees
        breathScale = dynamics.breathScale
        timeSeconds = dynamics.timeSeconds
    }
}

@Composable
internal fun rememberOrbBodyState(
    targetX: Float,
    targetY: Float,
    prefs: OrbPrefs.Orb,
    isHolding: Boolean,
    gestureKey: Int,
    onRoundComplete: () -> Unit = {},
): OrbBodyState {
    val density = LocalDensity.current.density
    val holdingNow by rememberUpdatedState(isHolding)
    val roundCompleteNow by rememberUpdatedState(onRoundComplete)
    val state = remember(gestureKey, density) {
        OrbBodyState(OrbBodyDynamics(targetX, targetY, prefs, density, isHolding))
    }
    SideEffect {
        state.dynamics.targetX = targetX
        state.dynamics.targetY = targetY
        state.dynamics.updatePrefs(prefs)
        state.dynamics.setHeld(isHolding)
    }
    LaunchedEffect(state) {
        var last = 0L
        var roundReported = false
        while (true) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 1f / 60f else
                    ((now - last) / 1_000_000_000f).coerceIn(0f, 0.05f)
                last = now
                state.step(dt)
                if (holdingNow) {
                    roundReported = false
                } else if (!roundReported && state.dynamics.releaseShapeReady) {
                    roundReported = true
                    roundCompleteNow()
                }
            }
        }
    }
    return state
}
