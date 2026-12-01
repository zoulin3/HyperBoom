package com.hyperboom.hook.portal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * `WeChatPortalRelay` 发出的 Intent 必须具备的字段契约。
 *
 * ## 为什么用源码契约测试而不是直接跑 Intent
 *
 * `WeChatPortalRelay.deliver()` 是 `private`，且一进去就调
 * `context.sendBroadcast()` —— 需要真实的 Context 和 Android 运行时，
 * 在 JVM 单测里拿不到。而 Robolectric 不在本工程的依赖里。
 *
 * 所以这里退一步，对**源码文本**断言关键字段的存在性。这不是理想形态，
 * 但它能拦住真正会出事的那类回归：
 *
 * | 回归 | 后果 | 本测试能否拦住 |
 * |---|---|---|
 * | 漏掉 `setClassName` | 变成隐式广播，跨 UID 收不到 | ✅ |
 * | 漏掉 `EXTRA_KEY` | 接收端 `RELAY_KEY` 校验不过，静默丢弃 | ✅ |
 * | 漏掉 `FLAG_INCLUDE_STOPPED_PACKAGES` | 应用被杀后投递不到 | ✅ |
 * | 漏填区域（char_l/t/r/b） | 图片路径拿不到 bounds，直接 return | ✅ |
 *
 * 局限（诚实记录）：它拦不住"值填错了位置"这类语义错误。
 */
class WeChatPortalRelayContractTest {

    private fun source(): String {
        val file = findUpward("WeChatPortalRelay.kt")
        assertTrue(
            "找不到 WeChatPortalRelay.kt，起始目录=" + File(".").absolutePath,
            file != null,
        )
        return file!!.readText()
    }

    /**
     * 从 cwd 逐级向上查找文件。
     *
     * AGP 的单测 cwd 实测不是模块根（可能是 build 目录或其上级），
     * 硬编码相对路径会挂，所以向上找。
     */
    private fun findUpward(name: String): File? {
        var dir: File? = File(".").absoluteFile
        repeat(10) {
            val current = dir ?: return null
            listOf(
                File(current, name),
                File(current, "src/main/kotlin/com/hyperboom/hook/portal/$name"),
                File(current, "app/src/main/kotlin/com/hyperboom/hook/portal/$name"),
            ).firstOrNull { it.exists() }?.let { return it }
            dir = current.parentFile
        }
        return null
    }
    @Test
    fun relayAddressesTheReceiverExplicitly() {
        /*
         * 必须用 setClassName 显式寻址。
         *
         * 因为 ACTION_WECHAT_TEXT / ACTION_PORTAL_IMAGE 并不在清单的
         * intent-filter 里，隐式广播根本解析不到接收者。
         * 一旦有人删掉这行，功能会彻底静默失效。
         */
        val text = source()
        assertTrue("必须 setClassName 显式投递", text.contains("setClassName("))
        assertTrue("必须使用 RELAY_RECEIVER 常量", text.contains("BoomProtocol.RELAY_RECEIVER"))
        assertTrue("必须使用 TARGET_PACKAGE 常量", text.contains("BoomProtocol.TARGET_PACKAGE"))
    }

    @Test
    fun relayCarriesTheFilterKeyAndCoordinates() {
        val text = source()
        assertTrue("必须带 EXTRA_KEY", text.contains("BoomProtocol.EXTRA_KEY"))
        assertTrue("必须带 EXTRA_PKG", text.contains("BoomProtocol.EXTRA_PKG"))
        assertTrue("必须带 EXTRA_X", text.contains("BoomProtocol.EXTRA_X"))
        assertTrue("必须带 EXTRA_Y", text.contains("BoomProtocol.EXTRA_Y"))
        assertTrue(
            "必须带 EXTRA_CAPTURE_AT（接收端据此判断新鲜度）",
            text.contains("BoomProtocol.EXTRA_CAPTURE_AT"),
        )
    }

    @Test
    fun relayCarriesAllFourBoundsEdges() {
        /*
         * 图片路径依赖这四个边。少任何一个，接收端构造出的 Rect 就偏/空，
         * handlePortalImage 会直接 return —— 用户侧表现是"点了没反应"。
         */
        val text = source()
        listOf(
            "BoomProtocol.EXTRA_CHAR_L",
            "BoomProtocol.EXTRA_CHAR_T",
            "BoomProtocol.EXTRA_CHAR_R",
            "BoomProtocol.EXTRA_CHAR_B",
        ).forEach { assertTrue("必须带 $it", text.contains(it)) }
    }

    @Test
    fun relayFlagsAllowDeliveryToStoppedApp() {
        // 应用进程被杀后，没有这个 flag 广播就投不到，用户要手动打开 App 才恢复。
        val text = source()
        assertTrue(
            "必须带 FLAG_INCLUDE_STOPPED_PACKAGES",
            text.contains("FLAG_INCLUDE_STOPPED_PACKAGES"),
        )
        assertTrue(
            "应带 FLAG_RECEIVER_FOREGROUND 以降低延迟",
            text.contains("FLAG_RECEIVER_FOREGROUND"),
        )
    }

    @Test
    fun relayNeverCarriesABitmap() {
        /*
         * 设计约束：Bitmap 走不过 Binder（超过 1MB 直接 TransactionTooLarge）。
         * 图片路径只传**几何区域**，让主应用自己按区域重跑取词。
         * 有人图省事把 Bitmap 塞进 Intent 就会在真机上抛异常。
         */
        val text = source()
        assertFalse("不得传 Bitmap", text.contains("putExtra(android.graphics.Bitmap"))
        assertFalse("不得传 Parcelable Bitmap", text.contains("putParcelable"))
        assertTrue("文件头注释应继续声明只传几何", text.contains("GEOMETRY"))
    }

    @Test
    fun textDeliverDropsBlankInput() {
        // 空文本没有取词价值，还会让主应用弹一个空浮层。
        val text = source()
        assertTrue("deliverText 必须对空白文本提前返回", text.contains("isBlank()"))
        assertEquals(
            "两个 action 都要经 deliverText/deliverImage 出口",
            1,
            Regex("fun deliverText").findAll(text).count(),
        )
    }
}
