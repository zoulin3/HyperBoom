package com.hyperboom.ui.overlay

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * 上排工具条 + 「提取」下拉菜单的离屏渲染器。
 *
 * ## 为什么单独做一个
 * 「提取」键是**新加的第 4 个左侧键**，最需要先确认的是：
 * 1. 一行 4 左 2 右还排得下、不挤（窄屏最容易出问题）；
 * 2. 弹层锚在键下方，不会盖住键本身、也不会跑出屏幕；
 * 3. 条数角标压住图标了吗、0 条时整体变灰是否明显。
 *
 * 这三点都是纯几何，用真机试一轮要装包 + 长按触发浮层，很慢。
 * 这里按真机的**同一套常量**画一遍即可判断。
 */
object FloatingActionRowProbe {

    /** 与 FloatingActions.kt 保持一致的常量（改了那里就要同步这里）。 */
    private const val KEY_SIZE = 36f
    private const val ICON_SIZE = 19f
    private const val KEY_GAP = 10f
    private const val H_PAD = 20f

    private val KEY_CHIP = Color(0x000000)
    private val KEY_CHIP_ACTIVE = Color(0x3D7EFF)
    private val KEY_EDGE = Color(255, 255, 255, 30)
    private val KEY_ICON = Color.WHITE

    /**
     * 渲染一张工具条 + 弹层的图。
     *
     * @param widthPx 面板宽度（按真机常见的 1080 逻辑宽，乘以 dp 密度前先给逻辑值）
     * @param scale   每 dp 多少像素
     * @param open     是否画出展开的提取菜单
     * @param counts   (链接, 邮箱, 电话) 条数，用来验证角标与灰态
     */
    fun render(
        out: File,
        widthDp: Float = 400f,
        scale: Float = 2.75f,
        open: Boolean = true,
        counts: Triple<Int, Int, Int> = Triple(2, 1, 0),
    ): File {
        val w = (widthDp * scale).toInt()
        val barH = (KEY_SIZE * scale).toInt()
        val menuH = if (open) (3 * 40f * scale).toInt() else 0
        val h = barH + menuH + (40f * scale).toInt()

        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)

        /* 浅色底，方便看纯黑圆底的边界。 */
        g.color = Color(0xF5F5F5)
        g.fillRect(0, 0, w, h)

        val r = (KEY_SIZE / 2f) * scale
        val cy = (KEY_SIZE / 2f) * scale + 8f

        /* ---- 左侧 4 个键：提取 / 搜索 / 词典 / 分词 ---- */
        var x = (H_PAD * scale) + r
        val leftKeys = listOf("extract", "search", "dict", "split")
        leftKeys.forEachIndexed { i, name ->
            val active = name == "split"
            drawKey(g, x, cy, r, if (active) KEY_CHIP_ACTIVE else KEY_CHIP, name, scale)
            /* 提取键画角标 */
            if (i == 0) {
                val total = counts.first + counts.second + counts.third
                if (total > 0) drawBadge(g, x, cy, r, total, scale)
            }
            x += r * 2 + KEY_GAP * scale
        }

        /* ---- 右侧 2 个键：分享 / 复制（贴右边距） ---- */
        var rx = w - (H_PAD * scale) - r
        val rightKeys = listOf("copy", "share")
        rightKeys.forEach { name ->
            drawKey(g, rx, cy, r, KEY_CHIP, name, scale)
            rx -= (r * 2 + KEY_GAP * scale)
        }

        /* ---- 弹层：锚在提取键（第一个键）正下方 ---- */
        if (open) {
            val keyLeft = (H_PAD * scale)
            val menuTop = KEY_SIZE * scale + 8f + (KEY_SIZE / 2f) * scale + 6f * scale
            val menuW = 176f * scale
            val itemH = 40f * scale

            g.color = Color(0x1A, 0x1A, 0x1A)
            val arc = 14f * scale
            g.fillRoundRect(
                keyLeft.toInt(), menuTop.toInt(), menuW.toInt(),
                (itemH * 3).toInt(), arc.toInt(), arc.toInt(),
            )

            val items = listOf(
                Triple("link", "链接", counts.first),
                Triple("mail", "邮箱", counts.second),
                Triple("phone", "电话", counts.third),
            )
            items.forEachIndexed { i, (icon, label, n) ->
                val iy = menuTop + itemH * i + itemH / 2f
                val enabled = n > 0

                /* 图标 */
                g.color = if (enabled) KEY_ICON else Color(255, 255, 255, 102)
                g.stroke = BasicStroke(1.9f * scale, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                drawGlyph(g, icon, keyLeft + 12f * scale + (ICON_SIZE / 2f) * scale * 0.8f, iy, (ICON_SIZE / 2f) * scale * 0.8f)

                /* 文字 */
                g.font = Font(Font.SANS_SERIF, Font.PLAIN, (13f * scale).toInt())
                g.color = Color(255, 255, 255, if (enabled) 255 else 115)
                val fm = g.fontMetrics
                g.drawString(label, keyLeft + 34f * scale, (iy + fm.ascent / 2f - 1f))

                /* 条数 */
                g.font = Font(Font.SANS_SERIF, Font.BOLD, (12f * scale).toInt())
                g.color = if (enabled) Color(0x7FB2FF) else Color(255, 255, 255, 77)
                val s = if (enabled) n.toString() else "—"
                val sw = g.fontMetrics.stringWidth(s)
                g.drawString(s, keyLeft + menuW - 12f * scale - sw, (iy + g.fontMetrics.ascent / 2f - 1f))
            }
        }

        g.dispose()
        out.parentFile?.mkdirs()
        ImageIO.write(img, "png", out)
        return out
    }

    private fun drawKey(g: java.awt.Graphics2D, cx: Float, cy: Float, r: Float, fill: Color, name: String, scale: Float) {
        g.color = fill
        g.fillOval((cx - r).toInt(), (cy - r).toInt(), (r * 2).toInt(), (r * 2).toInt())
        /* 12% 白描边：让纯黑圆在有底色的地方仍有边界。 */
        g.color = KEY_EDGE
        g.stroke = BasicStroke(1f * scale)
        g.drawOval((cx - r).toInt(), (cy - r).toInt(), (r * 2).toInt(), (r * 2).toInt())

        g.color = KEY_ICON
        g.stroke = BasicStroke(1.9f * scale, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        drawGlyph(g, name, cx, cy, (ICON_SIZE / 2f) * scale)
    }

    /** 画一个极简图标，只为看尺寸与位置是否合适。 */
    private fun drawGlyph(g: java.awt.Graphics2D, name: String, cx: Float, cy: Float, r: Float) {
        when (name) {
            "extract", "link" -> {
                /* 链条：两个斜圆角矩形 + 中间连线。 */
                g.drawLine(
                    (cx - r * 0.55f).toInt(), (cy + r * 0.55f).toInt(),
                    (cx + r * 0.55f).toInt(), (cy - r * 0.55f).toInt(),
                )
                g.drawRoundRect(
                    (cx - r * 0.78f).toInt(), (cy + r * 0.05f).toInt(),
                    (r * 0.85f).toInt(), (r * 0.6f).toInt(), (r * 0.5f).toInt(), (r * 0.5f).toInt(),
                )
                g.drawRoundRect(
                    (cx - r * 0.05f).toInt(), (cy - r * 0.78f).toInt(),
                    (r * 0.85f).toInt(), (r * 0.6f).toInt(), (r * 0.5f).toInt(), (r * 0.5f).toInt(),
                )
            }
            "mail" -> {
                g.drawRoundRect(
                    (cx - r * 0.8f).toInt(), (cy - r * 0.55f).toInt(),
                    (r * 1.6f).toInt(), (r * 1.1f).toInt(), (r * 0.2f).toInt(), (r * 0.2f).toInt(),
                )
                g.drawLine((cx - r * 0.8f).toInt(), (cy - r * 0.5f).toInt(), cx.toInt(), (cy + r * 0.1f).toInt())
                g.drawLine((cx + r * 0.8f).toInt(), (cy - r * 0.5f).toInt(), cx.toInt(), (cy + r * 0.1f).toInt())
            }
            "phone" -> {
                g.drawRoundRect(
                    (cx - r * 0.45f).toInt(), (cy - r * 0.85f).toInt(),
                    (r * 0.9f).toInt(), (r * 1.7f).toInt(), (r * 0.25f).toInt(), (r * 0.25f).toInt(),
                )
            }
            "search" -> {
                g.drawOval((cx - r * 0.7f).toInt(), (cy - r * 0.7f).toInt(), (r * 1.2f).toInt(), (r * 1.2f).toInt())
                g.drawLine(
                    (cx + r * 0.35f).toInt(), (cy + r * 0.35f).toInt(),
                    (cx + r * 0.85f).toInt(), (cy + r * 0.85f).toInt(),
                )
            }
            "dict" -> {
                g.drawRoundRect(
                    (cx - r * 0.75f).toInt(), (cy - r * 0.8f).toInt(),
                    (r * 1.5f).toInt(), (r * 1.6f).toInt(), (r * 0.15f).toInt(), (r * 0.15f).toInt(),
                )
                g.drawLine(cx.toInt(), (cy - r * 0.75f).toInt(), cx.toInt(), (cy + r * 0.75f).toInt())
            }
            "split" -> {
                g.drawLine((cx - r * 0.8f).toInt(), (cy - r * 0.4f).toInt(), (cx + r * 0.8f).toInt(), (cy - r * 0.4f).toInt())
                g.drawLine((cx - r * 0.8f).toInt(), (cy + r * 0.4f).toInt(), (cx + r * 0.8f).toInt(), (cy + r * 0.4f).toInt())
            }
            "share" -> {
                val xs = intArrayOf((cx - r * 0.6f).toInt(), (cx + r * 0.6f).toInt(), (cx + r * 0.6f).toInt())
                val ys = intArrayOf((cy - r * 0.6f).toInt(), (cy - r * 0.15f).toInt(), (cy + r * 0.6f).toInt())
                for (i in xs.indices) g.drawOval(xs[i] - 3, ys[i] - 3, 6, 6)
                g.drawLine(xs[0], ys[0], xs[1], ys[1])
                g.drawLine(xs[1], ys[1], xs[2], ys[2])
            }
            "copy" -> {
                g.drawRect((cx - r * 0.75f).toInt(), (cy - r * 0.75f).toInt(), (r * 0.95f).toInt(), (r * 0.95f).toInt())
                g.drawRect((cx - r * 0.25f).toInt(), (cy - r * 0.25f).toInt(), (r * 0.95f).toInt(), (r * 0.95f).toInt())
            }
        }
    }

    /** 右下角条数角标。 */
    private fun drawBadge(g: java.awt.Graphics2D, cx: Float, cy: Float, r: Float, total: Int, scale: Float) {
        val br = 7.5f * scale
        val bx = cx + r - 3f * scale
        val by = cy + r - 3f * scale
        g.color = Color(0xFF3B30)
        g.fillOval((bx - br).toInt(), (by - br).toInt(), (br * 2).toInt(), (br * 2).toInt())
        g.color = Color.WHITE
        g.font = Font(Font.SANS_SERIF, Font.BOLD, (9f * scale).toInt())
        val s = if (total > 9) "9+" else total.toString()
        val fm = g.fontMetrics
        g.drawString(s, bx - fm.stringWidth(s) / 2f, by + fm.ascent / 2f - 1f)
    }
}
