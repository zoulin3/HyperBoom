package com.hyperboom.ui.overlay

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp

/**
 * 浮层用的矢量图标。
 *
 * 为什么不用 material-icons-extended：那一个依赖会给 APK 加 ~4MB，
 * 而这里总共只需要几个图形。用 Canvas 手画，体积为零、还能随主题调粗细。
 */
object BoomIconKind {
    const val SEARCH = 0
    const val DICT = 1
    const val SPLIT = 2
    const val SHARE = 3
    const val COPY = 4
    const val BACK = 5
    const val CLOSE = 6
    const val OPEN = 7
    const val INFO = 8
    const val RETRY = 9
    /** 三个点：「更多」。 */
    const val MORE = 10
    /** 提取链接。 */
    const val LINK = 11
    /** 提取邮箱。 */
    const val MAIL = 12
    /** 提取电话。 */
    const val PHONE = 13
    /** 地图。 */
    const val MAP = 14
    /** 日程。 */
    const val CALENDAR = 15
    /** 打开应用。 */
    const val APPS = 16
    /** 保存为文本。 */
    const val SAVE = 17
    /** 手写笔：进入编辑模式。 */
    const val PEN = 18
    /** 全选：带 A 的方框（照参考图）。 */
    const val SELECT_ALL = 19
    /** 菜刀：把选中的词斩成单字（照参考图，不是剪刀）。 */
    const val CLEAVER = 20
}

@Composable
fun BoomIcon(
    kind: Int,
    tint: Color,
    modifier: Modifier = Modifier,
    strokeWidth: Float = 1.9f,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val sw = strokeWidth.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round)
        when (kind) {
            BoomIconKind.SEARCH -> {
                drawCircle(
                    color = tint,
                    radius = w * 0.30f,
                    center = Offset(w * 0.44f, h * 0.44f),
                    style = stroke,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.66f, h * 0.66f),
                    end = Offset(w * 0.86f, h * 0.86f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
            }
            BoomIconKind.DICT -> {
                val path = Path().apply {
                    moveTo(w * 0.12f, h * 0.24f)
                    quadraticTo(w * 0.32f, h * 0.16f, w * 0.50f, h * 0.28f)
                    quadraticTo(w * 0.68f, h * 0.16f, w * 0.88f, h * 0.24f)
                    lineTo(w * 0.88f, h * 0.80f)
                    quadraticTo(w * 0.68f, h * 0.72f, w * 0.50f, h * 0.84f)
                    quadraticTo(w * 0.32f, h * 0.72f, w * 0.12f, h * 0.80f)
                    close()
                }
                drawPath(path, tint, style = stroke)
                drawLine(
                    color = tint,
                    start = Offset(w * 0.50f, h * 0.28f),
                    end = Offset(w * 0.50f, h * 0.84f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
            }
            BoomIconKind.SPLIT -> {
                drawRect(
                    color = tint,
                    topLeft = Offset(w * 0.14f, h * 0.28f),
                    size = Size(w * 0.26f, h * 0.44f),
                    style = stroke,
                )
                drawRect(
                    color = tint,
                    topLeft = Offset(w * 0.60f, h * 0.28f),
                    size = Size(w * 0.26f, h * 0.44f),
                    style = stroke,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.50f, h * 0.14f),
                    end = Offset(w * 0.50f, h * 0.86f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
            }
            BoomIconKind.SHARE -> {
                drawCircle(tint, w * 0.09f, Offset(w * 0.76f, h * 0.20f), style = stroke)
                drawCircle(tint, w * 0.09f, Offset(w * 0.24f, h * 0.50f), style = stroke)
                drawCircle(tint, w * 0.09f, Offset(w * 0.76f, h * 0.80f), style = stroke)
                drawLine(
                    color = tint,
                    start = Offset(w * 0.32f, h * 0.45f),
                    end = Offset(w * 0.68f, h * 0.25f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.32f, h * 0.55f),
                    end = Offset(w * 0.68f, h * 0.75f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
            }
            BoomIconKind.COPY -> {
                drawRect(
                    color = tint,
                    topLeft = Offset(w * 0.18f, h * 0.18f),
                    size = Size(w * 0.44f, h * 0.44f),
                    style = stroke,
                )
                drawRect(
                    color = tint,
                    topLeft = Offset(w * 0.38f, h * 0.38f),
                    size = Size(w * 0.44f, h * 0.44f),
                    style = stroke,
                )
            }
            BoomIconKind.BACK -> {
                drawLine(
                    color = tint,
                    start = Offset(w * 0.62f, h * 0.20f),
                    end = Offset(w * 0.32f, h * 0.50f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.32f, h * 0.50f),
                    end = Offset(w * 0.62f, h * 0.80f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
            }
            BoomIconKind.CLOSE -> {
                drawLine(
                    color = tint,
                    start = Offset(w * 0.26f, h * 0.26f),
                    end = Offset(w * 0.74f, h * 0.74f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.74f, h * 0.26f),
                    end = Offset(w * 0.26f, h * 0.74f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
            }
            BoomIconKind.OPEN -> {
                drawRect(
                    color = tint,
                    topLeft = Offset(w * 0.16f, h * 0.30f),
                    size = Size(w * 0.46f, h * 0.46f),
                    style = stroke,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.50f, h * 0.50f),
                    end = Offset(w * 0.84f, h * 0.16f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.60f, h * 0.16f),
                    end = Offset(w * 0.84f, h * 0.16f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.84f, h * 0.16f),
                    end = Offset(w * 0.84f, h * 0.40f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
            }
            BoomIconKind.INFO -> {
                drawCircle(tint, w * 0.34f, Offset(w * 0.5f, h * 0.5f), style = stroke)
                drawLine(
                    color = tint,
                    start = Offset(w * 0.50f, h * 0.44f),
                    end = Offset(w * 0.50f, h * 0.68f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
                drawCircle(tint, sw * 0.62f, Offset(w * 0.50f, h * 0.32f))
            }
            BoomIconKind.MORE -> {
                /*
                 * 三个点：等距、等大、实心。
                 *
                 * 之前「更多」是用文本 `\u22ef` 画的，字号和基线受字体影响，
                 * 在部分 ROM 上会偏上／偏右，和两侧矢量图标对不齐。
                 * 改成和别的图标同一套坐标系里画，永远水平居中。
                 */
                val r = w * 0.075f
                drawCircle(tint, r, Offset(w * 0.22f, h * 0.50f))
                drawCircle(tint, r, Offset(w * 0.50f, h * 0.50f))
                drawCircle(tint, r, Offset(w * 0.78f, h * 0.50f))
            }
            BoomIconKind.LINK -> {
                /*
                 * 链条：两个 45° 的胶囊，一上一下错开、首尾相接。
                 * 用 rotate 在同一个坐标系里转，任何尺寸下都不会歪。
                 */
                val capW = w * 0.40f
                val capH = h * 0.19f
                val r = CornerRadius(capH / 2f, capH / 2f)
                rotate(degrees = -45f, pivot = Offset(w / 2f, h / 2f)) {
                    drawRoundRect(
                        color = tint,
                        topLeft = Offset(w * 0.12f, h * 0.30f),
                        size = Size(capW, capH),
                        cornerRadius = r,
                        style = stroke,
                    )
                    drawRoundRect(
                        color = tint,
                        topLeft = Offset(w * 0.48f, h * 0.51f),
                        size = Size(capW, capH),
                        cornerRadius = r,
                        style = stroke,
                    )
                }
            }
            BoomIconKind.MAIL -> {
                /* 信封：方框 + 从两个上角汇到中下部的折口。 */
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.12f, h * 0.26f),
                    size = Size(w * 0.76f, h * 0.48f),
                    cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
                    style = stroke,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.14f, h * 0.30f),
                    end = Offset(w * 0.50f, h * 0.56f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.50f, h * 0.56f),
                    end = Offset(w * 0.86f, h * 0.30f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
            }
            BoomIconKind.PHONE -> {
                /*
                 * 听筒：一条 45° 的弧 + 两端的小方块。
                 * 比正面视的"整只手机"更容易在 19dp 里认出来。
                 */
                rotate(degrees = -40f, pivot = Offset(w / 2f, h / 2f)) {
                    drawArc(
                        color = tint,
                        startAngle = 150f,
                        sweepAngle = 110f,
                        useCenter = false,
                        topLeft = Offset(w * 0.16f, h * 0.16f),
                        size = Size(w * 0.68f, h * 0.68f),
                        style = stroke,
                    )
                    drawRoundRect(
                        color = tint,
                        topLeft = Offset(w * 0.14f, h * 0.14f),
                        size = Size(w * 0.20f, h * 0.14f),
                        cornerRadius = CornerRadius(w * 0.05f, w * 0.05f),
                    )
                    drawRoundRect(
                        color = tint,
                        topLeft = Offset(w * 0.66f, h * 0.72f),
                        size = Size(w * 0.20f, h * 0.14f),
                        cornerRadius = CornerRadius(w * 0.05f, w * 0.05f),
                    )
                }
            }
            BoomIconKind.MAP -> {
                /* 定位针：一个水滴形 + 内部圆孔，底部再压一条地面线。 */
                val path = Path().apply {
                    moveTo(w * 0.50f, h * 0.14f)
                    cubicTo(w * 0.80f, h * 0.14f, w * 0.84f, h * 0.44f, w * 0.50f, h * 0.88f)
                    cubicTo(w * 0.16f, h * 0.44f, w * 0.20f, h * 0.14f, w * 0.50f, h * 0.14f)
                    close()
                }
                drawPath(path, tint, style = stroke)
                drawCircle(tint, w * 0.10f, Offset(w * 0.50f, h * 0.40f), style = stroke)
            }
            BoomIconKind.CALENDAR -> {
                /* 日历：外框 + 上沿分隔线 + 两个挂环 + 一个日期点。 */
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.14f, h * 0.20f),
                    size = Size(w * 0.72f, h * 0.62f),
                    cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
                    style = stroke,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.14f, h * 0.38f),
                    end = Offset(w * 0.86f, h * 0.38f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.34f, h * 0.12f),
                    end = Offset(w * 0.34f, h * 0.28f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.66f, h * 0.12f),
                    end = Offset(w * 0.66f, h * 0.28f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
                drawCircle(tint, w * 0.055f, Offset(w * 0.36f, h * 0.60f))
                drawCircle(tint, w * 0.055f, Offset(w * 0.58f, h * 0.60f))
            }
            BoomIconKind.APPS -> {
                /* 九宫格：四个圆点，代表应用列表。 */
                val r = w * 0.085f
                drawCircle(tint, r, Offset(w * 0.30f, h * 0.30f))
                drawCircle(tint, r, Offset(w * 0.70f, h * 0.30f))
                drawCircle(tint, r, Offset(w * 0.30f, h * 0.70f))
                drawCircle(tint, r, Offset(w * 0.70f, h * 0.70f))
            }
            BoomIconKind.SAVE -> {
                /* 下载到磁盘：一条向下的箭头 + 底部托盘。 */
                drawLine(
                    color = tint,
                    start = Offset(w * 0.50f, h * 0.14f),
                    end = Offset(w * 0.50f, h * 0.58f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.30f, h * 0.40f),
                    end = Offset(w * 0.50f, h * 0.60f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.70f, h * 0.40f),
                    end = Offset(w * 0.50f, h * 0.60f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
                /* 托盘：两段竖线 + 一条横线。 */
                drawLine(
                    color = tint,
                    start = Offset(w * 0.20f, h * 0.66f),
                    end = Offset(w * 0.20f, h * 0.84f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.80f, h * 0.66f),
                    end = Offset(w * 0.80f, h * 0.84f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.20f, h * 0.84f),
                    end = Offset(w * 0.80f, h * 0.84f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
            }
            BoomIconKind.PEN -> {
                /*
                 * 铅笔（照参考图）。
                 *
                 * ## 2026-12-01 第三次改
                 *
                 * 参考图是一支**描边**铅笔：笔尖朝左下、笔杆朝右上，
                 * 笔杆右上角有金属箍（两道弧），笔尖是削出来的锥。
                 *
                 * 前两版都不对：第一版画空心平行四边形，用户说别扭；
                 * 第二版改成实心填充，与参考图的线稿风格相反。
                 * 参考图本身就是描边稿，所以回到描边，只是把结构画对。
                 *
                 * ## 骨架
                 *
                 * 整支铅笔沿 45° 对角线。定义两个关键量：
                 * - 轴线：从左下 `(0.16, 0.88)` 到右上 `(0.86, 0.20)`
                 * - 半宽：笔杆占轴两侧各 `0.085w`，笔尖收成尖
                 *
                 * 笔尖锥（削出来的那段）单独画出，与笔杆之间用一道横线隔开；
                 * 金属箍用两道与笔杆垂直的弧。
                 */
                val strokeWidth = sw

                /* 笔杆的两条边：沿轴线平移出上下两条平行线。 */
                val axisStart = Offset(w * 0.30f, h * 0.74f)
                val axisEnd = Offset(w * 0.84f, h * 0.20f)
                /* 沿轴方向的单位向量与其法向量。 */
                val dx = axisEnd.x - axisStart.x
                val dy = axisEnd.y - axisStart.y
                val len = kotlin.math.hypot(dx, dy).coerceAtLeast(1f)
                val ux = dx / len
                val uy = dy / len
                val nx = -uy
                val ny = ux
                val halfW = w * 0.085f
                /* 笔杆四个角。 */
                val p1 = Offset(axisStart.x + nx * halfW, axisStart.y + ny * halfW)
                val p2 = Offset(axisEnd.x + nx * halfW, axisEnd.y + ny * halfW)
                val p3 = Offset(axisEnd.x - nx * halfW, axisEnd.y - ny * halfW)
                val p4 = Offset(axisStart.x - nx * halfW, axisStart.y - ny * halfW)
                /* 笔杆轮廓（描边四边形）。 */
                val shaft = Path().apply {
                    moveTo(p1.x, p1.y)
                    lineTo(p2.x, p2.y)
                    lineTo(p3.x, p3.y)
                    lineTo(p4.x, p4.y)
                    close()
                }
                drawPath(
                    shaft,
                    tint,
                    style = Stroke(width = strokeWidth, join = StrokeJoin.Round),
                )

                /* 笔尖：从笔杆下端收成一个尖，尖端在左下。 */
                val tip = Offset(w * 0.14f, h * 0.90f)
                val nib = Path().apply {
                    moveTo(p4.x, p4.y)
                    lineTo(tip.x, tip.y)
                    lineTo(p1.x, p1.y)
                }
                drawPath(
                    nib,
                    tint,
                    style = Stroke(width = strokeWidth, join = StrokeJoin.Round),
                )

                /* 笔杆与笔尖的分界线：沿法向横穿笔杆。 */
                drawLine(
                    color = tint,
                    start = p4,
                    end = p1,
                    strokeWidth = strokeWidth,
                    cap = StrokeCap.Round,
                )

                /*
                 * 金属箍：靠近笔杆右上端的两道横线。
                 * 沿轴线往回退一点，再各画一条垂直于轴的线。
                 */
                fun band(atFraction: Float) {
                    val cx = axisEnd.x - ux * len * atFraction
                    val cy = axisEnd.y - uy * len * atFraction
                    drawLine(
                        color = tint,
                        start = Offset(cx + nx * halfW, cy + ny * halfW),
                        end = Offset(cx - nx * halfW, cy - ny * halfW),
                        strokeWidth = strokeWidth,
                        cap = StrokeCap.Round,
                    )
                }
                band(0.12f)
                band(0.24f)
            }
            BoomIconKind.SELECT_ALL -> {
                /*
                 * 全选（照参考图）：一个圆角方框，框内左下角一个「A」。
                 *
                 * 参考图里方框是描边、字符是实心，字符压在框的左下角，
                 * 框的右上角留白。这里按同样的相对位置画。
                 */
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.30f, h * 0.18f),
                    size = Size(w * 0.56f, h * 0.56f),
                    cornerRadius = CornerRadius(w * 0.08f),
                    style = stroke,
                )
                /*
                 * 字母 A：两条斜边 + 中间横杠。用线段而不是字符，
                 * 这样粗细跟着图标线宽走，不会因为字体渲染变糊。
                 */
                drawLine(tint, Offset(w * 0.12f, h * 0.84f), Offset(w * 0.26f, h * 0.56f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.26f, h * 0.56f), Offset(w * 0.40f, h * 0.84f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.19f, h * 0.74f), Offset(w * 0.33f, h * 0.74f), sw, StrokeCap.Round)
            }
            BoomIconKind.CLEAVER -> {
                /*
                 * 菜刀**不走这条自绘分支**。
                 *
                 * 用户要求用他给的那张图，所以工具条里直接显示
                 * `res/drawable/ic_cleaver.png`（见 FloatingActions 的 FlatKey）。
                 * 这里留一个兜底图形，防止别处误用 CLEAVER 时画不出东西。
                 */
                val bladeFallback = Path().apply {
                    moveTo(w * 0.28f, h * 0.30f)
                    lineTo(w * 0.62f, h * 0.30f)
                    lineTo(w * 0.62f, h * 0.70f)
                    lineTo(w * 0.28f, h * 0.70f)
                    close()
                }
                drawPath(bladeFallback, tint)
            }
            BoomIconKind.RETRY -> {
                drawArc(
                    color = tint,
                    startAngle = 40f,
                    sweepAngle = 280f,
                    useCenter = false,
                    topLeft = Offset(w * 0.18f, h * 0.18f),
                    size = Size(w * 0.64f, h * 0.64f),
                    style = stroke,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.74f, h * 0.14f),
                    end = Offset(w * 0.80f, h * 0.36f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}
