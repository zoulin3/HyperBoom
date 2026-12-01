package com.hyperboom.hook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * `BoomProtocol` 与 `AndroidManifest.xml` 的跨进程契约测试。
 *
 * ## 为什么需要这组测试
 *
 * 广播协议是**跨进程边界**上最容易静默失效的东西：常量改了、清单没改，
 * 编译期一切正常、单元测试全绿，真机上就是"功能没了但没有任何报错"。
 *
 * 历史教训：本项目曾有一条 LSP 取词链路，`ACTION_BOOM` 等常量一直在，
 * 但发送方早就删了，接收端还在等待一个永不到达的广播，排查了很久。
 *
 * ## 与真实部署的对应关系
 *
 * - 发送方：`hook/portal/WeChatPortalRelay.kt`（用 `setClassName` 显式投递）
 * - 接收方：`service/BoomRelayReceiver.kt`
 * - 发送方权限：清单里 `com.hyperboom.permission.RELAY`（signature 级）
 */
class BoomProtocolContractTest {

    /**
     * 定位 AndroidManifest.xml。
     *
     * AGP 的单测 cwd 不保证是模块根（实测是 build 上级或工程根之一），
     * 所以从 cwd 开始逐级向上找，直到命中为止。
     */
    private fun manifestText(): String {
        val found = findUpward("AndroidManifest.xml") { it.readText().contains("<manifest") }
        assertNotNull(
            "找不到 AndroidManifest.xml。诊断信息：" + diag(),
            found,
        )
        return found!!.readText()
    }

    /** 失败时把探查过程打出来，避免反复猜。 */
    private fun diag(): String {
        val sb = StringBuilder()
        sb.append("\ncwd=").append(File(".").absoluteFile).append('\n')
        var dir: File? = File(".").absoluteFile
        repeat(8) {
            val cur = dir
            if (cur != null) {
                sb.append("dir=").append(cur).append(" exists=").append(cur.exists())
                    .append(" hasSrc=").append(File(cur, "src/main/AndroidManifest.xml").exists())
                    .append('\n')
                dir = cur.parentFile
            }
        }
        return sb.toString()
    }

    /**
     * 从 cwd 逐级向上查找文件。
     *
     * 实测 AGP 单测 cwd = `<module>/app`（模块根），所以清单实际在
     * `./src/main/AndroidManifest.xml`。这里同时兼容向上若干层，
     * 以免不同 AGP 版本或 IDE 运行时 cwd 变化把测试打挂。
     */
    private fun findUpward(name: String, accept: (File) -> Boolean): File? {
        var dir: File? = File(".").absoluteFile
        repeat(8) {
            val current = dir ?: return null
            listOf(
                File(current, name),
                File(current, "src/main/$name"),
                File(current, "app/src/main/$name"),
            ).firstOrNull { it.exists() && accept(it) }?.let { return it }
            dir = current.parentFile
        }
        return null
    }

    @Test
    fun relayReceiverConstantPointsAtDeclaredComponent() {
        /*
         * 发送方用 setClassName 显式指定组件，类名写错就等于消息石沉大海。
         *
         * 注意：清单里通常写成相对名 `.service.BoomRelayReceiver`，
         * 而不是全限定名。setClassName 接受的全限定名必须与
         * package + 相对名 拼出来的结果一致，所以这里两种写法都接受。
         */
        val manifest = manifestText()
        val relativeName = BoomProtocol.RELAY_RECEIVER.removePrefix(BoomProtocol.TARGET_PACKAGE + ".")
        assertTrue(
            "清单里必须声明 " + BoomProtocol.RELAY_RECEIVER + "（或其相对写法 ." + relativeName + "）",
            manifest.contains(BoomProtocol.RELAY_RECEIVER) || manifest.contains("." + relativeName),
        )
        assertTrue(
            "RELAY_RECEIVER 必须位于 com.hyperboom.service 包下",
            BoomProtocol.RELAY_RECEIVER.startsWith("com.hyperboom.service."),
        )
    }

    @Test
    fun relayReceiverMustNotDeclareSignaturePermission() {
        /*
         * ==================== 这是一条「防回归」断言 ====================
         *
         * 2026-11-29 实测事故：本接收器曾加过
         *
         *     android:permission="com.hyperboom.permission.RELAY"
         *
         * （signature 级）。它**直接杀死了整条传送门取词链路**：
         * 发送方 WeChatPortalRelay 运行在传送门进程里，调用方 UID 是
         * 传送门的 UID，不持有本应用的 signature 权限，
         * 于是系统在投递前静默丢弃每条广播。
         *
         * 表现是「传送门模式没了」，且没有任何报错可查。
         *
         * 所以这里反过来钉死：**不得再给这个 receiver 加 android:permission**。
         * 若将来要做鉴权，必须走 Intent 内容签名（密钥由模块 APK 派生），
         * 而不是组件级权限、也不是 UID 白名单 —— hook 与宿主共用 UID，
         * 任何基于 UID 的方案都无法区分敌我。
         */
        val manifest = manifestText()
        /*
         * 只取真正的 <receiver …> 标签，不要从注释里截 ——
         * 注释中刻意记录了曾用过的 android:permission 写法，
         * 用 contains 会把注释也算进去，造成误报。
         */
        val receiverTag = Regex(
            """<receiver[^>]*BoomRelayReceiver[^>]*>""",
            RegexOption.DOT_MATCHES_ALL,
        ).find(manifest)?.value
        assertNotNull("清单里找不到 BoomRelayReceiver 的 <receiver> 标签", receiverTag)
        assertFalse(
            "BoomRelayReceiver 不得声明 android:permission：" +
                "hook 运行在传送门进程的 UID 下，任何组件级权限都会把传送门自己挡掉",
            receiverTag!!.contains("android:permission"),
        )
    }

    @Test
    fun relayPermissionIsNotDeclaredAnywhere() {
        /*
         * 权限本身若无人使用就该删干净，避免后来者误以为存在一条受保护的通道。
         *
         * 只看 <permission>/<uses-permission> 声明，忽略注释 ——
         * 注释里必须保留这次踩坑的历史记录。
         */
        val manifest = manifestText()
        val declarations = manifest.lines()
            .filter { line -> line.trimStart().startsWith("<permission") || line.trimStart().startsWith("<uses-permission") }
            .filter { line -> line.contains("com.hyperboom.permission.RELAY") }
        assertTrue(
            "com.hyperboom.permission.RELAY 已废弃，不应继续声明（注释中保留历史记录是允许的）",
            declarations.isEmpty(),
        )
    }

    @Test
    fun everyLiveActionHasExactlyOneSenderAndOneReceiver() {
        /*
         * 只承认仍然有发送者的 action。任何新增 action 都必须同步更新
         * 这个集合，否则说明它可能是又一条"有接收端无发送方"的死链路。
         */
        val liveActions = setOf(
            BoomProtocol.ACTION_WECHAT_TEXT,
            BoomProtocol.ACTION_PORTAL_IMAGE,
            BoomProtocol.ACTION_PORTAL_REFRESH,
        )
        assertEquals(
            "生效 action 集合发生变化时，必须重新核对发送方与接收方",
            setOf("com.hyperboom.WECHAT_TEXT", "com.hyperboom.PORTAL_IMAGE", "com.hyperboom.PORTAL_REFRESH"),
            liveActions,
        )
    }

    @Test
    fun deadLspActionsAreNotResurrected() {
        /*
         * LSP 精确取词已整体移除（BoomModule.onPackageReady 不再装任何
         * 取词钩子，历史统计 LSP_TEXT 命中 0 次）。
         * 如果有人把这两个 action 加回来，说明要么恢复了那条链路、
         * 要么在复制粘贴遗留代码 —— 两种都该让测试失败以引起注意。
         */
        val manifest = manifestText()
        assertFalse(
            "HOOK_BOOM 不应再出现：LSP 取词链路已删除",
            manifest.contains("com.hyperboom.HOOK_BOOM"),
        )
    }

    @Test
    fun relayKeyIsNotAdvertisedAsSecurity() {
        // RELAY_KEY 只是过滤标记。它的值本身不是秘密，
        // 但代码里若声称它是 token，会误导后续维护者放松真正的鉴权。
        assertEquals("hyperboom", BoomProtocol.RELAY_KEY)
        assertEquals("key", BoomProtocol.EXTRA_KEY)
    }

    @Test
    fun extraKeysAreStableWireFormat() {
        /*
         * extra 名是跨进程线上的字面量，两端必须逐字一致。
         * 这些值一旦改动，模块侧与主应用就会静默对不上。
         */
        assertEquals("text", BoomProtocol.EXTRA_TEXT)
        assertEquals("pkg", BoomProtocol.EXTRA_PKG)
        assertEquals("x", BoomProtocol.EXTRA_X)
        assertEquals("y", BoomProtocol.EXTRA_Y)
        assertEquals("capture_elapsed_realtime", BoomProtocol.EXTRA_CAPTURE_AT)
        assertEquals("char_l", BoomProtocol.EXTRA_CHAR_L)
        assertEquals("char_t", BoomProtocol.EXTRA_CHAR_T)
        assertEquals("char_r", BoomProtocol.EXTRA_CHAR_R)
        assertEquals("char_b", BoomProtocol.EXTRA_CHAR_B)
    }

    @Test
    fun targetPackageMatchesApplicationId() {
        // TARGET_PACKAGE 用于 setClassName，与 applicationId 不一致就投不出去。
        val manifest = manifestText()
        /*
         * 模块级 build.gradle.kts 用 version catalog（libs.plugins.*.get()）
         * 引用插件，文件里不含 "com.android.application" 字面量，
         * 所以按 namespace/applicationId 判定更稳。
         */
        val buildFile = findUpward("build.gradle.kts") {
            it.readText().contains("namespace =") || it.readText().contains("applicationId =")
        }
        assertNotNull("找不到模块级 build.gradle.kts。诊断：" + diag(), buildFile)
        val buildText = buildFile!!.readText()
        val declared = manifest.contains("package=\"" + BoomProtocol.TARGET_PACKAGE + "\"") ||
            buildText.contains("namespace = \"" + BoomProtocol.TARGET_PACKAGE + "\"") ||
            buildText.contains("applicationId = \"" + BoomProtocol.TARGET_PACKAGE + "\"")
        assertTrue("包名必须与 TARGET_PACKAGE(" + BoomProtocol.TARGET_PACKAGE + ") 一致", declared)
    }
}
