package com.hyperboom.ui.overlay

import org.junit.Assert.*
import org.junit.Test

/**
 * The orb layer is the last child of the overlay root, so it draws ON TOP of the panel.
 * Keeping it alive for the ripple tail composited a frozen full-screen backdrop over the
 * appearing panel — the visible one-frame stall reported between the last wave and the panel.
 */
class OrbHandoffNoStaleFrameTest {
    private val src = java.io.File("src/main/kotlin/com/hyperboom/ui/overlay/OrbOverlayLayer.kt")

    private fun text(): String? = if (src.isFile) src.readText() else null

    @Test fun handoffAlsoStopsDrawingInsteadOfOnlyReporting() {
        val t = text() ?: return
        val block = t.substringAfter("if (!holdingNow && OrbPanelHandoff.shouldReveal(")
            .substringBefore("releaseFinishedNow(completedTick)")
        assertTrue(block.contains("alive = false"))
        assertTrue(block.contains("wave.reset()"))
        assertTrue(block.contains("releaseWave.reset()"))
        assertTrue(block.contains("waveRunning = false"))
    }

    @Test fun layerDoesNotPaintOnceHandedOver() {
        val t = text() ?: return
        assertTrue(t.contains("if (!alive && !isHolding) return"))
        assertFalse(t.contains("if (!alive && !isHolding && !wave.running() && !releaseWave.running()) return"))
    }

    @Test fun completionIsReportedSynchronouslyWithTheStop() {
        val t = text() ?: return
        val block = t.substringAfter("if (!holdingNow && OrbPanelHandoff.shouldReveal(")
            .substringBefore("// Fallback stop path")
        // alive = false must precede the completion callback, so the panel is not
        // revealed while a stale full-screen frame is still composited on top.
        assertTrue(block.indexOf("alive = false") < block.indexOf("releaseFinishedNow(completedTick)"))
    }

    @Test fun revealThresholdIsStillAnOverlapNotAnInstantCut() {
        assertTrue(OrbPanelHandoff.PANEL_START_PROGRESS in 0.5f..0.95f)
        assertTrue(OrbPanelHandoff.RELEASE_SPEED >= 1f)
    }
}
