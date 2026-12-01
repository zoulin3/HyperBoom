package com.hyperboom.ui.overlay

import org.junit.Assert.*
import org.junit.Test

class UnifiedOrbTest {
    private fun source(name: String): String = java.io.File("src/main/kotlin/com/hyperboom/$name")
        .also { assertTrue("Missing source: $name", it.isFile) }.readText()

    @Test fun noScreenshotStillDrawsTheSameShaderShell() {
        val shader = GlassShader.FRAGMENT
        assertTrue(shader.contains("uniform float uHasBackdrop"))
        val branch = shader.substringAfter("if (uHasBackdrop < 0.5) {\n                // Same material")
            .substringBefore("/* 球内：液态玻璃")
        assertTrue(branch.contains("drawShell(float3(0.0), q, r, 1.0)"))
        assertTrue(branch.contains("underSphere(p)"))
        assertFalse(branch.contains("uTex.eval"))
        assertTrue(branch.contains("return half4"))
    }

    @Test fun photoLessModeDoesNotPretendToRefractMissingText() {
        val dim = GlassShader.FRAGMENT.substringAfter("half4 dimLayer(float2 p)")
            .substringBefore("half4 underSphere")
        val noPhotoReturn = dim.indexOf("if (uHasBackdrop < 0.5)")
        assertTrue(noPhotoReturn >= 0)
        assertTrue(noPhotoReturn < dim.indexOf("waterRipple(p"))
        assertTrue(noPhotoReturn < dim.indexOf("uTex.eval"))
    }

    @Test fun realOverlayAndPreviewHaveExactlyOneRenderer() {
        for (name in listOf("ui/overlay/OrbOverlayLayer.kt", "ui/OrbTunePage.kt")) {
            val text = source(name)
            assertFalse(Regex("(?<![A-Za-z])GlassOrb\\(").containsMatchIn(text))
            assertFalse(text.contains("orb.liquidOn"))
            assertTrue(text.contains("LiquidGlassOrb("))
        }
        assertFalse(java.io.File("src/main/kotlin/com/hyperboom/ui/overlay/GlassOrb.kt").exists())
    }

    @Test fun oldFlagsCannotSuppressTheUnifiedOrbAndOldSwitchesAreGone() {
        val prefs = source("core/OrbPrefs.kt")
        for (name in listOf("orb_glass_on", "orb_chroma_on", "orb_liquid_on")) {
            assertFalse(prefs.contains("getBoolean(\"$name\""))
        }
        val page = source("ui/OrbTunePage.kt")
        assertFalse(page.contains("title = \"玻璃球体与白晕\""))
        assertFalse(page.contains("title = \"球外彩光\""))
        assertFalse(page.contains("title = \"球内液态折射\""))
        assertTrue(page.contains("checked = p.waveEnabled"))
    }

    @Test fun photoLessShellHasVisibleRimAndHighlightRatherThanOnlyDim() {
        assertTrue(OrbShellAppearance.alpha(0.96f, 0f, 0f) > 0.6f)
        assertTrue(OrbShellAppearance.alpha(-0.42f, -0.52f, 0f) > 0.4f)
        assertEquals(0f, OrbShellAppearance.alpha(1.25f, 0f, 0f), 0f)
        assertEquals(0f, OrbShellAppearance.alpha(1.25f, 1.25f, 0.5f), 0f)
    }

    @Test fun sameShellRetainsTheSoftReleaseEdge() {
        assertEquals(0f, OrbShellAppearance.alpha(1.10f, 0f, 0f), 0f)
        assertTrue(OrbShellAppearance.alpha(1.10f, 0f, 0.5f) > 0.001f)
        for (i in -150..150) {
            val a = OrbShellAppearance.alpha(i / 100f, 0.3f, 0.4f)
            assertTrue(a in 0f..1f)
        }
    }

    @Test fun noNewCapturePollingOrFrameLoopIsIntroducedByTheRenderer() {
        val renderer = source("ui/overlay/LiquidGlassOrb.kt")
        assertFalse(renderer.contains("while (true)"))
        assertFalse(renderer.contains("withFrameNanos"))
        assertFalse(renderer.contains("captureNow("))
        assertFalse(renderer.contains("screenshot("))
        assertTrue(renderer.contains("if (!ballVisible && !hasWaves) return@Canvas"))
    }
}
