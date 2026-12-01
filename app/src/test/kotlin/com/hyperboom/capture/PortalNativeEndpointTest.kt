package com.hyperboom.capture

import org.junit.Assert.*
import org.junit.Test

class PortalNativeEndpointTest {
    open class FakeService {
        private val mCallback = Any()
        private val mContentToken = Any()
        private var sInjectorPackage: String = PortalRoutingPolicy.WECHAT
        private var sIsTaskFinished = false
        private var sIsClipboardViewShowing = false
        var registrations=0
        var cancelCalls=0
        private fun registerContentListener() { registrations++ }
        fun finished()=sIsTaskFinished
        fun setSource(value:String){sInjectorPackage=value}
        fun clipboard(value:Boolean){sIsClipboardViewShowing=value}
        fun callbackForTest()=mCallback
        fun tokenForTest()=mContentToken
        fun cancelTask(){cancelCalls++}
    }
    class InheritedService:FakeService()
    class FakeManager(private val fail:Boolean=false) {
        var unregistered:Any?=null
        fun unregisterContentListener(token:Any){unregistered=token;if(fail)throw IllegalStateException("synthetic binder failure")}
    }
    @Test fun realInheritedCallbackFieldIsUsed() { val s=InheritedService();assertSame(s.callbackForTest(),PortalNativeEndpoint.callback(s)) }
    @Test fun refreshReusesExactNativeTokenAndRegistersOnce() {
        val s=InheritedService();val m=FakeManager();PortalNativeEndpoint.refresh(s,m)
        assertSame(s.tokenForTest(),m.unregistered);assertEquals(1,s.registrations)
    }
    @Test fun suppressedWechatTaskIsReleasedWithoutCancelOrBitmapChanges() {
        val s=FakeService();assertTrue(PortalNativeEndpoint.finishSuppressedTask(s));assertTrue(s.finished());assertEquals(0,s.cancelCalls)
    }
    @Test fun suppressedQqTaskCanBeReleased() { val s=FakeService();s.setSource(PortalRoutingPolicy.QQ);assertTrue(PortalNativeEndpoint.finishSuppressedTask(s)) }
    @Test fun otherAppTaskIsNeverReset() { val s=FakeService();s.setSource("other.app");assertFalse(PortalNativeEndpoint.finishSuppressedTask(s));assertFalse(s.finished()) }
    @Test fun clipboardStateIsNeverReset() { val s=FakeService();s.clipboard(true);assertFalse(PortalNativeEndpoint.finishSuppressedTask(s));assertFalse(s.finished()) }
    @Test fun registrationStillRunsAfterUnregistrationThrows() {
        val s=FakeService();runCatching{PortalNativeEndpoint.refresh(s,FakeManager(true))};assertEquals(1,s.registrations)
    }
    @Test fun activeClipboardSkipsTheWholeListenerRefresh() {
        val s=FakeService();s.clipboard(true);val manager=FakeManager()
        assertFalse(PortalNativeEndpoint.refresh(s,manager));assertEquals(0,s.registrations);assertNull(manager.unregistered)
    }
    @Test fun refreshNeverCallsNativeCancelTask() { val s=FakeService();PortalNativeEndpoint.refresh(s,FakeManager());assertEquals(0,s.cancelCalls) }
}
