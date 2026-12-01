package com.hyperboom.capture.root

import com.hyperboom.capture.CaptureBounds
import com.hyperboom.capture.root.NodeCapturePolicy.Node
import org.junit.Assert.*
import org.junit.Test

/**
 * OCR 命中后用节点原文回填。
 *
 * 这些用例锁住两件事：
 * 1. 回填只在 OCR 裁剪框内挑段落，绝不把框外的标题栏/按钮卷进来；
 * 2. 段落内的锚点必须跟着触点走，不能又退回"整块中心"。
 */
class NodeTextFillTest {
    private val region = CaptureBounds(0, 200, 1000, 500)

    private fun line(id: Int, top: Int, text: String, pkg: String = "com.demo") =
        Node(id, CaptureBounds(20, top, 980, top + 60), text = text, className = "android.widget.TextView", packageName = pkg)

    @Test fun picksParagraphInsideRegionOnly() {
        val title = line(1, 10, "标题栏文字")
        val body = line(2, 240, "正文第一行")
        val body2 = line(3, 320, "正文第二行")
        val fill = NodeCapturePolicy.fill(listOf(title, body, body2), region, 500f, 260f, 2f, "com.demo")
        assertNotNull(fill)
        assertEquals(2, fill!!.id)
    }

    @Test fun ignoresOtherPackages() {
        val body = line(2, 240, "正文第一行")
        val foreign = line(3, 320, "别的应用文字", pkg = "com.other")
        val fill = NodeCapturePolicy.fill(listOf(body, foreign), region, 500f, 260f, 2f, "com.demo")
        assertEquals(2, fill!!.id)
    }

    @Test fun emptyRegionOrNoCandidatesReturnsNull() {
        val body = line(2, 240, "正文第一行")
        assertNull(NodeCapturePolicy.fill(listOf(body), CaptureBounds(0, 0, 0, 0), 10f, 10f, 2f, "com.demo"))
        assertNull(NodeCapturePolicy.fill(emptyList(), region, 500f, 260f, 2f, "com.demo"))
    }

    @Test fun paragraphKeepsDisplayOrderAndAnchorFollowsTouch() {
        val first = line(2, 240, "第一行")
        val second = line(3, 320, "第二行")
        val group = listOf(second, first)
        val (text, anchor) = NodeCapturePolicy.paragraphText(group, first, 40f, 260f, 200)!!
        assertEquals("第一行\n第二行", text)
        // 触点贴左边 → 锚点在第一行开头附近，而不是整块中心。
        assertTrue("anchor=$anchor", anchor <= 1)
    }

    @Test fun anchorOfLaterLineSkipsPrecedingLines() {
        val first = line(2, 240, "第一行")
        val second = line(3, 320, "第二行")
        val (_, anchor) = NodeCapturePolicy.paragraphText(listOf(first, second), second, 30f, 330f, 200)!!
        assertEquals(4, anchor)
    }

    @Test fun maxCharsTruncatesWithoutChangingOrder() {
        val long = line(2, 240, "字".repeat(300))
        val (text, _) = NodeCapturePolicy.paragraphText(listOf(long), long, 500f, 250f, 220)!!
        assertEquals(220, text.length)
    }

    @Test fun offsetInsideLineUsesHorizontalPosition() {
        val n = line(2, 240, "0123456789")
        assertEquals(0, NodeCapturePolicy.offsetIn(n, 20f, 250f))
        assertEquals(9, NodeCapturePolicy.offsetIn(n, 1000f, 250f))
        assertTrue(NodeCapturePolicy.offsetIn(n, 500f, 250f) in 4..5)
    }
}
