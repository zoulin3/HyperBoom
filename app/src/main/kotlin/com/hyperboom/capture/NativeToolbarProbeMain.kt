package com.hyperboom.capture

import android.graphics.Rect
import com.hyperboom.capture.root.PressWindowSnapshot
import java.io.File
import org.json.JSONObject

/** Synthetic WMS metadata only. Does not inspect, control, or capture any device display. */
object NativeToolbarProbeMain {
    @JvmStatic fun main(args: Array<String>) {
        try {
            require(args.size == 1)
            val pkg = PortalRoutingPolicy.WECHAT
            fun window(token: String, name: String, owner: String = pkg, uid: Int = 10250,
                type: String = "BASE_APPLICATION", rect: CaptureBounds = CaptureBounds(0,0,1280,2772),
                parent: String? = null, visible: Boolean = true) = """
  Window #1 Window{$token u0 $name}:
    mDisplayId=0
    mOwnerUid=$uid showForAllUsers=false package=$owner appop=NONE
    mAttrs={ty=$type fl=NOT_FOCUSABLE}
    mBaseLayer=21000 mSubLayer=0 mToken=ActivityRecord{activity123 u0 $pkg/.ui.LauncherUI t1}
    mActivityRecord=ActivityRecord{activity123 u0 $pkg/.ui.LauncherUI t1}
    ${parent?.let { "mParentWindow=Window{$it u0 $pkg/.ui.LauncherUI}" }.orEmpty()}
    mViewVisibility=${if(visible) "0x0" else "0x4"}
    Frames: parent=[0,0][1280,2772] display=[0,0][1280,2772] frame=[${rect.left},${rect.top}][${rect.right},${rect.bottom}]
    mHasSurface=true
    isOnScreen=true
    isVisible=true
""".trimIndent()+"\n"
            fun dump(focus: String, name: String, vararg blocks: String) =
                "mCurrentFocus=Window{$focus u0 $name}\n" + blocks.joinToString("\n")
            var checks=0
            fun verify(condition: Boolean, message: String) { check(condition) { message };checks++ }
            val main=window("a123","$pkg/.ui.LauncherUI")
            val popup=window("b123","PopupWindow:synthetic",type="APPLICATION_SUB_PANEL",
                rect=CaptureBounds(400,700,950,1100),parent="a123")
            val before=dump("a123","$pkg/.ui.LauncherUI",main)
            val after=dump("b123","PopupWindow:synthetic",popup,main)
            val origin=PressContentWindowPolicy.begin(before,pkg,650f,900f,1000L)
            verify(origin?.token=="a123" && origin.bounds==CaptureBounds(0,0,1280,2772),"DOWN original content bounds")
            val validation=PressContentWindowPolicy.validate(origin!!,after,650f,900f,1800L)
            verify(validation.valid && validation.nativePopupFocused,"later attached menu does not steal content identity")
            verify(validation.nativePopupBounds.single()==CaptureBounds(400,700,950,1100),"toolbar remains actual pixel occlusion")
            verify(PressWindowSnapshot.parseDetailed(after).snapshot==null,"ordinary focus points at popup rather than app")
            val pinned=PressWindowSnapshot.parseDetailed(after,origin.token).snapshot
            verify(pinned?.bounds==Rect(0,0,1280,2772),"OCR parses original content window not popup bounds")
            verify(pinned!!.safeRegion(Rect(400,800,900,1000),650f,900f,1280,2772)==null,"OCR never reads menu pixels over original point")
            verify(pinned.safeRegion(Rect(300,1300,1000,1600),650f,1400f,1280,2772)!=null,"uncovered picture crop below menu remains safe")
            verify(PressContentWindowPolicy.begin(after,pkg,650f,900f,1000L)==null,"existing menu at DOWN remains a real excluded target")
            val foreign=window("c123","OtherFloat",owner="other.app",uid=10300,type="APPLICATION_OVERLAY",rect=CaptureBounds(400,700,950,1100))
            verify(!PressContentWindowPolicy.validate(origin,dump("a123","$pkg/.ui.LauncherUI",foreign,main),650f,900f,1800L).valid,"unrelated overlay remains excluded")
            val hidden=window("d123","HiddenFloat",owner="other.app",uid=10300,type="APPLICATION_OVERLAY",rect=CaptureBounds(400,700,950,1100),visible=false)
            verify(PressContentWindowPolicy.begin(dump("a123","$pkg/.ui.LauncherUI",hidden,main),pkg,650f,900f,1000L)!=null,"invisible view with lingering surface is not a blocker")
            val output=File(args[0]).apply { check(isDirectory || mkdirs()) }
            File(output,"native-toolbar-probe.json").writeText(JSONObject().put("passed",true).put("checks",checks)
                .put("type","synthetic_wms_origin_focus_and_pixel_safety").put("noGui",true).put("noScreenCapture",true)
                .put("noUiAutomation",true).put("notManualWechatEndToEnd",true).toString(2))
            println("NATIVE_TOOLBAR_PROBE_PASS checks=$checks no_gui=true no_screen=true")
            System.out.flush();Runtime.getRuntime().halt(0)
        } catch(error:Throwable) {
            error.printStackTrace();System.err.flush();Runtime.getRuntime().halt(1)
        }
    }
}
