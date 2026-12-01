package com.hyperboom.ui.overlay

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import com.hyperboom.core.BoomLog
import com.hyperboom.core.OrbPrefs
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * One sphere/material for preview, warm gestures and cold starts.
 * No picture: the same shader draws its transparent shell without sampling a texture.
 * A missing screenshot must never switch to the former GlassOrb or hide the indicator.
 */
@Composable
internal fun LiquidGlassOrb(
    targetX: Float,
    targetY: Float,
    scale: Float,
    alpha: Float,
    dim: Float,
    backdrop: Bitmap?,
    wave: WaveState?,
    waveActive: Boolean,
    previewSizeDp: Float? = null,
    screenShift: Offset = Offset.Zero,
    releaseWave: WaveState? = null,
    orbParams: OrbPrefs.Orb? = null,
    isHolding: Boolean = true,
    gestureKey: Int = 0,
    onRoundComplete: () -> Unit = {},
    releaseProgress: Float = 0f,
) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val prefs = remember(context) { OrbPrefs(context) }
    val orb = orbParams ?: prefs.snapshot()
    val source = backdrop?.takeUnless { it.isRecycled }
    // Only 4 bytes of pixels, shared by this mounted renderer. Never presented as a screenshot.
    val emptyTexture = remember {
        BitmapShader(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }
    val sourceTexture = remember(source) {
        source?.let { runCatching { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }.getOrNull() }
    }
    val shader = remember {
        runCatching { RuntimeShader(GlassShader.FRAGMENT) }.getOrElse {
            BoomLog.w("LiquidGlass", "shader unavailable; same-shell compatibility drawing", it)
            null
        }
    }
    // Scoped to this renderer, not a permanent process-wide invisible/old-orb switch.
    var shaderFailed by remember { mutableStateOf(false) }
    val shaderPaint = remember(shader) { Paint().apply { this.shader = shader } }
    val body = rememberOrbBodyState(targetX, targetY, orb, isHolding, gestureKey, onRoundComplete)
    val radiusPx = (previewSizeDp ?: orb.sizeDp) * 0.5f * density
    val shadowBrush = rememberOrbShadowBrush(radiusPx)
    val glowBrush = rememberOrbReleaseGlow(radiusPx)
    val shadowClip = remember { Path() }
    // Allocated only on a real shader failure, NOT when the screenshot is missing.
    val compatibility = remember { lazy { SameShellCompatibility() } }
    val loggedVisibleFrame = remember(gestureKey) { booleanArrayOf(false) }

    LaunchedEffect(gestureKey, sourceTexture != null) {
        BoomLog.i("LiquidGlass", "unified orb hold=$gestureKey texture=${sourceTexture != null} shader=${shader != null}")
    }

    Canvas(Modifier.fillMaxSize()) {
        val ballVisible = scale > 0.001f && alpha > 0.003f
        val hasTexture = sourceTexture != null && source != null && !source.isRecycled
        val hasWaves = hasTexture && orb.waveEnabled && waveActive
        if (!ballVisible && !hasWaves) return@Canvas
        val drawAlpha = if (ballVisible) alpha else 0f
        val rippleR = radiusPx * maxOf(scale, if (ballVisible) 0f else 1f)
        val r = rippleR * body.breathScale
        val angle = body.rotationDegrees * (PI.toFloat() / 180f)
        val reach = OrbVisualGeometry.releaseReach(orb.waveRange, rippleR)

        if (shader != null && !shaderFailed) {
            val rendered = runCatching {
                shader.setInputBuffer("uTex", if (hasTexture) sourceTexture else emptyTexture)
                shader.setFloatUniform("uHasBackdrop", if (hasTexture) 1f else 0f)
                shader.setFloatUniform("uTexSize", if (hasTexture) source.width.toFloat() else 1f,
                    if (hasTexture) source.height.toFloat() else 1f)
                shader.setFloatUniform("uShift", screenShift.x, screenShift.y)
                shader.setFloatUniform("uBall", body.x, body.y)
                shader.setFloatUniform("uBallAxes", body.stretchX, body.stretchY)
                shader.setFloatUniform("uBallRotation", cos(angle), sin(angle))
                shader.setFloatUniform("uRippleR", rippleR)
                shader.setFloatUniform("uBallR", r)
                /*
                 * 外轮廓波浪幅度。
                 *
                 * 松手放大阶段线性收敛到 0：那时球正在化成一片柔光，
                 * 边缘还带着起伏会显得像在抽搐，收成完美正圆更干净。
                 * 长按/拖动/呼吸阶段保持默认值，也就是"水球"的常态。
                 */
                shader.setFloatUniform("uOutlineWave", OrbOutlineWave.amplitude(orb.shape, releaseProgress))
                /* 0 = 有机，1 = 三角，2 = 波浪。新增样式只要加一条枚举，这里按序号映射。 */
                shader.setFloatUniform(
                    "uOutlineWaveShape",
                    when (orb.shape) {
                        com.hyperboom.core.OrbShape.ORGANIC -> 0f
                        com.hyperboom.core.OrbShape.TRIANGLE -> 1f
                        com.hyperboom.core.OrbShape.WAVE -> 2f
                        com.hyperboom.core.OrbShape.CIRCLE -> 0f
                    },
                )
                shader.setFloatUniform("uBallA", drawAlpha)
                shader.setFloatUniform("uReleaseProgress", releaseProgress.coerceIn(0f, 1f))
                shader.setFloatUniform("uDim", dim * orb.dim)
                shader.setFloatUniform("uDimColor", 17f / 255f, 20f / 255f, 27f / 255f)
                shader.setFloatUniform("uZoom", orb.zoom)
                shader.setFloatUniform("uRefract", orb.refraction)
                shader.setFloatUniform("uChroma", orb.chroma)
                shader.setFloatUniform("uFlow", orb.flow)
                shader.setFloatUniform("uTime", body.timeSeconds)
                shader.setFloatUniform("uFront", wave?.front ?: 0f)
                shader.setFloatUniform("uRAmp", if (hasTexture && orb.waveEnabled) wave?.amp ?: 0f else 0f)
                shader.setFloatUniform("uRFade", if (hasTexture && orb.waveEnabled) wave?.fade ?: 0f else 0f)
                shader.setFloatUniform("uReleaseFront", OrbVisualGeometry.releaseFrontPx(
                    releaseWave?.front ?: 0f, orb.waveRange, reach, rippleR))
                shader.setFloatUniform("uReleaseReach", reach)
                shader.setFloatUniform("uReleaseAmp", if (hasTexture && orb.waveEnabled) releaseWave?.amp ?: 0f else 0f)
                shader.setFloatUniform("uReleaseFade", if (hasTexture && orb.waveEnabled) releaseWave?.fade ?: 0f else 0f)
                shader.setFloatUniform("uReleaseSpeed", orb.releaseSpeed)
                shader.setFloatUniform("uReleaseWave", orb.releaseWave)
                shader.setFloatUniform("uRRange", orb.waveRange)
                drawIntoCanvas { it.nativeCanvas.drawRect(0f, 0f, size.width, size.height, shaderPaint) }
            }
            if (rendered.isSuccess) {
                if (ballVisible && scale >= 0.35f && !loggedVisibleFrame[0]) {
                    loggedVisibleFrame[0] = true
                    BoomLog.d("LiquidGlass", "unified visible frame hold=$gestureKey scale=$scale alpha=$drawAlpha texture=$hasTexture")
                }
                return@Canvas
            }
            shaderFailed = true
            BoomLog.w("LiquidGlass", "shader draw failed; retain same-shell appearance", rendered.exceptionOrNull())
        }

        // Driver compatibility uses the same shell equation; no old glass/colored-halo style or switches.
        if (!ballVisible) return@Canvas
        val center = Offset(body.x - screenShift.x, body.y - screenShift.y)
        drawRect(Color(0xFF11141B).copy(alpha = (dim * orb.dim).coerceIn(0f, 0.85f)))
        drawOrbShadow(shadowBrush, radiusPx, center, scale * body.breathScale,
            body.stretchX, body.stretchY, body.rotationDegrees, drawAlpha, shadowClip)
        drawOrbReleaseGlow(glowBrush, radiusPx, center, scale * body.breathScale,
            body.stretchX, body.stretchY, body.rotationDegrees, releaseProgress, drawAlpha)
        compatibility.value.draw(this, center, r, body.stretchX, body.stretchY,
            body.rotationDegrees, releaseProgress, drawAlpha, orb.shape)
    }
}

/** Cached, identical material profile used only if RuntimeShader itself is unavailable. */
private class SameShellCompatibility {
    /* 13 个柔化档 × 3 种形状：缓存键 = slot * 8 + shapeOrdinal。 */
    private val images = arrayOfNulls<Bitmap>(13 * 8)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val destination = RectF()

    fun draw(scope: DrawScope, center: Offset, radius: Float, sx: Float, sy: Float,
        rotation: Float, progress: Float, alpha: Float,
        shape: com.hyperboom.core.OrbShape = com.hyperboom.core.OrbShape.DEFAULT) {
        val slot = (OrbReleaseFinish.amount(progress) * 12f).toInt().coerceIn(0, 12)
        val cacheKey = slot * 8 + shape.ordinal
        val image = images[cacheKey] ?: create(slot, shape).also { images[cacheKey] = it }
        val edge = radius * OrbShellAppearance.EXTENT
        destination.set(-edge, -edge, edge, edge)
        paint.alpha = (alpha.coerceIn(0f, 1f) * 255f).toInt()
        scope.drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            val count = native.save()
            native.translate(center.x, center.y)
            native.rotate(rotation)
            native.scale(sx, sy)
            native.drawBitmap(image, null, destination, paint)
            native.restoreToCount(count)
        }
    }

    private fun create(slot: Int, shape: com.hyperboom.core.OrbShape): Bitmap {
        val n = 192
        // Find a release progress with the requested softening; computed only when filling cache.
        var low = 0f
        var high = 0.5f
        repeat(12) {
            val mid = (low + high) / 2f
            if (OrbReleaseFinish.amount(mid) < slot / 12f) low = mid else high = mid
        }
        val progress = (low + high) / 2f
        val pixels = IntArray(n * n)
        for (y in 0 until n) for (x in 0 until n) {
            val qx = ((x + 0.5f) / n * 2f - 1f) * OrbShellAppearance.EXTENT
            val qy = ((y + 0.5f) / n * 2f - 1f) * OrbShellAppearance.EXTENT
            val a = (OrbShellAppearance.alpha(
                qx, qy, progress,
                OrbOutlineWave.amplitude(shape, progress),
                shape,
            ) * 255f)
            .toInt().coerceIn(0, 255)
            pixels[y * n + x] = (a shl 24) or 0xFFFFFF
        }
        return Bitmap.createBitmap(pixels, n, n, Bitmap.Config.ARGB_8888)
    }
}

internal data class WaveState(val front: Float, val amp: Float, val fade: Float) {
    companion object { val NONE = WaveState(0f, 0f, 0f) }
}
