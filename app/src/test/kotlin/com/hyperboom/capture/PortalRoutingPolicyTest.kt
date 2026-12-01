package com.hyperboom.capture

import org.junit.Assert.*
import org.junit.Test

class PortalRoutingPolicyTest {
    private val text = CaptureBounds(100, 300, 900, 500)
    private fun matches(source: String? = PortalRoutingPolicy.WECHAT, target: String? = source,
        at: Long = 1200L, down: Long = 1000L, now: Long = 1500L,
        sourceX: Float = 150f, sourceY: Float = 350f, x: Float = 150f, y: Float = 350f,
        bounds: CaptureBounds? = text) =
        PortalRoutingPolicy.matches(source, target, at, down, now, sourceX, sourceY, x, y, bounds)

    @Test fun sourcesArePreciselyWeChatAndQq() {
        assertTrue(PortalRoutingPolicy.supports("com.tencent.mm"))
        assertTrue(PortalRoutingPolicy.supports("com.tencent.mobileqq"))
        assertFalse(PortalRoutingPolicy.supports("com.tencent.mobileqq.lite"))
        assertFalse(PortalRoutingPolicy.supports(null))
    }
    @Test fun userRequestedTextOcrIsPermittedInWechatAndQq() {
        assertTrue(PortalRoutingPolicy.permitsOcr(PortalRoutingPolicy.WECHAT, false))
        assertTrue(PortalRoutingPolicy.permitsOcr(PortalRoutingPolicy.QQ, false))
    }
    @Test fun confirmedPicturesPermitOcrForBothApps() {
        assertTrue(PortalRoutingPolicy.permitsOcr(PortalRoutingPolicy.WECHAT, true))
        assertTrue(PortalRoutingPolicy.permitsOcr(PortalRoutingPolicy.QQ, true))
    }
    @Test fun otherAppsRetainExistingLocalRegionOcr() {
        assertTrue(PortalRoutingPolicy.permitsOcr("ordinary.reader", false))
    }
    @Test fun eitherEndOfTheSameParagraphMatchesNativeText() {
        assertTrue(matches(x = 850f, y = 480f))
    }
    @Test fun distanceToleranceCannotCrossParagraphToPictureBelow() {
        assertFalse(matches(sourceY = 480f, x = 150f, y = 520f))
    }
    @Test fun pictureAndTextFromDifferentAppsNeverCross() {
        assertFalse(matches(target = PortalRoutingPolicy.QQ))
    }
    @Test fun oldGestureIsNotMatchedToNewDown() {
        assertFalse(matches(at = 1000L, down = 1300L))
    }
    @Test fun schedulingAllowanceIsBoundedToOneHundredMs() {
        assertTrue(matches(at = 950L, down = 1000L))
        assertFalse(matches(at = 899L, down = 1000L))
    }
    @Test fun expiredOrFutureSignalIsRejected() {
        assertFalse(matches(now = 6001L))
        assertFalse(matches(at = 1800L))
    }
    @Test fun absentNativePointRequiresActualContentBounds() {
        assertTrue(matches(sourceX = -1f, sourceY = -1f, x = 850f))
        assertFalse(matches(sourceX = -1f, sourceY = -1f, bounds = null))
    }
    @Test fun absentBoundsCanUseNearbyValidNativePointOnly() {
        assertTrue(matches(bounds = null, x = 260f))
        assertFalse(matches(bounds = null, x = 271f))
    }
    @Test fun nativePointOutsideItsOwnBoundsIsNotTrusted() {
        assertFalse(matches(sourceX = 20f))
    }
    @Test fun genericOtherModeWithBitmapIsNotConfirmedImage() {
        assertFalse(PortalRoutingPolicy.imageEvidence(text, 150f, 350f, true, true, false))
    }
    @Test fun bitmapWithoutPointHitIsNotConfirmedPicture() {
        assertFalse(PortalRoutingPolicy.imageEvidence(text, 150f, 520f, false, true, false))
    }
    @Test fun concreteNativeImageCanUseBitmapOrUrlEvidence() {
        assertTrue(PortalRoutingPolicy.imageEvidence(text, 150f, 350f, false, true, false))
        assertTrue(PortalRoutingPolicy.imageEvidence(text, 150f, 350f, false, false, true))
        assertFalse(PortalRoutingPolicy.imageEvidence(text, 150f, 350f, false, false, false))
    }
    @Test fun noRootResultCanBypassAnIntentionalExclusion() {
        for (reason in listOf("excluded_input_method", "excluded_app", "excluded_hold_control", "excluded_password")) {
            assertTrue(PortalRoutingPolicy.intentionalExclusion(reason))
            assertFalse(PortalRoutingPolicy.permitsNativeText(reason, false, text, emptyList(), 150f, 350f))
        }
    }
    @Test fun genuineNativeTextWorksAfterSuccessfulOrEmptyLocalLookup() {
        assertTrue(PortalRoutingPolicy.permitsNativeText(null, false, text, emptyList(), 150f, 350f))
        assertTrue(PortalRoutingPolicy.permitsNativeText("no_text", false, text, emptyList(), 150f, 350f))
    }
    @Test fun failedSessionOrUnknownReasonCannotPublishNativeText() {
        for (reason in listOf("session_unavailable", "window_changed", "no_window", "traversal_incomplete", "unknown")) {
            assertFalse(PortalRoutingPolicy.permitsNativeText(reason, false, text, emptyList(), 150f, 350f))
        }
    }
    @Test fun passwordAnywhereInsideNativeParagraphRejectsItsText() {
        assertFalse(PortalRoutingPolicy.permitsNativeText("no_text", false, text, listOf(CaptureBounds(700, 320, 850, 370)), 150f, 350f))
    }
    @Test fun noBoundsWithPasswordMetadataCannotRevealNativeText() {
        assertFalse(PortalRoutingPolicy.permitsNativeText("no_text", false, null, listOf(CaptureBounds(1100, 1500, 1200, 1600)), 150f, 350f))
    }
    @Test fun aConfirmedPictureCannotBeReplacedWithNearbyNativeText() {
        assertFalse(PortalRoutingPolicy.permitsNativeText("no_text", true, text, emptyList(), 150f, 350f))
    }
}
