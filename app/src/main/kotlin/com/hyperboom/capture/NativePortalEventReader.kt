package com.hyperboom.capture

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.Rect
import android.os.Bundle
import java.lang.reflect.Method

/** Read the native ClientCatcherResult format without depending on Xposed or retaining pixels. */
internal object NativePortalEventReader {
    data class Captured(val source: String, val text: String?, val bounds: Rect?, val point: PointF?, val image: Boolean)

    private fun method(type: Class<*>, name: String, count: Int): Method? {
        var cls: Class<*>? = type
        while (cls != null) {
            val current = cls
            current.declaredMethods.firstOrNull { it.name == name && it.parameterCount == count }
                ?.let { it.isAccessible = true; return it }
            cls = current.superclass
        }
        return null
    }

    private fun call(owner: Any?, name: String, vararg args: Any?): Any? {
        owner ?: return null
        return method(owner.javaClass, name, args.size)?.invoke(owner, *args)
    }

    /** Read at the Binder listener, before native task/keyboard/presentation state gates. */
    fun readAny(event: Any?): Captured? = read(event, false) ?: read(event, true)

    fun sourceOf(event: Any?): String? {
        event ?: return null
        val injector = call(event, "getInjectorToken") ?: return null
        val source = call(injector, "getPkgName") as? String ?: return null
        return source.takeIf { PortalRoutingPolicy.supports(source) }
    }

    fun read(event: Any?, imageMode: Boolean): Captured? {
        event ?: return null
        // 257/258 carry control state, not a fresh text/image pick; never replay their payload.
        if ((call(event, "getPropertyMap") as? Map<*, *>)?.containsKey("observe_control_event") == true) return null
        val source = sourceOf(event) ?: return null
        val params = call(event, "getParams", if (imageMode) "image_pick" else "text_pick") as? Map<*, *> ?: return null
        val payload = params[if (imageMode) "image_pick_mode" else "pick_mode"]
        val bundle = payload as? Bundle
        val bounds = runCatching { (bundle?.getParcelable("view_rect") as? Rect)?.let { Rect(it) } }.getOrNull()?.takeUnless { it.isEmpty }
        val point = initialPoint(event, bundle)
        if (!imageMode) {
            val text = readText(payload)?.replace('\u00A0', ' ')?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return Captured(source, text, bounds, point, false)
        }
        bundle ?: return null
        // Inspect evidence only; do NOT copy/recycle a native Bitmap or download imgUrl.
        val bitmap = runCatching { bundle.getParcelable("viewBitmap") as? Bitmap }.getOrNull()
        val hasBitmap = bitmap != null && !bitmap.isRecycled && bitmap.width > 0 && bitmap.height > 0
        val hasUrl = !bundle.getString("imgUrl").isNullOrBlank()
        val geometry = bounds?.let { CaptureBounds(it.left, it.top, it.right, it.bottom) }
        val hit = point ?: bounds?.let { PointF(it.exactCenterX(), it.exactCenterY()) } ?: return null
        if (!PortalRoutingPolicy.imageEvidence(geometry, hit.x, hit.y, !hasBitmap && !hasUrl, hasBitmap, hasUrl)) return null
        return Captured(source, null, bounds, point, true)
    }

    private fun readText(payload: Any?): String? = when (payload) {
        is CharSequence -> payload.toString()
        is Bundle -> payload.getCharSequence("viewContent")?.toString()
            ?: payload.getStringArray("apkParamList")?.asSequence()
                ?.filter { it.startsWith("miuiCE_") }
                ?.mapNotNull { payload.getCharSequence(it.removePrefix("miuiCE_"))?.toString() }
                ?.firstOrNull { it.isNotBlank() }
        else -> null
    }

    private fun initialPoint(event: Any, bundle: Bundle?): PointF? {
        val first = runCatching { bundle?.getParcelableArray("touch_points")?.firstOrNull() as? PointF }.getOrNull()
        if (first != null && first.x.isFinite() && first.y.isFinite() && first.x >= 0f && first.y >= 0f) return PointF(first.x, first.y)
        val coordinate = (call(event, "getPropertyMap") as? Map<*, *>)?.get("coordinate") as? String ?: return null
        val match = Regex("^([0-9]+(?:\\.[0-9]+)?)-([0-9]+(?:\\.[0-9]+)?)$").matchEntire(coordinate) ?: return null
        val x = match.groupValues[1].toFloatOrNull() ?: return null
        val y = match.groupValues[2].toFloatOrNull() ?: return null
        return PointF(x, y).takeIf { x.isFinite() && y.isFinite() }
    }
}
