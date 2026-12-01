package com.hyperboom.capture.root

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.graphics.Rect
import android.os.HandlerThread
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject

object NodeDumpMain {
    @JvmStatic fun main(args: Array<String>) {
        val wantPkg = args.firstOrNull() ?: "com.tencent.mm"
        try {
            Looper.prepareMainLooper()
            val connectionType = Class.forName("android.app.IUiAutomationConnection")
            val connectionCtor = Class.forName("android.app.UiAutomationConnection").getDeclaredConstructor()
            val automationCtor = UiAutomation::class.java.getDeclaredConstructor(Looper::class.java, connectionType)
            val connect = UiAutomation::class.java
                .getDeclaredMethod("connectWithTimeout", Int::class.javaPrimitiveType, Long::class.javaPrimitiveType)
            val thread = HandlerThread("EtaNodeDump").apply { start() }
            val automation = automationCtor.newInstance(thread.looper, connectionCtor.newInstance()) as UiAutomation
            connect.invoke(automation, UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES, 2000L)
            val info = automation.serviceInfo
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            automation.serviceInfo = info
            System.err.println("flags=" + automation.serviceInfo.flags)
            val roots = mutableListOf<AccessibilityNodeInfo>()
            runCatching {
                automation.windows.forEach { w ->
                    val r = runCatching { w.root }.getOrNull()
                    if (r != null) {
                        val pkg = r.packageName?.toString().orEmpty()
                        val type = runCatching { w.type }.getOrDefault(-1)
                        System.err.println("window id=" + w.id + " type=" + type + " pkg=" + pkg)
                        if (pkg == wantPkg) roots.add(r)
                    }
                }
            }
            if (roots.isEmpty()) {
                runCatching { automation.rootInActiveWindow }.getOrNull()?.let { roots.add(it) }
            }
            var count = 0
            for (root in roots) walk(root, 0) { count++ }
            System.err.println("TOTAL=" + count)
            System.out.flush(); System.err.flush()
            Runtime.getRuntime().halt(0)
        } catch (t: Throwable) {
            t.printStackTrace()
            System.err.flush()
            Runtime.getRuntime().halt(1)
        }
    }

    private fun walk(node: AccessibilityNodeInfo, depth: Int, onNode: () -> Unit) {
        if (depth > 40) return
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val cls = node.className?.toString().orEmpty()
        val id = node.viewIdResourceName.orEmpty()
        val text = node.text?.toString().orEmpty().take(40)
        val desc = node.contentDescription?.toString().orEmpty().take(40)
        val interesting = id.isNotEmpty() || text.isNotEmpty() || desc.isNotEmpty() ||
            node.isClickable || node.isLongClickable || rect.top > 2200
        if (interesting) {
            val b = "" + rect.left + "," + rect.top + "," + rect.right + "," + rect.bottom
            val o = JSONObject()
                .put("d", depth).put("cls", cls.substringAfterLast('.')).put("id", id.substringAfter(":id/"))
                .put("t", text).put("desc", desc).put("b", b)
                .put("click", node.isClickable).put("long", node.isLongClickable)
                .put("vis", node.isVisibleToUser).put("en", node.isEnabled)
            println(o.toString())
            onNode()
        }
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            try { walk(c, depth + 1, onNode) } finally { runCatching { c.recycle() } }
        }
    }
}
