package com.hyperboom.capture.root

import com.hyperboom.capture.CaptureBounds
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class HoldControlPolicyTest {
    private val pkg = HoldControlPolicy.WECHAT
    private val rect = CaptureBounds(100,100,600,220)
    private fun node(id: Int = 1, text: String = "按住 说话", description: String = "",
        cls: String = "android.widget.Button", clickable: Boolean = true,
        longClickable: Boolean = false, parent: Int? = null, bounds: CaptureBounds = rect,
        owner: String = pkg, visible: Boolean = true, enabled: Boolean = true,
        row: Int? = null, actions: List<NodeCapturePolicy.Action> = emptyList()) = NodeCapturePolicy.Node(
            id=id,bounds=bounds,text=text,description=description,className=cls,clickable=clickable,
            longClickable=longClickable,parentId=parent,packageName=owner,visible=visible,enabled=enabled,
            rowId=row,listRow=row!=null,actions=actions)
    private fun hit(vararg nodes: NodeCapturePolicy.Node) = HoldControlPolicy.hit(nodes.toList(),pkg,300f,170f)

    @Test fun buttonTextIsAControl() { assertEquals(1,hit(node())?.controlId) }
    @Test fun buttonDescriptionIsAControl() { assertNotNull(hit(node(text="",description="按住说话"))) }
    @Test fun unicodeWhitespaceIsNormalized() { assertNotNull(hit(node(text="\u00a0按\u2003住\n说\u3000话\u202f"))) }
    @Test fun latinWhitespaceAndCaseAreNormalized() { assertNotNull(hit(node(text=" HoLd\tTo\u00a0TaLk "))) }
    @Test fun turkishDefaultLocaleDoesNotChangeMatching() {
        val previous=Locale.getDefault()
        try { Locale.setDefault(Locale.forLanguageTag("tr-TR")); assertTrue(HoldControlPolicy.isVoiceLabel("SLIDE UP TO CANCEL")) }
        finally { Locale.setDefault(previous) }
    }
    @Test fun releaseLabelIsRecognized() { assertNotNull(hit(node(text="松开 结束"))) }
    @Test fun sendLabelIsRecognized() { assertNotNull(hit(node(text="松开发送"))) }
    @Test fun cancelLabelIsRecognized() { assertNotNull(hit(node(text="松开手指，取消发送"))) }
    @Test fun cancelRecordLabelIsRecognized() { assertNotNull(hit(node(text="手指上滑，取消录音"))) }
    @Test fun releaseEnglishIsRecognized() { assertNotNull(hit(node(text="Release to Send"))) }
    @Test fun standaloneBodyTextIsNotAControl() { assertNull(hit(node(cls="android.widget.TextView",clickable=false))) }
    @Test fun selectableLongClickableBodyIsNotAControl() { assertNull(hit(node(cls="android.widget.TextView",clickable=false,longClickable=true))) }
    @Test fun clickableChatMessageWithCopiedDescriptionIsNotAControl() { assertNull(hit(node(cls="android.widget.TextView",description="按住说话",row=7,longClickable=true))) }
    @Test fun genericChatRowIsNotAControl() { assertNull(hit(node(cls="android.view.View",description="按住说话",row=7,longClickable=true))) }
    @Test fun sentenceContainingWordsStillExtracts() { assertNull(hit(node(text="聊天消息里写了按住说话四个字"))) }
    @Test fun switchToVoiceIsNotRecorder() { assertNull(hit(node(text="切换到按住说话"))) }
    @Test fun videoRecordingIsNotImplemented() { assertNull(hit(node(text="按住录像"))) }
    @Test fun prosePunctuationDoesNotGetRemoved() { assertFalse(HoldControlPolicy.isVoiceLabel("“按住说话”")) }
    @Test fun exactNoninteractiveButtonIsNotControl() { assertNull(hit(node(clickable=false))) }
    @Test fun realLongPressButtonCanBeAControl() { assertNotNull(hit(node(clickable=false,longClickable=true))) }
    @Test fun standardClickCapabilityCanMakeRealButtonActionable() { assertNotNull(hit(node(clickable=false,actions=listOf(NodeCapturePolicy.Action(16))))) }
    @Test fun customVoiceActionOnCustomViewIsStrongEvidence() { assertNotNull(hit(node(text="",cls="android.view.View",clickable=false,actions=listOf(NodeCapturePolicy.Action(12345,"Hold to Talk"))))) }
    @Test fun genericLongPressActionDoesNotProveRecording() { assertNull(hit(node(text="",cls="android.view.View",clickable=false,actions=listOf(NodeCapturePolicy.Action(32,"长按"))))) }
    @Test fun customDescribedInteractiveViewIsControl() { assertNotNull(hit(node(text="",description="按住说话",cls="android.view.View"))) }
    @Test fun genericClickableTextIsNotEnough() { assertNull(hit(node(cls="android.view.View",longClickable=true))) }
    @Test fun realParentButtonIncludesPaddedHitArea() {
        val button=node(id=1,text="",bounds=rect)
        val label=node(id=2,cls="android.widget.TextView",clickable=false,parent=1,bounds=CaptureBounds(350,140,450,180))
        assertEquals(1,hit(button,label)?.controlId)
    }
    @Test fun realParentChainCanPassThroughNonInteractiveLayout() {
        val button=node(id=1,text="")
        val layout=node(id=2,text="",cls="android.widget.LinearLayout",clickable=false,parent=1)
        val label=node(id=3,cls="android.widget.TextView",clickable=false,parent=2)
        assertEquals(1,hit(button,layout,label)?.controlId)
    }
    @Test fun unrelatedGeometryIsNeverAPerParentChain() {
        assertNull(hit(node(id=1,text=""),node(id=2,cls="android.widget.TextView",clickable=false)))
    }
    @Test fun nearestInteractiveMessageStopsClimbing() {
        assertNull(hit(node(id=1,text=""),node(id=2,text="",cls="android.widget.FrameLayout",parent=1),
            node(id=3,cls="android.widget.TextView",clickable=false,parent=2)))
    }
    @Test fun foreignLabelIsRejected() { assertNull(hit(node(owner="other.app"))) }
    @Test fun foreignParentIsRejected() {
        assertNull(hit(node(id=1,text="",owner="other.app"),node(id=2,cls="android.widget.TextView",clickable=false,parent=1)))
    }
    @Test fun invisibleLabelIsRejected() { assertNull(hit(node(visible=false))) }
    @Test fun invisibleParentIsRejected() {
        assertNull(hit(node(id=1,text="",visible=false),node(id=2,cls="android.widget.TextView",clickable=false,parent=1)))
    }
    @Test fun disabledButtonIsRejected() { assertNull(hit(node(enabled=false))) }
    @Test fun missingParentIsNotGuessed() { assertNull(hit(node(cls="android.widget.TextView",clickable=false,parent=99))) }
    @Test fun duplicateParentIdsAreNotGuessed() {
        assertNull(hit(node(id=1,text=""),node(id=1,text=""),node(id=2,cls="android.widget.TextView",clickable=false,parent=1)))
    }
    @Test fun cycleIsBoundedAndDoesNotManufactureControl() {
        assertNull(hit(node(id=1,cls="android.widget.TextView",clickable=false,parent=2),
            node(id=2,text="",cls="android.widget.FrameLayout",clickable=false,parent=1)))
    }
    @Test fun realParentMustAlsoContainItsLabel() {
        assertNull(hit(node(id=1,text="",bounds=CaptureBounds(0,0,100,90)),node(id=2,cls="android.widget.TextView",clickable=false,parent=1)))
    }
    @Test fun hitOutsideButtonIsAllowed() { assertNull(HoldControlPolicy.hit(listOf(node()),pkg,700f,170f)) }
    @Test fun rightEdgeIsHalfOpen() { assertNull(HoldControlPolicy.hit(listOf(node()),pkg,600f,170f)) }
    @Test fun nanPointIsNotAControl() { assertNull(HoldControlPolicy.hit(listOf(node()),pkg,Float.NaN,170f)) }
    @Test fun qqIsNotChangedByThisAdaptation() { assertNull(HoldControlPolicy.hit(listOf(node(owner="com.tencent.mobileqq")),"com.tencent.mobileqq",300f,170f)) }
}
