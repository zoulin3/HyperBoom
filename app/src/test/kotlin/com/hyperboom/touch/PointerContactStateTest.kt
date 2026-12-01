package com.hyperboom.touch

import org.junit.Assert.*
import org.junit.Test

class PointerContactStateTest {
    @Test fun firstContactReportsOne() { assertEquals(1,PointerContactState().update(0,123)) }
    @Test fun twoContactsReportTwo() { val s=PointerContactState();s.update(0,123);assertEquals(2,s.update(1,124)) }
    @Test fun primaryUpStillHasOtherContact() { val s=PointerContactState();s.update(0,123);s.update(1,124);assertEquals(1,s.update(0,-1)) }
    @Test fun finalUpReportsZero() { val s=PointerContactState();s.update(2,123);assertEquals(0,s.update(2,-1)) }
    @Test fun irrelevantSlotUpDoesNotChangeCount() { val s=PointerContactState();s.update(0,123);assertNull(s.update(5,-1));assertEquals(1,s.count) }
    @Test fun duplicateDownDoesNotEmitFrameTraffic() { val s=PointerContactState();s.update(0,123);repeat(200) { assertNull(s.update(0,123)) } }
    @Test fun contactIdReplacementIsNotAnotherFinger() { val s=PointerContactState();s.update(0,123);assertNull(s.update(0,124));assertEquals(1,s.count) }
    @Test fun invalidSlotDoesNothing() { val s=PointerContactState();assertNull(s.update(-1,123));assertNull(s.update(64,123));assertEquals(0,s.count) }
    @Test fun highValidSlotWorks() { val s=PointerContactState();assertEquals(1,s.update(63,123));assertEquals(0,s.update(63,-1)) }
    @Test fun clearHandlesDeviceDisconnect() { val s=PointerContactState();s.update(0,123);assertEquals(0,s.clear());assertNull(s.clear()) }
}
