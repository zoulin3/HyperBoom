package com.hyperboom.capture

import org.junit.Assert.*
import org.junit.Test

class FinalCaptureTargetTest {
    @Test fun exactReleaseWinsOverThrottledMove() { assertEquals(FinalCaptureTarget.Point(650f,1400f),FinalCaptureTarget.release(650f,1400f,650f,1000f)) }
    @Test fun invalidReleaseCanUseLastKnownMoveButNeverStartOrZero() { assertEquals(FinalCaptureTarget.Point(400f,1800f),FinalCaptureTarget.release(0f,0f,400f,1800f));assertNull(FinalCaptureTarget.release(Float.NaN,0f,0f,0f)) }
    @Test fun negativeReleaseCannotBecomeAnOutsideScreenshot() { assertEquals(FinalCaptureTarget.Point(650f,1000f),FinalCaptureTarget.release(-100f,300f,650f,1000f)) }
    @Test fun movementBeyondJitterSkipsStaleDownLookup() { assertTrue(FinalCaptureTarget.moved(200f,500f,700f,2000f,2f)) }
    @Test fun smallJitterDoesNotDiscardUsefulPrefetch() { assertFalse(FinalCaptureTarget.moved(650f,1000f,660f,1005f,2f)) }
    @Test fun finiteCoordinatesRequiredForMovementComparison() { assertTrue(FinalCaptureTarget.moved(650f,1000f,Float.POSITIVE_INFINITY,1000f,2f)) }
    @Test fun diagonalMovementAlsoCountsAsDifferentTarget() { assertTrue(FinalCaptureTarget.moved(300f,1000f,320f,1020f,2f)) }
    @Test fun finalPictureAndParagraphBoundaryIsStillAuthoritative() {
        assertFalse(PortalRoutingPolicy.matches(PortalRoutingPolicy.WECHAT,PortalRoutingPolicy.WECHAT,1300,1000,1800,
            650f,500f,650f,1500f,CaptureBounds(200,400,1100,700)))
    }
    @Test fun neitherAppNeedsRealPictureEvidenceForAFallbackAfterMiss() { for(p in listOf(PortalRoutingPolicy.WECHAT,PortalRoutingPolicy.QQ))assertTrue(PortalRoutingPolicy.permitsOcr(p,false)) }
    @Test fun sourceStillCannotBeMissing() { assertFalse(PortalRoutingPolicy.permitsOcr(null,false));assertFalse(PortalRoutingPolicy.permitsOcr("",true)) }
}
