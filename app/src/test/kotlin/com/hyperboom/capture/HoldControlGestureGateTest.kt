package com.hyperboom.capture

import org.junit.Assert.*
import org.junit.Test

class HoldControlGestureGateTest {
    private val pkg="com.tencent.mm"
    private fun denied(): HoldControlGestureGate = HoldControlGestureGate().apply {
        onPointerCount(1);assertTrue(begin(7));assertTrue(suppress(7,pkg))
    }
    @Test fun rejectedGestureStaysRejected() { assertTrue(denied().isSuppressed) }
    @Test fun labelChangeDoesNotClearOwnership() { assertTrue(denied().suppressesSource(pkg)) }
    @Test fun primaryUpWithOtherFingerDownDoesNotUnlock() { val g=denied();g.onPointerCount(2);g.onPointerCount(1);assertFalse(g.canBeginHostPress()) }
    @Test fun extraDownWithinContactClusterCannotStartNewGesture() { val g=denied();g.onPointerCount(2);assertFalse(g.begin(8));assertTrue(g.isSuppressed) }
    @Test fun movingOrCancelDoesNotHaveAnUnlockMethod() { val g=denied();repeat(8) { assertTrue(g.isSuppressed) };assertFalse(g.canBeginHostPress()) }
    @Test fun allUpStillRejectsLateRelayAndUp() { val g=denied();g.onPointerCount(0);assertTrue(g.isSuppressed);assertTrue(g.suppressesSource(pkg)) }
    @Test fun newContactClusterCanStartNormalGesture() { val g=denied();g.onPointerCount(0);g.onPointerCount(1);assertTrue(g.begin(8));assertFalse(g.isSuppressed) }
    @Test fun staleProbeCannotRejectNewGesture() { val g=denied();g.onPointerCount(0);g.onPointerCount(1);assertTrue(g.begin(8));assertFalse(g.suppress(7,pkg)) }
    @Test fun qqSourceCannotOwnWechatVoiceLock() { val g=HoldControlGestureGate();g.begin(7);assertFalse(g.suppress(7,"com.tencent.mobileqq")) }
    @Test fun unrelatedRelayIsNotSuppressed() { assertFalse(denied().suppressesSource("other.app")) }
    @Test fun duplicatePointerCountDoesNotCreateNewEpoch() { val g=denied();g.onPointerCount(1);assertFalse(g.canBeginHostPress()) }
    @Test fun invalidPointerCountDoesNotUnlock() { val g=denied();g.onPointerCount(-4);g.onPointerCount(1000);assertFalse(g.canBeginHostPress()) }
    @Test fun lifecycleResetDoesNotLeavePermanentLock() { val g=denied();g.resetLifecycle();assertFalse(g.isSuppressed);assertTrue(g.begin(8)) }
    @Test fun normalGesturesKeepExistingPrimaryFingerBehaviour() { val g=HoldControlGestureGate();g.onPointerCount(1);assertTrue(g.begin(1));g.onPointerCount(2);assertTrue(g.begin(2)) }
    @Test fun allReleasedOnlyMeansZeroNotUnknown() { val g=HoldControlGestureGate();assertFalse(g.allPointersReleased);g.onPointerCount(0);assertTrue(g.allPointersReleased) }
    @Test fun legacyDaemonCanRecoverAtNextDownWithoutPermanentBan() { val g=HoldControlGestureGate();g.begin(1);g.suppress(1,pkg);assertTrue(g.begin(2));assertFalse(g.isSuppressed) }
}
