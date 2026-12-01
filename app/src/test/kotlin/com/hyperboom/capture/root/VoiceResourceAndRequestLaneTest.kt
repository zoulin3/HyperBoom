package com.hyperboom.capture.root

import com.hyperboom.capture.CaptureBounds
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test

class VoiceResourceAndRequestLaneTest {
    private val pkg=HoldControlPolicy.WECHAT
    private val ids=WeChatVoiceResource.verifiedIds(pkg,3180L)
    private fun voice(cls: String="android.widget.Button",visible: Boolean=true,owner: String=pkg,
        viewId: String=WeChatVoiceResource.VOICE_BUTTON)=NodeCapturePolicy.Node(id=1,
        bounds=CaptureBounds(100,100,600,220),text="",className=cls,packageName=owner,enabled=false,
        visible=visible,clickable=false,longClickable=false,viewId=viewId)
    @Test fun verifiedVersionHasOnlyTheActuallyInspectedResource() { assertEquals(setOf("com.tencent.mm:id/p6x"),ids) }
    @Test fun anotherVersionDoesNotReuseObfuscatedResource() { assertTrue(WeChatVoiceResource.verifiedIds(pkg,3181L).isEmpty()) }
    @Test fun qqDoesNotInheritWechatResources() { assertTrue(WeChatVoiceResource.verifiedIds("com.tencent.mobileqq",3180L).isEmpty()) }
    @Test fun disabledRecordingButtonStillBelongsToNativeGesture() { assertEquals("verified_voice_resource",HoldControlPolicy.hit(listOf(voice()),pkg,300f,170f,ids)?.evidence) }
    @Test fun accessibilityTextRoleDoesNotHideVerifiedButtonIdentity() { assertNotNull(HoldControlPolicy.hit(listOf(voice(cls="android.widget.TextView")),pkg,300f,170f,ids)) }
    @Test fun hiddenVerifiedButtonRemainsExcludedFromTargetSearch() { assertNull(HoldControlPolicy.hit(listOf(voice(visible=false)),pkg,300f,170f,ids)) }
    @Test fun arbitraryResourceDoesNotExcludeBlankOrBodyText() { assertNull(HoldControlPolicy.hit(listOf(voice(viewId="com.tencent.mm:id/chat_body")),pkg,300f,170f,ids)) }
    @Test fun foreignPackageCannotClaimTheVoiceId() { assertNull(HoldControlPolicy.hit(listOf(voice(owner="other.app")),pkg,300f,170f,ids)) }
    @Test fun verifiedResourceHasOnlyItsActualHitRectangle() { assertNull(HoldControlPolicy.hit(listOf(voice()),pkg,600f,170f,ids)) }
    @Test fun unknownVersionLeavesGenericRulesUnchanged() { assertNull(HoldControlPolicy.hit(listOf(voice()),pkg,300f,170f,emptySet())) }
    @Test fun matchingTaggedReplyIsAccepted() { assertTrue(RootReplyIdentity.matches("7:2","7:2")) }
    @Test fun lateProbeReplyCannotBeNextCapture() { assertFalse(RootReplyIdentity.matches("7:3","7:2")) }
    @Test fun emptyLegacyReplyDoesNotMasqueradeAsCurrentReply() { assertFalse(RootReplyIdentity.matches("7:3",""));assertFalse(RootReplyIdentity.matches("","")) }
    @Test fun sameSequenceFromAnotherProcessDoesNotMatch() { assertFalse(RootReplyIdentity.matches("7:3","8:3")) }
    @Test fun idleControlRequestAcquiresImmediately() { val lane=RootRequestLane();assertTrue(lane.acquire(true));lane.release() }
    @Test fun busyLaneWaitsForEarlierCaptureInsteadOfImmediatelyPassingThrough() {
        val lane=RootRequestLane();lane.acquire(false)
        val started=CountDownLatch(1);val done=CountDownLatch(1);val acquired=AtomicBoolean(false)
        val worker=Thread {
            started.countDown()
            if(lane.acquire(true)) { acquired.set(true);lane.release() }
            done.countDown()
        }
        worker.start();assertTrue(started.await(1,TimeUnit.SECONDS));lane.release()
        assertTrue(done.await(2,TimeUnit.SECONDS));worker.join();assertTrue(acquired.get())
    }
    @Test fun busyWaitIsBoundedWithoutStealingCurrentRequest() {
        val lane=RootRequestLane();lane.acquire(false)
        val done=CountDownLatch(1);val acquired=AtomicBoolean(true)
        val worker=Thread { acquired.set(lane.acquire(true));if(acquired.get()) lane.release();done.countDown() }
        try { worker.start();assertTrue(done.await(2,TimeUnit.SECONDS));assertFalse(acquired.get()) }
        finally { lane.release();worker.join() }
    }
    @Test fun requestReleaseAfterExceptionKeepsLaneUsable() {
        val lane=RootRequestLane();lane.acquire(false)
        try { throw IllegalStateException("synthetic") } catch(_:IllegalStateException) {} finally { lane.release() }
        assertTrue(lane.acquire(true));lane.release()
    }
}
