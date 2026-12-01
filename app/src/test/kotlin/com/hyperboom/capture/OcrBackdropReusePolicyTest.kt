package com.hyperboom.capture

import org.junit.Assert.*
import org.junit.Test

class OcrBackdropReusePolicyTest {
    private fun permits(gen:Long=10,storedGen:Long=10,pkg:String?=PortalRoutingPolicy.WECHAT,oldPkg:String?=pkg,
        now:Long=2000,x:Float=700f,y:Float=2100f,bounds:CaptureBounds?=CaptureBounds(0,152,1280,2700)) =
        OcrBackdropReusePolicy.permits(storedGen,gen,oldPkg,pkg,1000,now,300f,600f,x,y,bounds)
    @Test fun fullscreenSourceCanCropFinalTargetBeyondOld400pxLimit() { assertTrue(permits()) }
    @Test fun noWindowValidationKeepsOriginalSmallMovementLimit() { assertFalse(permits(bounds=null));assertTrue(permits(bounds=null,x=450f,y=850f)) }
    @Test fun anotherGestureNeverGetsPreviousFrozenImage() { assertFalse(permits(gen=11)) }
    @Test fun anotherSourceOrMissingSourceCannotReusePixels() { assertFalse(permits(oldPkg=PortalRoutingPolicy.QQ));assertFalse(permits(pkg=null)) }
    @Test fun originalContentBoundaryStillLimitsFinalTarget() { assertFalse(permits(y=2760f));assertFalse(permits(x=1300f)) }
    @Test fun validWindowDoesNotMakeAgeUnlimited() { assertTrue(permits(now=7000));assertFalse(permits(now=9001)) }
    @Test fun futureAndInvalidTargetRejected() { assertFalse(permits(now=999));assertFalse(permits(x=Float.NaN));assertFalse(permits(y=Float.POSITIVE_INFINITY)) }
    @Test fun qqUsesSameFullScreenSafeReuseAsWechat() { assertTrue(permits(pkg=PortalRoutingPolicy.QQ)) }
}
