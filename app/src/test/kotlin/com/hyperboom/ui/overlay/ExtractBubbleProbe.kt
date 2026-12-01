package com.hyperboom.ui.overlay

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * 「提取胶囊」几何渲染器 —— 直接调主界面同一份 [ExtractBubbleGeometry]。
 *
 * ## 为什么现在改成共用算法
 * 之前这里是手抄的一份位置算法，主界面改了三轮（贴右沿 → 贴下沿 → 底框上方左对齐），
 * 这里一直停在第一轮，于是"测试全绿、真机还是歪的"。
 * 现在两边都走 [ExtractBubbleGeometry.compute]，图里看到的就是真机应该出现的。
 *
 * 图里画三样东西，方便肉眼核对三条几何事实：
 * 1. 灰底框（= 选区上下各外扩 FRAME_PAD）+ 选区里的灰条（模拟文字）；
 * 2. 工具条（骑在底框上沿）：胶囊列的底边必须落在它上方 [GAP_ABOVE_TOOLBAR] 处；
 * 3. 三颗竖排胶囊：左沿与底框左沿对齐，整列在底框上沿之上，不压选区。
 */
object ExtractBubbleProbe {

    /* 与 FloatingActions.kt 里的 dp 常量一一对应。 */
    private const val BUBBLE_W_DP = 104f
    private const val BUBBLE_H_DP = 36f
    private const val BUBBLE_GAP_DP = 8f
    private const val COLUMN_H_DP = BUBBLE_H_DP * 3f + BUBBLE_GAP_DP * 2f
    private const val ALIGN_SHIFT_DP = 2f
    private const val GAP_ABOVE_TOOLBAR_DP = 10f
    private const val MARGIN_DP = 4f
    private const val TOOLBAR_H_DP = 44f
    private const val FRAME_PAD = 60f

    fun render(
        out: File,
        selRect: FloatArray,
        screenW: Float = 1204f,
        screenH: Float = 1935f,
        density: Float = 3.25f,
        counts: Triple<Int, Int, Int> = Triple(3, 1, 0),
    ): File {
        val w = screenW.toInt()
        val h = screenH.toInt()
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)

        g.color = Color(0xF7F7F7)
        g.fillRect(0, 0, w, h)

        val left = selRect[0]
        val top = selRect[1]
        val right = selRect[2]
        val bottom = selRect[3]
        val bgLeft = left
        val bgTop = top - FRAME_PAD
        val bgBottom = bottom + FRAME_PAD
        val bgRight = right

        /* 底框 */
        g.color = Color(0xE3, 0xE3, 0xE6)
        g.fillRoundRect(
            bgLeft.toInt(), bgTop.toInt(),
            (bgRight - bgLeft).toInt(), (bgBottom - bgTop).toInt(), 30, 30,
        )
        g.color = Color(0xB5, 0xB5, 0xBA)
        g.stroke = BasicStroke(2f)
        g.drawRoundRect(
            bgLeft.toInt(), bgTop.toInt(),
            (bgRight - bgLeft).toInt(), (bgBottom - bgTop).toInt(), 30, 30,
        )

        /* 模拟选中文字 */
        g.color = Color(0x8A, 0x8A, 0x90)
        var ty = top + 6f
        while (ty < bottom - 10f) {
            g.fillRoundRect(
                (left + 12f).toInt(), ty.toInt(),
                ((right - left) * 0.62f).toInt(), 11, 5, 5,
            )
            ty += 26f
        }

        /* 工具条：骑在底框上沿（中心对齐上沿） */
        val toolbarH = TOOLBAR_H_DP * density
        val barY = bgTop - toolbarH / 2f
        val keyR = 18f * density
        var kx = bgLeft + 20f * density
        g.color = Color(0x21, 0x21, 0x24)
        repeat(6) {
            g.fillOval(kx.toInt(), (barY + toolbarH / 2f - keyR).toInt(), (keyR * 2).toInt(), (keyR * 2).toInt())
            kx += keyR * 2 + 10f * density
        }

        /*
         * ---- 胶囊列：与主界面同一份算法 ----
         *
         * 先按 counts 过滤：主界面现在只显示"真的识别到内容"的胶囊，
         * 渲染校验必须一样，否则图里三颗、真机两颗，校验就没意义了。
         */
        val items = listOf(
            Triple("link", "链接", counts.first),
            Triple("mail", "邮箱", counts.second),
            Triple("phone", "电话", counts.third),
        ).reversed().filter { it.third > 0 }  /* 倒序：最下面那颗是「链接」 */

        val visibleCount = items.size
        val columnH = if (visibleCount <= 0) {
            0f
        } else {
            (BUBBLE_H_DP * visibleCount + BUBBLE_GAP_DP * (visibleCount - 1)) * density
        }

        val place = ExtractBubbleGeometry.compute(
            selLeft = left,
            selTop = top,
            selRight = right,
            selBottom = bottom,
            originX = 0f,
            originY = 0f,
            availW = screenW,
            barY = barY,
            padPx = FRAME_PAD,
            bubbleWPx = BUBBLE_W_DP * density,
            columnHPx = columnH,
            alignShiftPx = ALIGN_SHIFT_DP * density,
            marginPx = MARGIN_DP * density,
            gapAboveToolbarPx = GAP_ABOVE_TOOLBAR_DP * density,
        )

        val bw = BUBBLE_W_DP * density
        val bh = BUBBLE_H_DP * density
        val bgap = BUBBLE_GAP_DP * density

        val font = Font("Noto Sans CJK SC", Font.PLAIN, (14f * density).toInt())
        g.font = font

        items.forEachIndexed { i, (_, label, n) ->
            val by = place.y + i * (bh + bgap)
            g.color = if (n > 0) Color(0x1A, 0x1A, 0x1A) else Color(0x66, 0x66, 0x6A)
            g.fillRoundRect(
                place.x.toInt(), by.toInt(), bw.toInt(), bh.toInt(),
                bh.toInt(), bh.toInt(),
            )
            g.color = Color(0x33, 0x33, 0x36)
            g.stroke = BasicStroke(1.5f)
            g.drawRoundRect(
                place.x.toInt(), by.toInt(), bw.toInt(), bh.toInt(),
                bh.toInt(), bh.toInt(),
            )
            g.color = Color.WHITE
            g.drawString(label, (place.x + 14f * density).toInt(), (by + bh * 0.68f).toInt())
            g.color = Color(0xC8, 0xC8, 0xCC)
            g.drawString("$n", (place.x + bw - 26f * density).toInt(), (by + bh * 0.68f).toInt())
        }

        /* 参考线：底框上沿 / 胶囊左沿，肉眼一眼能看出对齐情况 */
        g.color = Color(0x33, 0x99, 0xFF)
        g.stroke = BasicStroke(1f)
        g.drawLine(0, bgTop.toInt(), w, bgTop.toInt())
        g.color = Color(0xFF, 0x55, 0x55)
        g.drawLine(place.x.toInt(), 0, place.x.toInt(), h)
        g.color = Color(0x00, 0x99, 0x66)
        g.drawLine(bgLeft.toInt(), 0, bgLeft.toInt(), h)

        g.color = Color(0x44, 0x44, 0x48)
        g.drawString(
            "x=${place.x.toInt()} y=${place.y.toInt()} colH=${place.columnH.toInt()} " +
                "bgLeft=${bgLeft.toInt()} bgTop=${bgTop.toInt()} barY=${barY.toInt()}" +
                (if (place.clampedX) " [X夹紧]" else "") + (if (place.clampedY) " [Y夹紧]" else ""),
            16,
            (h - 24).toInt(),
        )

        ImageIO.write(img, "png", out)
        return out
    }
}
