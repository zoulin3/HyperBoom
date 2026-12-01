package com.hyperboom.capture

import org.junit.Assert.*
import org.junit.Test

class PressContentWindowPolicyTest {
    private val pkg = PortalRoutingPolicy.WECHAT
    private fun window(token:String="main",name:String="$pkg/.ui.LauncherUI",owner:String=pkg,uid:Int=10250,
        type:String="BASE_APPLICATION",bounds:CaptureBounds=CaptureBounds(0,0,1280,2772),parent:String?=null,
        activity:String="activity1",visible:Boolean=true,secure:Boolean=false,display:Int=0):String = """
  Window #1 Window{$token u0 $name}:
    mDisplayId=$display
    mOwnerUid=$uid showForAllUsers=false package=$owner appop=NONE
    mAttrs={ty=$type fl=${if(secure) "SECURE" else "NOT_FOCUSABLE"}}
    mActivityRecord=ActivityRecord{$activity u0 $pkg/.ui.LauncherUI t1}
    ${parent?.let{"mParentWindow=Window{$it u0 $pkg/.ui.LauncherUI}"}.orEmpty()}
    Frames: frame=[${bounds.left},${bounds.top}][${bounds.right},${bounds.bottom}]
    mHasSurface=$visible
    isOnScreen=$visible
    isVisible=$visible
""".trimIndent()+"\n"
    private fun dump(vararg windows:String,focus:String="main")="mCurrentFocus=Window{$focus u0 $pkg/.ui.LauncherUI}\n"+windows.joinToString("\n")
    private fun begin(text:String)=PressContentWindowPolicy.begin(text,pkg,650f,1000f,1000L)
    private fun popup(parent:String?="main",owner:String=pkg,uid:Int=10250,type:String="APPLICATION_SUB_PANEL",token:String="popup")=
        window(token,"PopupWindow:123",owner,uid,type,CaptureBounds(400,800,900,1100),parent)
    @Test fun downPinsTheRealContentWindowIdentity() { val o=begin(dump(window()))!!;assertEquals("main",o.token);assertEquals(pkg,o.packageName);assertEquals(10250,o.ownerUid) }
    @Test fun laterAttachedNativeMenuCannotChangeOriginalContentTarget() {
        val o=begin(dump(window()))!!;val v=PressContentWindowPolicy.validate(o,dump(popup(),window(),focus="popup"),650f,1000f,1700)
        assertTrue(v.valid);assertEquals(1,v.nativePopupBounds.size);assertTrue(v.nativePopupFocused)
    }
    @Test fun initiallyVisiblePopupCoveringDownIsNotExempt() { assertNull(begin(dump(popup(),window(),focus="popup"))) }
    @Test fun menuAlreadyVisibleElsewhereCannotBeExemptedAfterDraggingOntoIt() {
        val old=popup().replace("[400,800][900,1100]","[20,100][300,300]")
        val o=begin(dump(old,window(),focus="popup"))!!
        assertFalse(PressContentWindowPolicy.validate(o,dump(popup(),window()),650f,1000f,1700).valid)
    }
    @Test fun popupWithoutRealAttachmentProofIsNotAutomaticallyAllowed() {
        val o=begin(dump(window()))!!
        val unlinked=popup(parent=null).replace("ActivityRecord{activity1","ActivityRecord{different")
        assertFalse(PressContentWindowPolicy.validate(o,dump(unlinked,window()),650f,1000f,1700).valid)
    }
    @Test fun sameActivityTokenCanProveFrameworkPopupAttachment() {
        val o=begin(dump(window()))!!;assertTrue(PressContentWindowPolicy.validate(o,dump(popup(null),window()),650f,1000f,1700).valid)
    }
    @Test fun otherAppsFloatingWindowStillBlocksRealPoint() {
        val o=begin(dump(window()))!!;assertFalse(PressContentWindowPolicy.validate(o,dump(popup(owner="other.app",uid=10300,type="APPLICATION_OVERLAY"),window()),650f,1000f,1700).valid)
    }
    @Test fun samePackageSystemOverlayIsNotClassifiedAsNativeToolbar() {
        val o=begin(dump(window()))!!;assertFalse(PressContentWindowPolicy.validate(o,dump(popup(type="APPLICATION_OVERLAY"),window()),650f,1000f,1700).valid)
    }
    @Test fun sameActivityImageActionSheetKeepsOriginalContentButNeedsCleanPixels() {
        val o=begin(dump(window()))!!;val v=PressContentWindowPolicy.validate(o,dump(popup(type="APPLICATION"),window()),650f,1000f,1700)
        assertTrue(v.valid);assertEquals(setOf("popup"),v.nativePopupTokens)
        val other=popup(type="APPLICATION").replace("ActivityRecord{activity1","ActivityRecord{otheractivity")
        assertFalse(PressContentWindowPolicy.validate(o,dump(other,window()),650f,1000f,1700).valid)
    }
    @Test fun wrongUidCannotSpoofOwnApplicationPopup() {
        val o=begin(dump(window()))!!;assertFalse(PressContentWindowPolicy.validate(o,dump(popup(uid=0),window()),650f,1000f,1700).valid)
    }
    @Test fun originTokenMustStillExist() {
        val o=begin(dump(window()))!!;assertEquals("window_changed",PressContentWindowPolicy.validate(o,dump(window(token="new")),650f,1000f,1700).reason)
    }
    @Test fun sameWindowResizeIsNotActivityChangeAndPointMustRemainInside() {
        val o=begin(dump(window()))!!
        val resized=PressContentWindowPolicy.validate(o,dump(window(bounds=CaptureBounds(0,0,1280,2000))),650f,1000f,1700)
        assertTrue(resized.valid);assertEquals(CaptureBounds(0,0,1280,2000),resized.currentBounds)
        assertFalse(PressContentWindowPolicy.validate(o,dump(window(bounds=CaptureBounds(0,0,1280,800))),650f,1000f,1700).valid)
        assertFalse(PressContentWindowPolicy.validate(o,dump(window(activity="otheractivity")),650f,1000f,1700).valid)
    }
    @Test fun secureAndNondefaultDisplayContentNeverPins() { assertNull(begin(dump(window(secure=true))));assertNull(begin(dump(window(display=2)))) }
    @Test fun newlySecureContentRejectsOldPin() { val o=begin(dump(window()))!!;assertFalse(PressContentWindowPolicy.validate(o,dump(window(secure=true)),650f,1000f,1700).valid) }
    @Test fun originalOutsidePointRemainsOutside() {
        val o=begin(dump(window()))!!;assertEquals("outside_window",PressContentWindowPolicy.validate(o,dump(window()),650f,2800f,1700).reason)
    }
    @Test fun normalLongerHoldCanKeepWindowIdentityWithoutKeepingTextAlive() { val o=begin(dump(window()))!!;assertTrue(PressContentWindowPolicy.validate(o,dump(window()),650f,1000f,15000).valid) }
    @Test fun expiredAndFutureOriginAreRejected() {
        val o=begin(dump(window()))!!;assertFalse(PressContentWindowPolicy.validate(o,dump(window()),650f,1000f,32000).valid);assertFalse(PressContentWindowPolicy.validate(o,dump(window()),650f,1000f,999).valid)
    }
    @Test fun rootOverlayIsExcludedOnlyForItsOwnKnownPackage() {
        val o=begin(dump(window()))!!
        assertTrue(PressContentWindowPolicy.validate(o,dump(popup(owner="com.hyperboom",uid=10372,type="APPLICATION_OVERLAY"),window()),650f,1000f,1700).valid)
    }
    @Test fun toolbarRectanglesRemainAvailableToPixelSafety() {
        val o=begin(dump(window()))!!;val v=PressContentWindowPolicy.validate(o,dump(popup(),window()),650f,1000f,1700)
        assertEquals(CaptureBounds(400,800,900,1100),v.nativePopupBounds.single())
    }
    @Test fun invalidOrIncompleteSourceCannotMakeAnOrigin() { assertNull(begin(""));assertNull(begin(dump(window()).replace("mOwnerUid=10250","unknownUid=10250"))) }

    @Test fun invisibleViewWithLingeringSurfaceDoesNotBlockContent() {
        val hidden=popup(owner="other.app",uid=10300,type="APPLICATION_OVERLAY").replace("mHasSurface=true","mViewVisibility=0x4 mHasSurface=true")
        assertNotNull(begin(dump(hidden,window())))
    }
    @Test fun unknownOverlayMetadataIsNotSilentlySkipped() {
        val o=begin(dump(window()))!!
        val unknown=popup(owner="other.app",uid=10300,type="APPLICATION_OVERLAY").replace("mOwnerUid=10300","unknownUid=10300")
        assertFalse(PressContentWindowPolicy.validate(o,dump(unknown,window()),650f,1000f,1700).valid)
    }
    @Test fun actualVerboseFramesAndActivityTokenAreUsed() {
        val main=window().replace("Frames: frame=","Frames: parent=[0,0][1280,2772] display=[0,0][1280,2772] frame=")
        val o=begin(dump(main))!!
        assertEquals("activity1",o.activityToken);assertEquals(CaptureBounds(0,0,1280,2772),o.bounds)
        assertTrue(PressContentWindowPolicy.validate(o,dump(popup(null),main,focus="popup"),650f,1000f,1700).valid)
    }
}
