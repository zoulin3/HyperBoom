package com.hyperboom.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 外轮廓改成水球后，**只有轮廓**可以变。
 *
 * 这些用例锁的就是这条边界：折射/色散/高光读到的量必须与改造前同量纲，
 * 否则"只改形态"就会悄悄变成"连材质一起改了"。
 */
class OrbOutlineWaveTest {

    private val fragment = GlassShader.FRAGMENT

    @Test
    fun `轮廓函数必须在不带波浪时精确退化为正圆`() {
        /*
         * amp = 0 时 outlineRadius 直接返回 1.0：
         * 球缘位置与旧实现完全一致，这是"可回退"的保证。
         */
        assertTrue(
            "amp<=0 必须提前返回 1.0，否则关掉波浪也回不到正圆",
            fragment.contains("if (amp <= 0.0001) { return 1.0; }"),
        )
    }

    @Test
    fun `折射与高光仍然使用球缘等于1的半径`() {
        // r2 必须由 r 派生（而不是继续用点积），否则 refraction 的 edge 与轮廓不同步。
        assertTrue("r2 必须来自 r*r", fragment.contains("float r2 = r * r;"))
        assertTrue("折射边缘仍按 r 计算", fragment.contains("float edge = 1.0 - z;"))
        assertTrue("球内采样仍用 r2 的立方根", fragment.contains("float z = sqrt(max(0.0, 1.0 - min(r2, 1.0)));"))
    }

    @Test
    fun `退场阶段波浪收敛为0`() {
        for (shape in com.hyperboom.core.OrbShape.entries) {
            val full = OrbOutlineWave.amplitude(shape)
            assertEquals(full, OrbOutlineWave.amplitude(shape, 0f), 1e-6f)
            assertEquals(0f, OrbOutlineWave.amplitude(shape, 1f), 1e-6f)
            val mid = OrbOutlineWave.amplitude(shape, 0.5f)
            assertTrue("$shape 必须单调收敛", mid <= full && mid >= 0f)
        }
    }

    @Test
    fun `正圆样式的幅度必须是0_才能精确退化成圆`() {
        assertEquals(0f, OrbOutlineWave.amplitude(com.hyperboom.core.OrbShape.CIRCLE), 0f)
        assertEquals(0f, OrbOutlineWave.amplitude(com.hyperboom.core.OrbShape.CIRCLE, 0.3f), 0f)
    }

    @Test
    fun `四个样式必须有各自不同的幅度`() {
        val circle = OrbOutlineWave.amplitude(com.hyperboom.core.OrbShape.CIRCLE)
        val triangle = OrbOutlineWave.amplitude(com.hyperboom.core.OrbShape.TRIANGLE)
        val organic = OrbOutlineWave.amplitude(com.hyperboom.core.OrbShape.ORGANIC)
        val wave = OrbOutlineWave.amplitude(com.hyperboom.core.OrbShape.WAVE)
        assertTrue("正圆必须是 0", circle == 0f)
        assertTrue("三角必须最大：棱角要靠大位移顶出来", triangle > organic)
        assertTrue("有机幅度要能看出来", organic > 0.02f)
        assertTrue("有机不能大到变形", organic < 0.06f)
        assertTrue("波浪要浅：它靠频率多取胜，不靠幅度", wave < organic)
        assertTrue("波浪也不能小到看不见", wave > 0.01f)
    }

    @Test
    fun `默认样式是有机`() {
        assertEquals(com.hyperboom.core.OrbShape.ORGANIC, com.hyperboom.core.OrbShape.DEFAULT)
        assertEquals(
            OrbOutlineWave.amplitude(com.hyperboom.core.OrbShape.ORGANIC),
            OrbOutlineWave.amplitude(0f),
            1e-6f,
        )
    }

    @Test
    fun `四种波形必须都在_各自的频率组合不能串味`() {
        /*
         * 有机 = 3+4（默认，整体偏圆）
         * 三角 = 单频 3 波 + 6 波收尖（三个顶点）
         * 波浪 = 9+13+21（原备份那一版"很多波浪"，浅而密）
         * 正圆 = 幅度 0，提前返回 1.0
         */
        assertTrue("有机必须用 3 波", fragment.contains("sin(3.0 * theta + uTime * 0.85"))
        assertTrue("有机必须叠 4 波", fragment.contains("sin(4.0 * theta - uTime * 1.10"))
        assertTrue("三角必须是 3 波单频", fragment.contains("sin(3.0 * theta - uTime * 0.55"))
        assertTrue("三角要有收尖项", fragment.contains("0.12 * sin(6.0 * theta + 1.3"))
        assertTrue("波浪必须用 9 波", fragment.contains("sin(9.0 * theta + uTime * 1.15"))
        assertTrue("波浪必须叠 13 波", fragment.contains("sin(13.0 * theta - uTime * 0.83"))
        assertTrue("波浪必须叠 21 波", fragment.contains("sin(21.0 * theta + uTime * 1.47"))
    }

    @Test
    fun `位移方向必须是内收_球不能涨出原外径`() {
        // outlineRadius 以 1.0 为基准，波浪系数乘进 1.0 而不是乘球半径，
        // 配合 main 里的 rho / outlineRadius，球缘始终 <= 原半径。
        assertTrue("位移必须写成内收：1.0 - amp*wave", fragment.contains("return 1.0 - amp * wave"))
        assertTrue(fragment.contains("float r = rho / max(outlineRadius(q), 1e-3);"))
    }

    @Test
    fun `幅度必须克制_不能把球变成花瓣`() {
        assertTrue("幅度 ${OrbOutlineWave.amplitude(com.hyperboom.core.OrbShape.ORGANIC)} 太大，球会被压变形", OrbOutlineWave.amplitude(com.hyperboom.core.OrbShape.ORGANIC) < 0.08f)
        assertTrue("幅度太小就看不出来", OrbOutlineWave.amplitude(com.hyperboom.core.OrbShape.ORGANIC) > 0.03f)
        // 越界输入不能产生负幅度（负值会让轮廓反向翻转）。
        assertEquals(0f, OrbOutlineWave.amplitude(2f), 1e-6f)
        assertEquals(OrbOutlineWave.amplitude(com.hyperboom.core.OrbShape.ORGANIC), OrbOutlineWave.amplitude(-1f), 1e-6f)
    }

    @Test
    fun `位移兜底壳与着色器同形状`() {
        // 位图壳也必须接受波浪幅度，否则无 GPU 的设备会退回正圆。
        assertTrue("OrbShellAppearance.alpha 必须接受 wave 参数",
            sourceOf("OrbShellAppearance.kt").contains("shape: com.hyperboom.core.OrbShape"))
    }

    private fun sourceOf(name: String): String {
        val path = java.io.File("src/main/kotlin/com/hyperboom/ui/overlay/$name")
        return if (path.exists()) path.readText() else ""
    }
}
