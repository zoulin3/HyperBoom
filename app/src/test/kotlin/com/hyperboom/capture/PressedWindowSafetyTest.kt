package com.hyperboom.capture

import org.junit.Assert.*
import org.junit.Test

class PressedWindowSafetyTest {
    private fun origin(pkg:String=PortalRoutingPolicy.WECHAT) = PressContentWindow("main",pkg,10250,"$pkg/.ui.Main",
        CaptureBounds(0,152,1280,2700),1000,"activity",setOf("main"))
    private fun safety(o:PressContentWindow=origin()) = PressedWindowSafety(o,42,1300,
        listOf(CaptureBounds(800,1700,1000,1900)),listOf(CaptureBounds(100,2200,1000,2500)),listOf(CaptureBounds(10,300,200,500)))
    @Test fun missingAccessibleRootWithSameLiveWindowCanUseCompleteAudit() { val s=safety();assertTrue(s.reusable("no_window",s.origin,true,2000)) }
    @Test fun qqRootLossCanAlsoDowngrade() { val s=safety(origin(PortalRoutingPolicy.QQ));assertTrue(s.reusable("no_window",s.origin,true,2000)) }
    @Test fun ordinaryAppUsesItsOwnCompletedGestureAuditNotWechatSpecialCase() { val s=safety(origin("ordinary.reader"));assertTrue(s.reusable("no_window",s.origin,true,2000)) }
    @Test fun ourOwnFeedbackIsNotTreatedAsSourceContent() { val s=safety(origin("com.hyperboom"));assertFalse(s.reusable("no_window",s.origin,true,2000)) }
    @Test fun actualMissingWmsWindowNeverGetsReplacedByOldMetadata() { val s=safety();assertFalse(s.reusable("no_window",s.origin,false,2000));assertFalse(s.reusable("no_window",null,true,2000)) }
    @Test fun newGestureCannotReuseOldPasswordAndControlRects() { val s=safety();assertFalse(s.reusable("no_window",s.origin.copy(startedAt=1600),true,2000)) }
    @Test fun newTokenOrBoundsInvalidateSamePackageAudit() { val s=safety();assertFalse(s.reusable("no_window",s.origin.copy(token="other"),true,2000));assertFalse(s.reusable("no_window",s.origin.copy(bounds=CaptureBounds(0,0,800,1000)),true,2000)) }
    @Test fun incompleteOrUnknownWindowAuditCannotBeManufactured() { val s=safety().copy(windowId=-1);assertFalse(s.reusable("no_window",s.origin,true,2000)) }
    @Test fun expiredAndFutureAuditRejected() { val s=safety();assertFalse(s.reusable("no_window",s.origin,true,9301));assertFalse(s.reusable("no_window",s.origin,true,1299)) }
    @Test fun safetyDenialsAndBrokenSessionCannotDowngrade() { val s=safety();for(r in listOf("excluded_password","excluded_input_method","excluded_app","excluded_hold_control","session_unavailable","no_reply","window_changed","unsafe_ocr_region"))assertFalse(s.reusable(r,s.origin,true,2000)) }
    @Test fun finalPasswordHitIsRejectedWithMargin() { assertEquals("excluded_password",safety().denial(799f,1800f,2f)) }
    @Test fun finalVoiceButtonIsNotMistakenForTextOcr() { assertEquals("excluded_hold_control",safety().denial(650f,2350f,2f)) }
    @Test fun foreignContentAndOutsideOriginalWindowStayExcluded() { assertEquals("outside_window",safety().denial(100f,400f,2f));assertEquals("outside_window",safety().denial(650f,10f,2f)) }
    @Test fun incompleteScanRequiresCompletedAuditOfSameGestureAndWindow() {
        val s = safety()
        assertTrue(s.reusable("traversal_incomplete", s.origin, true, 2000))
        assertFalse(s.reusable("traversal_incomplete", s.origin.copy(startedAt = 1600), true, 2000))
        assertFalse(s.reusable("traversal_incomplete", s.origin, false, 2000))
        assertFalse(s.reusable("traversal_incomplete", s.origin, true, 9301))
        assertEquals("excluded_password", s.denial(900f, 1800f, 2f))
    }
    @Test fun genuineDifferentFinalParagraphInSameContentCanBeRead() { assertNull(safety().denial(650f,1500f,2f)) }
}
