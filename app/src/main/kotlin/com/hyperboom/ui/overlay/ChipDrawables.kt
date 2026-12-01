package com.hyperboom.ui.overlay

import androidx.compose.ui.graphics.Color
import com.hyperboom.core.BoomLog

/**
 * 把 9-patch 的**主体颜色**换掉，形状、圆角、投影、九宫格拉伸全部保留。
 *
 * ## 为什么不能只调 Drawable.setTintList()
 *
 * 第一版就是这么写的，结果用户报「选青瓷一点都没变」。
 * 根因：`NinePatchDrawable` 的绘制路径不保证走 `mTintFilter`
 * （它自己把 NinePatch 直接画到 Canvas 上），tint 对它可能是**静默无效**的 ——
 * 没有异常、没有警告，颜色就是不变。
 *
 * 改成自己逐像素着色再重建 NinePatchDrawable：结果只取决于我们算的颜色，
 * 不依赖框架对某种 Drawable 的 tint 支持程度，不可能悄悄失效。
 *
 * ## SRC_IN 语义
 *
 * 保留原 alpha，把 RGB 全部换成目标色 —— 主体（纯色块）变成方案色，
 * 边缘那圈半透明黑阴影也变成极淡的同色光晕（alpha 仅 3~12%），
 * 在深灰面板上基本看不出来，比保留黑阴影更干净。
 */
internal fun tintedNinePatch(
    res: android.content.res.Resources,
    original: android.graphics.drawable.Drawable,
    resId: Int,
    tint: androidx.compose.ui.graphics.Color,
): android.graphics.drawable.Drawable? {
    return runCatching {
        val bitmap = android.graphics.BitmapFactory.decodeResource(res, resId) ?: return@runCatching null
        val chunk = bitmap.ninePatchChunk ?: return@runCatching null
        val tinted = bitmap.copy(android.graphics.Bitmap.Config.ARGB_8888, true)
            ?: return@runCatching null
        val argb = android.graphics.Color.argb(
            (tint.alpha * 255).toInt(),
            (tint.red * 255).toInt(),
            (tint.green * 255).toInt(),
            (tint.blue * 255).toInt(),
        )
        val w = tinted.width
        val h = tinted.height
        val row = IntArray(w)
        for (y in 0 until h) {
            tinted.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val a = row[x] ushr 24 and 0xFF
                /* SRC_IN：alpha 不变，RGB 换成目标色。 */
                row[x] = a shl 24 or (argb and 0x00FFFFFF)
            }
            tinted.setPixels(row, 0, w, 0, y, w, 1)
        }
        val ninePatch = android.graphics.drawable.NinePatchDrawable(
            res,
            android.graphics.NinePatch(tinted, chunk, resId.toString()),
        )
        BoomLog.d("Chip", "tinted nine-patch res=$resId color=#%06X".format(argb and 0xFFFFFF))
        ninePatch
    }.getOrNull()
}

