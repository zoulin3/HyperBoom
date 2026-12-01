package com.hyperboom.capture

/** Identity of content at DOWN. Window resizing and a native context menu are not app changes. */
internal data class PressContentWindow(
    val token: String, val packageName: String, val ownerUid: Int, val windowName: String,
    val bounds: CaptureBounds, val startedAt: Long, val activityToken: String?,
    val initiallyVisible: Set<String>,
)

/** Bounded, event-driven WMS metadata. A native menu may change focus, never the source UID. */
internal object PressContentWindowPolicy {
    private val header = Regex("(?m)^\\s*Window #\\d+ Window\\{([^ ]+) [^ ]+ ([^}]+)\\}:")
    private val owner = Regex("\\bmOwnerUid=(\\d+)[^\\r\\n]*?\\bpackage=([^\\s]+)")
    private val display = Regex("\\bmDisplayId=(\\d+)")
    private val type = Regex("\\bty=([A-Z_]+|[0-9]+)")
    private val frame = Regex("\\b(?:mFrame|frame)=\\[\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*]\\[\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*]")
    private val frameRect = Regex("\\b(?:mFrame|frame)=Rect\\(\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*-\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*\\)")
    private val handleFrame = Regex("(?:\\[|,\\s*)([0-9a-fA-F]+) [^,]+, frame=\\[Rect\\(\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*-\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*\\)\\].*?displayId=(\\d+)")
    private val parent = Regex("\\bm(?:ParentWindow|AttachedWindow)=Window\\{([^ ]+)")
    private val activity = Regex("\\bm(?:ActivityRecord|Token)=ActivityRecord\\{([^ ]+)")
    private val secure = Regex("\\bfl=[^\\r\\n]*\\bSECURE\\b")
    private val hexFlags = Regex("\\bfl=0x([0-9a-fA-F]+)")
    private val viewVisibility = Regex("\\bmViewVisibility=0x([0-9a-fA-F]+)\\b")
    private val zeroAlpha = Regex("(?:mShownAlpha|mAlpha|alpha)=0(?:\\.0+)?(?:[\\s}]|$)")
    private val nativePopupTypes = setOf("APPLICATION_PANEL", "APPLICATION_SUB_PANEL", "APPLICATION_ABOVE_SUB_PANEL",
        "APPLICATION_ATTACHED_DIALOG", "1000", "1002", "1003", "1005")
    private val contentTypes = setOf("BASE_APPLICATION", "APPLICATION", "1", "2")
    private data class Window(
        val token: String, val name: String, val packageName: String, val uid: Int, val display: Int,
        val type: String, val bounds: CaptureBounds?, val visible: Boolean, val secure: Boolean,
        val parent: String?, val activity: String?, val block: String,
    )
    data class Validation(val valid: Boolean, val reason: String?, val nativePopupBounds: List<CaptureBounds>,
        val nativePopupFocused: Boolean = false, val currentBounds: CaptureBounds? = null,
        val nativePopupTokens: Set<String> = emptySet())
    private fun fail(reason: String) = Validation(false, reason, emptyList())

    private fun windows(dump: String?): List<Window> {
        if (dump.isNullOrBlank() || dump.length > 2_000_000) return emptyList()
        val headers = header.findAll(dump).take(161).toList()
        if (headers.size > 160) return emptyList()
        val handles = handleFrame.findAll(dump).mapNotNull { m ->
            if (m.groupValues[6] != "0") null else m.groupValues[1] to CaptureBounds(
                m.groupValues[2].toInt(),m.groupValues[3].toInt(),m.groupValues[4].toInt(),m.groupValues[5].toInt())
        }.toMap()
        return headers.mapIndexed { index, h ->
            val block = dump.substring(h.range.first, headers.getOrNull(index+1)?.range?.first ?: dump.length)
            val own = owner.find(block)
            val f = frame.find(block) ?: frameRect.find(block)
            val bounds = if (f != null) CaptureBounds(f.groupValues[1].toInt(),f.groupValues[2].toInt(),
                f.groupValues[3].toInt(),f.groupValues[4].toInt()) else handles[h.groupValues[1]]
            val flags = hexFlags.find(block)?.groupValues?.get(1)?.toLongOrNull(16) ?: 0L
            val viewIsVisible = viewVisibility.find(block)?.groupValues?.get(1)?.toIntOrNull(16)?.let { it == 0 } ?: true
            // A surface can be obscured by our own secure feedback without the app leaving.
            val displayed = block.contains("isOnScreen=true") || block.contains("isVisible=true") ||
                block.contains("isVisibleRequestedOrAdding=true")
            Window(h.groupValues[1],h.groupValues[2].trim(),own?.groupValues?.get(2).orEmpty(),
                own?.groupValues?.get(1)?.toIntOrNull() ?: -1, display.find(block)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
                type.find(block)?.groupValues?.get(1).orEmpty(),bounds,
                block.contains("mHasSurface=true") && displayed && viewIsVisible && !zeroAlpha.containsMatchIn(block),
                secure.containsMatchIn(block) || flags and 0x2000L != 0L,
                parent.find(block)?.groupValues?.get(1),activity.find(block)?.groupValues?.get(1),block)
        }
    }
    private fun content(w: Window,pkg: String) = w.packageName==pkg && w.uid>=0 && w.display==0 &&
        w.visible && !w.secure && w.type in contentTypes && w.bounds?.isEmpty==false
    private fun nonContentOverlay(w: Window): Boolean {
        if (w.packageName=="com.hyperboom") return true
        if (w.type in setOf("WALLPAPER","INPUT_METHOD","INPUT_METHOD_DIALOG","2013","2011","2012")) return true
        return w.packageName=="com.miui.home" && w.type in setOf("MAGNIFICATION_OVERLAY","2027") &&
            w.name in setOf("GestureStubLeft","GestureStubRight") &&
            listOf("NOT_FOCUSABLE","NOT_TOUCH_MODAL","LAYOUT_IN_SCREEN").all { w.block.contains(it) }
    }
    fun begin(dump: String?,pkg: String?,x: Float,y: Float,startedAt: Long): PressContentWindow? {
        if (pkg.isNullOrBlank() || !x.isFinite() || !y.isFinite() || startedAt<=0L) return null
        val all=windows(dump)
        val index=all.indexOfFirst { content(it,pkg) && it.bounds!!.contains(x,y) }
        if(index<0) return null
        val w=all[index]
        if(all.take(index).any { it.display==0 && it.visible && !nonContentOverlay(it) &&
                (it.bounds==null || it.bounds.contains(x,y)) }) return null
        return PressContentWindow(w.token,pkg,w.uid,w.name,w.bounds!!,startedAt,w.activity,
            all.filter { it.display==0 && it.visible }.map { it.token }.toSet())
    }
    private fun laterNativePopup(w: Window,origin: PressContentWindow): Boolean {
        if(w.token in origin.initiallyVisible || w.display!=0 || !w.visible || w.secure ||
            w.packageName!=origin.packageName || w.uid!=origin.ownerUid) return false
        val sameActivity=origin.activityToken!=null && w.activity==origin.activityToken
        if(w.type in nativePopupTypes) return w.parent==origin.token || sameActivity
        // WeChat image actions use an app-owned Dialog/BottomSheet (APPLICATION), not PopupWindow.
        // Require the SAME ActivityRecord; a different same-package Activity remains a page change.
        return w.type in setOf("APPLICATION","2") && sameActivity
    }
    fun validate(origin: PressContentWindow,dump: String?,x: Float,y: Float,now: Long): Validation {
        if(now-origin.startedAt !in 0L..30_000L || !x.isFinite() || !y.isFinite()) return fail("window_changed")
        val all=windows(dump)
        val index=all.indexOfFirst { it.token==origin.token }
        if(index<0) return fail("window_changed")
        val target=all[index]
        if(!content(target,origin.packageName) || target.uid!=origin.ownerUid || target.name!=origin.windowName ||
            (origin.activityToken!=null && target.activity!=null && target.activity!=origin.activityToken)) return fail("window_changed")
        val current=target.bounds ?: return fail("no_window")
        // Equality of two frame rectangles was the regression: insets/dialogs resize a live window.
        if(!origin.bounds.contains(x,y) || !current.contains(x,y)) return fail("outside_window")
        val native=mutableListOf<CaptureBounds>(); val tokens=mutableSetOf<String>()
        var focused=false
        val focusToken=Regex("mCurrentFocus=Window\\{([^ ]+)").find(dump.orEmpty())?.groupValues?.get(1)
        for(w in all.take(index)) {
            if(w.display!=0 || !w.visible || nonContentOverlay(w)) continue
            if(laterNativePopup(w,origin)) {
                if(w.bounds==null || w.bounds.isEmpty) return fail("unsafe_ocr_region")
                native.add(w.bounds);tokens.add(w.token);if(w.token==focusToken) focused=true
                continue
            }
            if(w.bounds==null || w.bounds.contains(x,y)) return fail("outside_window")
        }
        return Validation(true,null,native,focused,current,tokens)
    }
}
