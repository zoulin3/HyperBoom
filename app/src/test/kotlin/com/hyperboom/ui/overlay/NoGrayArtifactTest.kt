package com.hyperboom.ui.overlay

import org.junit.Assert.*
import org.junit.Test

/**
 * Two user-reported artefacts, locked at the source/shader contract level:
 *  1. the water ripple sometimes rendered as a flat grey band;
 *  2. a dark grey rectangular box appeared when the sphere was dragged to a side.
 */
class NoGrayArtifactTest {
    private val shader = GlassShader.FRAGMENT

    @Test fun noAxisAlignedRectangleGateCanCutTheWave() {
        // A rectangle early-out is exactly what drew a straight edge across the band.
        assertFalse(shader.contains("uniform float4 uBandRect"))
        assertFalse(shader.contains("p.x > uBandRect.z"))
        assertFalse(shader.contains("p.x < uBandRect.x"))
    }

    @Test fun waveStillHasACheapRadialEarlyOut() {
        assertTrue(shader.contains("if (abs(delta) > R * 2.16 || dist > fadeEndPx)"))
    }

    @Test fun bandCompositeStaysPremultipliedExactlyOnce() {
        // mix(dim*a, ringCol, ringA) IS the premultiplied "ring over dim" composite.
        // Multiplying it by aOut again darkened every wave to near black.
        assertTrue(shader.contains("base = mix(uDimColor * a, ringCol, ringA)"))
        assertTrue(shader.contains("return half4(half3(base), half(aOut))"))
        assertFalse(shader.contains("half3(color * aOut)"))
        assertFalse(shader.contains("half3(base * aOut)"))
    }

    @Test fun samplingIsClampedInsideTheBackdropBitmap() {
        assertTrue(shader.contains("uTex.eval(clamp(pD, float2(0.0), uTexSize))"))
    }

    @Test fun rendererNoLongerUploadsTheRectangleUniform() {
        val src = java.io.File("src/main/kotlin/com/hyperboom/ui/overlay/LiquidGlassOrb.kt")
        if (!src.isFile) return // unit-test cwd guard
        val text = src.readText()
        assertFalse(text.contains("\"uBandRect\""))
        /*
         * 曾经的 `uHoldRingAmp` 已随球体渲染重写移除（见 LiquidGlassOrb 的
         * unified 渲染）。这里锁"矩形带"不再上传，并断言现役的球体参数 uniform
         * 仍然存在 —— 用 uBallR、uBallA 这两个每个可见帧都会写入的量，
         * 比盯着某个具体的历史命名更稳。
         */
        assertFalse("旧的按住环 uniform 不应回潮", text.contains("uHoldRingAmp"))
        assertTrue(text.contains("uBallR"))
        assertTrue(text.contains("uBallA"))
    }

    @Test fun blankSecureFrameIsRejectedBeforeReachingTheShader() {
        val f = java.io.File("src/main/kotlin/com/hyperboom/service/BoomOverlayController.kt")
        assertTrue("Controller source must be present", f.isFile)
        val text = f.readText()
        // Completed AND delayed/fresh frames must pass the blank-frame guard.
        assertTrue(text.contains("prefetched != null && !isBlankCapture(prefetched)"))
        assertTrue(text.contains("usable = { !isBlankCapture(it) }"))
        assertTrue(text.contains("discard = { runCatching { it.recycle() } }"))
    }
}
