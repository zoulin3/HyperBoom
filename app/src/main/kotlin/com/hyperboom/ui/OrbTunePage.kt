package com.hyperboom.ui

import android.graphics.Bitmap
import android.graphics.Canvas as ACanvas
import android.graphics.Color as AColor
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperboom.core.OrbPrefs
import com.hyperboom.ui.overlay.LiquidGlassOrb
import com.hyperboom.ui.overlay.OrbPreviewPlayback
import com.hyperboom.ui.overlay.WaveState
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.SliderPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import androidx.compose.foundation.shape.CircleShape
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 识别球参数（二级页）。
 *
 * ## 参数与 HTML 原型一一对应
 *
 * `demo/orb-glass.html` 里那 12 个滑杆全部在这里，默认值原样照搬；
 * 分组也一致：尺寸与外观 / 出场与退场 / 液态玻璃 / 水波纹 / 背景压暗 / 呼吸 / 手感。
 *
 * 少数几个"手感标定值"（阻尼比、渐隐指数、上撑系数）没做成滑杆 ——
 * 它们互相耦合，单独调会让组合自相矛盾，改它们请动
 * [OrbPrefs.Companion] 里的常量。
 *
 * ## 预览是真的液态玻璃
 *
 * 预览区自己画一页文章到 [Bitmap]，再喂给 [LiquidGlassOrb] 的 AGSL 着色器。
 * 所以球里看到的字是**真的被放大、折射、色散**过的，和真机同一份着色器。
 *
 * 按住球拖动 → 松手，能完整看到"从小到大 → 外扩 → 渐隐"的节奏。
 * 这条路径和真机浮层共用 [OrbSpring] / [WaveTimeline]，参数一处改、两处生效。
 */
@Composable
fun OrbTunePage(onBack: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { OrbPrefs(context) }
    var revision by remember { mutableIntStateOf(0) }
    var shape by remember { mutableStateOf(prefs.shape) }
    // snapshot 里已经带 shape，选样式时 bump revision 让预览立刻重建。
    val p = remember(revision, shape) { prefs.snapshot().copy(shape = shape) }

    val topSpace = rememberStatusBarHeight() + TOPBAR_HEIGHT
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val listState = rememberLazyListState()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.surface),
    ) {
        PageColumn(
            title = "识别球参数",
            listState = listState,
            topSpace = topSpace,
            bottomSpace = bottomInset + 8.dp,
        ) {
            item { SmallTitle(text = "实时预览") }
            item {
                Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    OrbPreviewStage(p)
                    Text(
                        text = "统一使用液态识别球。没有可用截图时保留相同球体与动画，仅暂停文字折射和水波采样；不会切回旧球。",
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )

                }
            }

            // ------------------------------------------------------ 球体样式
            item { SmallTitle(text = "球体样式") }
            item {
                Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    /*
                     * 只换形状，不换材质。
                     *
                     * 三个选项共用同一套折射/色散/高光/水波代码，差别只在外轮廓
                     * 的起伏幅度与公式 —— 所以切换时球里的成像不会变，
                     * 变的只是"边缘画成什么样"。
                     *
                     * 点一下上面的预览就会跟着变（p 里带着 shape，revision 会重建）。
                     */
                    com.hyperboom.core.OrbShape.entries.forEach { entry ->
                        BasicComponent(
                            title = entry.label,
                            summary = if (shape == entry) "当前使用" else entry.summary,
                            onClick = {
                                shape = entry
                                prefs.shape = entry
                                revision++
                            },
                            endActions = {
                                if (shape == entry) {
                                    Box(
                                        modifier = Modifier
                                            .size(10.dp)
                                            .clip(CircleShape)
                                            .background(MiuixTheme.colorScheme.primary),
                                    )
                                }
                            },
                        )
                    }
                }
            }

            // ------------------------------------------------------ 尺寸与外观
            item { SmallTitle(text = "尺寸与外观") }
            item {
                Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    SliderPreference(
                        title = "球体直径",
                        summary = "识别球大小",
                        value = p.sizeDp.coerceIn(40f, 180f),
                        valueRange = 40f..180f,
                        steps = 0,
                        valueText = "${p.sizeDp.toInt()} dp",
                        onValueChange = { prefs.sizeDp = it; revision++ },
                        onValueChangeFinished = { },
                    )
                    SliderPreference(
                        title = "球内乳白",
                        summary = "0 接近透明玻璃，越大越白",
                        value = p.milky,
                        valueRange = 0f..0.8f,
                        steps = 0,
                        valueText = String.format("%.2f", p.milky),
                        onValueChange = { prefs.milky = it; revision++ },
                        onValueChangeFinished = { },
                    )

                }
            }

            // ------------------------------------------------------ 出场与退场
            item { SmallTitle(text = "出场与退场") }
            item {
                Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    SliderPreference(
                        title = "出现时长",
                        summary = "识别球长出的时间",
                        value = p.growDur,
                        valueRange = 0.10f..1.00f,
                        steps = 0,
                        valueText = String.format("%.2f s", p.growDur),
                        onValueChange = { prefs.growDur = it; revision++ },
                        onValueChangeFinished = { },
                    )
                    SliderPreference(
                        title = "松手扩开",
                        summary = "松手后放大的倍数",
                        value = p.burst,
                        valueRange = 1.00f..1.60f,
                        steps = 0,
                        valueText = String.format("%.2f×", p.burst),
                        onValueChange = { prefs.burst = it; revision++ },
                        onValueChangeFinished = { },
                    )
                    SliderPreference(
                        title = "外扩时长",
                        summary = "松手后放大、淡出的时间",
                        value = p.burstDur,
                        valueRange = 0.10f..1.20f,
                        steps = 0,
                        valueText = String.format("%.2f s", p.burstDur),
                        onValueChange = { prefs.burstDur = it; revision++ },
                        onValueChangeFinished = { },
                    )
                }
            }

            // ------------------------------------------------------ 液态玻璃
            item { SmallTitle(text = "液态玻璃") }
            item {
                Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    SliderPreference(
                        title = "球内放大",
                        summary = "1.00 = 不放大，只折射",
                        value = p.zoom,
                        valueRange = 1f..2.8f,
                        steps = 0,
                        valueText = String.format("%.2f×", p.zoom),
                        onValueChange = { prefs.zoom = it; revision++ },
                        onValueChangeFinished = { },
                    )
                    SliderPreference(
                        title = "折射强度",
                        summary = "球缘折射的强度",
                        value = p.refraction,
                        valueRange = 0f..1f,
                        steps = 0,
                        valueText = String.format("%.2f", p.refraction),
                        onValueChange = { prefs.refraction = it; revision++ },
                        onValueChangeFinished = { },
                    )
                    SliderPreference(
                        title = "边缘色散",
                        summary = "边缘彩色偏移强度",
                        value = p.chroma,
                        valueRange = 0f..9f,
                        steps = 0,
                        valueText = String.format("%.1f", p.chroma),
                        onValueChange = { prefs.chroma = it; revision++ },
                        onValueChangeFinished = { },
                    )
                    SliderPreference(
                        title = "液态流动",
                        summary = "玻璃流动强度，0 为关闭",
                        value = p.flow,
                        valueRange = 0f..1f,
                        steps = 0,
                        valueText = String.format("%.2f", p.flow),
                        onValueChange = { prefs.flow = it; revision++ },
                        onValueChangeFinished = { },
                    )
                }
            }

            // ------------------------------------------------------ 水波纹
            item { SmallTitle(text = "水波纹") }
            item {
                Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    SwitchPreference(
                        title = "水波纹",
                        summary = "控制球外、长按和松手水波",
                        checked = p.waveEnabled,
                        onCheckedChange = { prefs.waveEnabled = it; revision++ },
                    )
                    SliderPreference(
                        title = "长按水波幅度",
                        summary = "长按水波强度，0 为关闭",
                        value = p.waveAmp,
                        valueRange = 0f..60f,
                        steps = 0,
                        valueText = p.waveAmp.toInt().toString(),
                        onValueChange = { prefs.waveAmp = it; revision++ },
                        onValueChangeFinished = { },
                    )
                    SliderPreference(
                        title = "松手水波幅度",
                        summary = "松手水波强度，0 为关闭",
                        value = p.releaseWaveRatio.coerceIn(0f, 0.8f),
                        valueRange = 0f..0.8f,
                        steps = 0,
                        valueText = "${(p.releaseWaveRatio * 100f).toInt()}% · ${String.format("%.1f", p.waveAmp * p.releaseWaveRatio)} px",
                        onValueChange = { prefs.releaseWaveRatio = it; revision++ },
                        onValueChangeFinished = { },
                    )
                    SliderPreference(
                        title = "长按水波范围",
                        summary = "长按水波覆盖范围",
                        value = p.waveRange,
                        valueRange = 1.5f..6f,
                        steps = 0,
                        valueText = String.format("%.1f×", p.waveRange),
                        onValueChange = { prefs.waveRange = it; revision++ },
                        onValueChangeFinished = { },
                    )
                    SliderPreference(
                        title = "长按水波时长",
                        summary = "长按水波持续时间",
                        value = p.waveDur,
                        valueRange = 0.10f..1.20f,
                        steps = 0,
                        valueText = String.format("%.2f s", p.waveDur),
                        onValueChange = { prefs.waveDur = it; revision++ },
                        onValueChangeFinished = { },
                    )
                    SliderPreference(
                        title = "松手水波速度",
                        summary = "水波扩散与起伏的快慢",
                        value = p.releaseSpeed,
                        valueRange = 0.30f..2.50f,
                        steps = 0,
                        valueText = String.format("%.2fx", p.releaseSpeed),
                        onValueChange = { prefs.releaseSpeed = it; revision++ },
                        onValueChangeFinished = { },
                    )
                    SliderPreference(
                        title = "松手水波波长",
                        summary = "越小波峰越密，越大越舒缓",
                        value = p.releaseWave,
                        valueRange = 0.50f..2.00f,
                        steps = 0,
                        valueText = String.format("%.2fx", p.releaseWave),
                        onValueChange = { prefs.releaseWave = it; revision++ },
                        onValueChangeFinished = { },
                    )
                }
            }

            // ------------------------------------------------------ 背景压暗
            item { SmallTitle(text = "背景压暗") }
            item {
                Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    SliderPreference(
                        title = "压暗强度",
                        summary = "长按时背景的暗度",
                        value = p.dim,
                        valueRange = 0f..0.75f,
                        steps = 0,
                        valueText = String.format("%.2f", p.dim),
                        onValueChange = { prefs.dim = it; revision++ },
                        onValueChangeFinished = { },
                    )
                }
            }

            // ------------------------------------------------------ 呼吸
            item { SmallTitle(text = "呼吸") }
            item {
                Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    SliderPreference(
                        title = "呼吸振幅",
                        summary = "按住时的大小起伏，0 为关闭",
                        value = p.beatAmp,
                        valueRange = 0f..0.08f,
                        steps = 0,
                        valueText = String.format("%.3f", p.beatAmp),
                        onValueChange = { prefs.beatAmp = it; revision++ },
                        onValueChangeFinished = { },
                    )
                    SliderPreference(
                        title = "呼吸周期",
                        summary = "一次呼吸的时间",
                        value = p.beatPeriod,
                        valueRange = 0.3f..3f,
                        steps = 0,
                        valueText = String.format("%.2f s", p.beatPeriod),
                        onValueChange = { prefs.beatPeriod = it; revision++ },
                        onValueChangeFinished = { },
                    )
                }
            }

            // ------------------------------------------------------ 手感
            item { SmallTitle(text = "手感") }
            item {
                Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    SliderPreference(
                        title = "跟手阻尼",
                        summary = "越小越跟手，越大越沉稳",
                        value = p.tau,
                        valueRange = 0.02f..0.25f,
                        steps = 0,
                        valueText = String.format("%.3f s", p.tau),
                        onValueChange = { prefs.tau = it; revision++ },
                        onValueChangeFinished = { },
                    )
                    SliderPreference(
                        title = "形变上限",
                        summary = "拖动时的最大拉伸",
                        value = p.stretchMax,
                        valueRange = 0f..0.35f,
                        steps = 0,
                        valueText = String.format("%.2f", p.stretchMax),
                        onValueChange = { prefs.stretchMax = it; revision++ },
                        onValueChangeFinished = { },
                    )
                    SliderPreference(
                        title = "形变速度除数",
                        summary = "越大越不容易拉长",
                        value = p.stretchDiv,
                        valueRange = 1200f..10000f,
                        steps = 0,
                        valueText = "${p.stretchDiv.toInt()} px/s",
                        onValueChange = { prefs.stretchDiv = it; revision++ },
                        onValueChangeFinished = { },
                    )
                }
            }
        }
    }
}

/**
 * Persistent text + sphere preview. The very same bitmap is painted underneath and
 * sampled by the shader, so neither the idle stage nor the space outside the sphere is empty.
 */
@Composable
private fun OrbPreviewStage(orb: OrbPrefs.Orb) {
    var stageSize by remember { mutableStateOf(IntSize.Zero) }
    var orbX by remember { mutableFloatStateOf(0f) }
    var orbY by remember { mutableFloatStateOf(0f) }
    var scale by remember { mutableFloatStateOf(1f) }
    var alpha by remember { mutableFloatStateOf(1f) }
    var releaseProgress by remember { mutableFloatStateOf(0f) }
    var playing by remember { mutableStateOf(false) }
    var previewHolding by remember { mutableStateOf(true) }
    var gestureKey by remember { mutableIntStateOf(0) }
    val currentGestureKey by rememberUpdatedState(gestureKey)
    val roundedForGesture = remember { intArrayOf(-1) }
    var waveState by remember { mutableStateOf(WaveState.NONE) }
    var releaseWaveState by remember { mutableStateOf(WaveState.NONE) }
    var wavesActive by remember { mutableStateOf(false) }
    val playback = remember { OrbPreviewPlayback(orb) }
    playback.updatePrefs(orb)
    val densityValue = LocalDensity.current.density

    // 预览底图跟随深浅色：浅色主题下必须换成浅底文章，否则看不出球的真实效果。
    val darkTheme = androidx.compose.foundation.isSystemInDarkTheme()
    // Static text is rendered once per size/density/theme, not repainted every frame.
    val backdrop = remember(stageSize, densityValue, darkTheme) {
        if (stageSize.width <= 0 || stageSize.height <= 0) null else
            Bitmap.createBitmap(stageSize.width, stageSize.height, Bitmap.Config.ARGB_8888)
                .also { paintArticle(it, densityValue, darkTheme) }
    }
    DisposableEffect(backdrop) {
        onDispose { backdrop?.recycle() }
    }

    LaunchedEffect(playing) {
        if (!playing) return@LaunchedEffect
        var last = 0L
        while (playback.isPlaying) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0.016f else
                    ((now - last) / 1_000_000_000f).coerceIn(0f, 0.05f)
                last = now
                playback.step(dt, bodyIsRound = roundedForGesture[0] == currentGestureKey)
                scale = playback.scale
                alpha = playback.alpha
                releaseProgress = playback.releaseProgress
                waveState = if (playback.pressWave.running()) WaveState(
                    playback.pressWave.front, playback.pressWave.amp, playback.pressWave.fade,
                ) else WaveState.NONE
                releaseWaveState = if (playback.releaseWave.running()) WaveState(
                    playback.releaseWave.front, playback.releaseWave.amp, playback.releaseWave.fade,
                ) else WaveState.NONE
                wavesActive = playback.pressWave.running() || playback.releaseWave.running()
            }
        }
        playing = false
        previewHolding = true
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(260.dp)
            .onSizeChanged { size ->
                stageSize = size
                if (orbX == 0f && orbY == 0f && size.width > 0) {
                    orbX = size.width * 0.52f
                    orbY = size.height * 0.55f
                }
            },
    ) {
        Canvas(
            Modifier.fillMaxSize().semantics {
                contentDescription = "预览正文：雨夜。雨点敲在铁皮雨棚上，声音是碎的。按住任意位置拖动，松手预览水波。"
            },
        ) {
            backdrop?.let { bitmap ->
                drawIntoCanvas { it.nativeCanvas.drawBitmap(bitmap, 0f, 0f, null) }
            }
        }
        LiquidGlassOrb(
            targetX = orbX,
            targetY = orbY,
            scale = scale,
            alpha = alpha,
            dim = 1f,
            backdrop = backdrop,
            wave = waveState,
            releaseWave = releaseWaveState,
            waveActive = wavesActive,
            previewSizeDp = orb.sizeDp,
            orbParams = orb,
            isHolding = previewHolding,
            gestureKey = gestureKey,
            onRoundComplete = { roundedForGesture[0] = gestureKey },
            releaseProgress = releaseProgress,
        )

        Box(
            modifier = Modifier.fillMaxSize().pointerInput(stageSize) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    orbX = down.position.x.coerceIn(0f, stageSize.width.toFloat())
                    orbY = down.position.y.coerceIn(0f, stageSize.height.toFloat())
                    gestureKey++
                    previewHolding = true
                    playback.press()
                    scale = 0f
                    alpha = 0f
                    releaseProgress = 0f
                    waveState = WaveState.NONE
                    releaseWaveState = WaveState.NONE
                    playing = true
                    try {
                        var pressed = true
                        while (pressed) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            pressed = change.pressed
                            if (pressed) {
                                orbX = change.position.x.coerceIn(0f, stageSize.width.toFloat())
                                orbY = change.position.y.coerceIn(0f, stageSize.height.toFloat())
                            }
                            change.consume()
                        }
                    } finally {
                        previewHolding = false
                        playback.release()
                    }
                }
            },
        )
        Text(
            text = "按住拖动 · 松手回圆后放大与水波",
            fontSize = 11.sp,
            color = Color(0x99FFFFFF),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
        )
    }
}

/** A real readable backdrop, directly on the dark preview stage; no white sample card. */
/**
 * 画出识别球背后的那页文章。
 *
 * [dark] 由主题决定：预览是"球压在一段真实文字上"的样子，深色主题下
 * 却垫着一块浅底文章，和球实际用起来完全不是一回事。所以这里跟着主题走。
 */
private fun paintArticle(bmp: Bitmap, density: Float, dark: Boolean = true) {
    val c = ACanvas(bmp)
    val top = if (dark) AColor.rgb(0x20, 0x24, 0x2B) else AColor.rgb(0xF7, 0xF8, 0xFB)
    val bottomColor = if (dark) AColor.rgb(0x2A, 0x2F, 0x38) else AColor.rgb(0xE9, 0xEC, 0xF2)
    val background = Paint().apply {
        shader = android.graphics.LinearGradient(
            0f, 0f, 0f, bmp.height.toFloat(),
            intArrayOf(top, bottomColor),
            null, android.graphics.Shader.TileMode.CLAMP,
        )
    }
    c.drawRect(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat(), background)
    val pad = 20f * density
    val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (dark) AColor.rgb(0xF4, 0xF6, 0xFB) else AColor.rgb(0x1A, 0x1D, 0x23)
        textSize = 20f * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val body = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (dark) AColor.rgb(0xCE, 0xD4, 0xDE) else AColor.rgb(0x39, 0x3F, 0x4A)
        textSize = 14f * density
    }
    val faint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (dark) AColor.rgb(0x93, 0x9C, 0xAB) else AColor.rgb(0x6B, 0x73, 0x80)
        textSize = 11f * density
    }
    c.drawText("雨夜 · 阅读片段", pad, 36f * density, title)
    c.drawText("真实文字背景 · 拖动查看折射", pad, 57f * density, faint)
    val maxWidth = (bmp.width - 2f * pad).coerceAtLeast(1f)
    val bottom = bmp.height - 38f * density
    var y = 88f * density
    for (line in ARTICLE_LINES) {
        var start = 0
        while (start < line.length) {
            if (y > bottom) return
            val remaining = line.substring(start)
            val count = body.breakText(remaining, true, maxWidth, null).coerceAtLeast(1)
            c.drawText(remaining.substring(0, count), pad, y, body)
            y += 22f * density
            start += count
        }
    }
}

private val ARTICLE_LINES = listOf(
    "雨点敲在铁皮雨棚上，声音是碎的。",
    "她把伞收了，站在门口抖了抖，",
    "水珠顺着伞骨滑下来，在水泥地上",
    "洇出一小片深色。",
    "巷子很窄，两侧的墙面上贴着被雨水",
    "泡软的招贴，字迹已经看不清了。",
    "他没有立刻说话，只是把手里那张",
    "折了四次的纸又展开。",
    "「你确定要现在说？」她问。",
    "「再晚就没有机会了。」",
)
