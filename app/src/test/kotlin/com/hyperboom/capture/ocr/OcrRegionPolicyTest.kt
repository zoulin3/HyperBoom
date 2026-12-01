package com.hyperboom.capture.ocr

import com.hyperboom.capture.CaptureBounds as B
import org.junit.Assert.*
import org.junit.Test

class OcrRegionPolicyTest {
    private val screen = B(0, 0, 1280, 2772)
    private val window = B(0, 152, 1280, 2700)
    private val image = B(200, 300, 1000, 1500)
    private fun clip(requested: B = image, x: Float = 600f, y: Float = 900f, occlusions: List<B> = emptyList(), passwords: List<B> = emptyList()) =
        OcrRegionPolicy.clip(requested, window, screen, x, y, occlusions, passwords, 3f)

    @Test fun fullPictureHeightIsNotReplacedWithRatioStrip() {
        assertEquals(image, clip())
        assertEquals(1200, clip()!!.height)
    }
    @Test fun localCanvasRegionKeepsNarrowConfirmedRatio() {
        val r = OcrRegionPolicy.around(640f, 900f, window, screen)!!
        assertEquals(998, r.width)
        assertEquals(416, r.height)
        assertTrue(r.contains(640f, 900f))
    }
    @Test fun imageIsConstrainedToActualWindowAndScreen() {
        val r = clip(B(-100, 80, 1500, 2900), x = 600f, y = 900f)!!
        assertTrue(window.contains(r))
        assertTrue(screen.contains(r))
        assertEquals(152, r.top)
    }
    @Test fun pointOnOcclusionIsRejectedNotMovedToAnotherRegion() {
        assertNull(clip(occlusions = listOf(B(500, 800, 700, 1000))))
    }
    @Test fun cropCanTrimObstacleWhileKeepingOriginalPoint() {
        val obstacle = B(850, 300, 1100, 1500)
        val r = clip(occlusions = listOf(obstacle))!!
        assertTrue(r.contains(600f, 900f))
        assertFalse(r.intersects(obstacle))
        assertEquals(850, r.right)
    }
    @Test fun allOcclusionsAreCheckedNotOnlyFirstOne() {
        val obstacles = listOf(B(850, 300, 1100, 1500), B(200, 1250, 1100, 1700))
        val r = clip(occlusions = obstacles)!!
        assertTrue(r.contains(600f, 900f))
        assertFalse(obstacles.any { r.intersects(it) })
    }
    @Test fun passwordIntersectionDeniesWholeCrop() {
        assertNull(clip(passwords = listOf(B(300, 400, 600, 460))))
    }
    @Test fun passwordMarginProtectsBorderPixels() {
        assertNull(clip(passwords = listOf(B(1002, 400, 1100, 450))))
    }
    @Test fun unrelatedPasswordDoesNotRejectSafePicture() {
        assertEquals(image, clip(passwords = listOf(B(1100, 1700, 1200, 1760))))
    }
    @Test fun pointOutsideImageCannotBeRecognizedFromImageBounds() {
        assertNull(clip(x = 100f))
    }
    @Test fun tinyRemainderIsRejectedBeforeRunningOcr() {
        assertNull(clip(B(580, 880, 620, 930)))
    }
    @Test fun noWindowCannotBecomeFullScreenCrop() {
        assertNull(OcrRegionPolicy.around(640f, 900f, B(0, 0, 0, 0), screen))
    }
    @Test fun invalidCoordinateCannotPassSafety() {
        assertNull(clip(x = Float.NaN))
        assertNull(OcrRegionPolicy.around(640f, Float.POSITIVE_INFINITY, window, screen))
    }
    @Test fun rightAndBottomBoundsAreHalfOpen() {
        assertNull(clip(x = 1000f))
        assertNull(clip(y = 1500f))
    }
}
