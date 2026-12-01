package com.hyperboom.capture

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import org.json.JSONObject

/** Synthetic Android Bundle/reflection probe. No screen, UiAutomation, Activity or service. */
object PortalRoutingProbeMain {
    class FixtureInjector(private val source: String) { fun getPkgName(): String = source }
    open class FixtureEvent(private val source: String, private val params: Map<String, Map<String, Any>>, private val coordinates: String?) {
        fun getInjectorToken(): FixtureInjector = FixtureInjector(source)
        fun getParams(key: String): Map<String, Any>? = params[key]
        fun getPropertyMap(): Map<String, String> = coordinates?.let { mapOf("coordinate" to it) } ?: emptyMap()
    }
    class InheritedFixture(source: String, params: Map<String, Map<String, Any>>, coordinates: String?) : FixtureEvent(source, params, coordinates)

    @JvmStatic
    fun main(args: Array<String>) {
        try {
            require(args.size == 1) { "output directory required" }
            var checks = 0
            fun passed(condition: Boolean, message: String) { check(condition) { message }; checks++ }
            fun textEvent(source: String, payload: Any, coordinates: String? = "150-350") = FixtureEvent(source, mapOf("text_pick" to mapOf("pick_mode" to payload)), coordinates)
            fun imageEvent(bundle: Bundle) = FixtureEvent(PortalRoutingPolicy.WECHAT, mapOf("image_pick" to mapOf("image_pick_mode" to bundle)), "150-350")
            val plain = NativePortalEventReader.read(textEvent(PortalRoutingPolicy.QQ, "QQ 原生文字\n第二行"), false)
            passed(plain?.source == PortalRoutingPolicy.QQ && plain.text == "QQ 原生文字\n第二行", "QQ text payload")
            passed(plain?.point?.x == 150f && plain.point?.y == 350f, "native coordinate fallback")
            val originalRect = Rect(100, 300, 900, 500)
            val bundle = Bundle().apply {
                putCharSequence("viewContent", " 微信\u00A0朋友圈正文 ")
                putParcelable("view_rect", originalRect)
                putParcelableArray("touch_points", arrayOf(PointF(160f, 360f)))
            }
            val text = NativePortalEventReader.read(textEvent(PortalRoutingPolicy.WECHAT, bundle), false)
            passed(text?.text == "微信 朋友圈正文", "native whitespace normalization")
            passed(text?.bounds == originalRect && text.bounds !== originalRect, "defensive content bounds copy")
            passed(text?.point?.x == 160f && text.point?.y == 360f, "native touch_points first")
            val alternate = Bundle().apply {
                putStringArray("apkParamList", arrayOf("unused", "miuiCE_native_text"))
                putCharSequence("native_text", "备用原生参数正文")
            }
            passed(NativePortalEventReader.read(textEvent(PortalRoutingPolicy.QQ, alternate), false)?.text == "备用原生参数正文", "native apkParamList")
            val inherited = InheritedFixture(PortalRoutingPolicy.QQ, mapOf("text_pick" to mapOf("pick_mode" to "继承方法可读取")), "150-350")
            passed(NativePortalEventReader.read(inherited, false)?.text == "继承方法可读取", "inherited native reflection methods")
            passed(NativePortalEventReader.read(textEvent("ordinary.reader", "not a portal source"), false) == null, "native source whitelist")
            val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
            try {
                val image = Bundle().apply { putParcelable("view_rect", Rect(100, 300, 900, 900));putParcelable("viewBitmap", bitmap) }
                val result = NativePortalEventReader.read(imageEvent(image), true)
                passed(result?.image == true && result.text == null, "concrete native image evidence")
                passed(!bitmap.isRecycled && bitmap.width == 320, "native bitmap ownership unchanged")
                val other = Bundle().apply { putParcelable("view_rect", Rect(100, 300, 900, 900)) }
                passed(NativePortalEventReader.read(imageEvent(other), true) == null, "OTHER is not an image")
                val outside = Bundle().apply { putParcelable("view_rect", Rect(400, 600, 900, 900));putParcelable("viewBitmap", bitmap) }
                passed(NativePortalEventReader.read(imageEvent(outside), true) == null, "image evidence requires point hit")
            } finally { bitmap.recycle() }
            val bounds = CaptureBounds(100, 300, 900, 500)
            val now = SystemClock.elapsedRealtime()
            passed(PortalRoutingPolicy.matches(PortalRoutingPolicy.QQ, PortalRoutingPolicy.QQ, now, now, now, 150f, 350f, 850f, 480f, bounds), "same native text rectangle at either end")
            passed(!PortalRoutingPolicy.matches(PortalRoutingPolicy.WECHAT, PortalRoutingPolicy.WECHAT, now, now, now, 150f, 480f, 150f, 520f, bounds), "nearby picture cannot reuse text")
            passed(PortalRoutingPolicy.permitsOcr(PortalRoutingPolicy.WECHAT, false) && PortalRoutingPolicy.permitsOcr(PortalRoutingPolicy.QQ, false), "user requested native-app text OCR downgrade")
            passed(PortalRoutingPolicy.permitsOcr(PortalRoutingPolicy.QQ, true), "confirmed QQ image can use OCR")
            passed(!PortalRoutingPolicy.permitsNativeText("excluded_hold_control", false, bounds, emptyList(), 150f, 350f), "native relay does not bypass voice-control denial")
            val output = File(args[0]).apply { check(isDirectory || mkdirs()) }
            File(output, "native-portal-probe.json").writeText(JSONObject()
                .put("passed", true).put("checks", checks).put("type", "synthetic_android_bundle_and_reflection")
                .put("sources", "WeChat,QQ").put("noGui", true).put("noScreenCapture", true)
                .put("notManualEndToEnd", true).toString(2))
            println("PORTAL_NATIVE_PROBE_PASS checks=$checks sources=WeChat,QQ no_gui=true")
            System.out.flush()
            Runtime.getRuntime().halt(0)
        } catch (error: Throwable) {
            System.err.println("PORTAL_NATIVE_PROBE_FAILED ${error.javaClass.simpleName}: ${error.message}")
            error.printStackTrace()
            System.err.flush()
            Runtime.getRuntime().halt(1)
        }
    }
}
