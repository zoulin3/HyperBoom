package com.hyperboom.capture

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.hyperboom.capture.root.HoldControlPolicy
import com.hyperboom.capture.root.NodeCapturePolicy
import com.hyperboom.capture.root.RootNodeMain
import com.hyperboom.touch.PointerContactState
import java.io.File
import org.json.JSONObject

/** Synthetic Android nodes + production mapper/policies only. No UiAutomation, screen,
 * microphone, touch injection, message send, or changes to any app/preferences/logs. */
object VoiceControlProbeMain {
    @JvmStatic fun main(args: Array<String>) {
        try {
            require(args.size == 1)
            var checks=0
            fun verify(ok: Boolean,label: String) { check(ok) { label };checks++ }
            val pkg=HoldControlPolicy.WECHAT
            fun fact(id: Int=1,text: String="按住 说话",cls: String="android.widget.Button",
                clickable: Boolean=true,longClickable: Boolean=false,description: String="",
                parent: Int?=null,rect: Rect=Rect(100,100,600,220),visible: Boolean=true,
                enabled: Boolean=true,action: String?=null,viewId: String=""): NodeCapturePolicy.Node {
                val node=AccessibilityNodeInfo.obtain()
                return try {
                    node.packageName=pkg;node.className=cls;node.text=text;node.contentDescription=description
                    node.isVisibleToUser=visible;node.isEnabled=enabled;node.isClickable=clickable;node.isLongClickable=longClickable
                    node.setBoundsInScreen(rect);node.viewIdResourceName=viewId
                    if(action!=null) node.addAction(AccessibilityNodeInfo.AccessibilityAction(0x010200ff,action))
                    RootNodeMain.snapshotControlNode(node,id,parent,pkg,rect)
                } finally { node.recycle() }
            }
            val idle=fact()
            verify(idle.clickable && idle.visible && idle.enabled && idle.packageName==pkg,"real Android node mapper")
            verify(HoldControlPolicy.hit(listOf(idle),pkg,300f,170f)?.controlId==1,"idle voice Button")
            for(label in listOf("按住\u00a0说\u3000话","松开 结束","松开手指，取消发送","Hold to Talk","Release to Send","Slide up to cancel")) {
                verify(HoldControlPolicy.hit(listOf(fact(text=label)),pkg,300f,170f)!=null,"state label $label")
            }
            val body=fact(cls="android.widget.TextView",clickable=false,longClickable=true)
            verify(body.longClickable,"longClickable is preserved")
            verify(HoldControlPolicy.hit(listOf(body),pkg,300f,170f)==null,"selectable body must remain readable")
            verify(NodeCapturePolicy.select(listOf(body),300f,170f,1f).route==NodeCapturePolicy.Route.TEXT,"normal root text route remains")
            verify(HoldControlPolicy.hit(listOf(fact(text="正文里的按住说话仍然能识别")),pkg,300f,170f)==null,"no substring blacklist")
            verify(HoldControlPolicy.hit(listOf(fact(text="切换到按住说话")),pkg,300f,170f)==null,"mode switch is not recording")
            val button=fact(id=10,text="")
            val label=fact(id=11,cls="android.widget.TextView",clickable=false,parent=10,rect=Rect(350,145,450,180))
            verify(label.parentId==10,"real traversal parent identity in mapper")
            verify(HoldControlPolicy.hit(listOf(button,label),pkg,300f,170f)?.controlId==10,"padded button uses real ancestry")
            verify(HoldControlPolicy.hit(listOf(button,label.copy(parentId=null)),pkg,300f,170f)==null,"geometric enclosure cannot invent ancestor")
            val action=fact(text="",cls="android.view.View",clickable=false,action="Hold to Talk")
            verify(action.actions.single().label=="Hold to Talk","actual Android custom action label is preserved")
            verify(HoldControlPolicy.hit(listOf(action),pkg,300f,170f)!=null,"voice custom action")
            verify(HoldControlPolicy.hit(listOf(fact(visible=false)),pkg,300f,170f)==null,"hidden button is not a target")
            verify(HoldControlPolicy.hit(listOf(fact(enabled=false)),pkg,300f,170f)==null,"disabled idle button is not interactive")
            verify(HoldControlPolicy.hit(listOf(idle),pkg,700f,170f)==null,"no hardcoded voice region")
            verify(HoldControlPolicy.hit(listOf(idle.copy(packageName="other.app")),pkg,300f,170f)==null,"same package required")
            verify(HoldControlPolicy.hit(listOf(idle.copy(packageName="com.tencent.mobileqq")),"com.tencent.mobileqq",300f,170f)==null,"QQ routing not changed")
            val voiceIds=com.hyperboom.capture.root.WeChatVoiceResource.verifiedIds(pkg,3180L)
            val disabledVoice=fact(text="",enabled=false,clickable=false,viewId=com.hyperboom.capture.root.WeChatVoiceResource.VOICE_BUTTON)
            verify(disabledVoice.viewId=="com.tencent.mm:id/p6x","actual Android resource-name mapper")
            verify(HoldControlPolicy.hit(listOf(disabledVoice),pkg,300f,170f,voiceIds)!=null,"verified voice survives transient disabled/blank state")
            verify(HoldControlPolicy.hit(listOf(disabledVoice),pkg,300f,170f,emptySet())==null,"unknown version cannot assume resource identity")
            verify(com.hyperboom.capture.root.WeChatVoiceResource.verifiedIds(pkg,3181L).isEmpty(),"version-gated obfuscated resource")
            verify(!com.hyperboom.capture.root.RootReplyIdentity.matches("100:2","100:1"),"late probe cannot contaminate next request")
            val lane=com.hyperboom.capture.root.RootRequestLane()
            verify(lane.acquire(true),"bounded request lane idle acquisition");lane.release()
            val contacts=PointerContactState()
            val gate=HoldControlGestureGate()
            gate.onPointerCount(contacts.update(0,41)!!);verify(gate.begin(100),"new DOWN")
            verify(gate.suppress(100,pkg),"lock original voice gesture")
            gate.onPointerCount(contacts.update(1,42)!!)
            gate.onPointerCount(contacts.update(0,-1)!!)
            verify(gate.isSuppressed && !gate.canBeginHostPress(),"primary UP while other finger remains does not unlock")
            verify(!gate.begin(101),"label change/extra DOWN cannot restart capture")
            gate.onPointerCount(contacts.update(1,-1)!!)
            verify(gate.allPointersReleased && gate.isSuppressed,"late UP/native relay after all-UP still excluded")
            gate.onPointerCount(contacts.update(0,43)!!)
            verify(gate.begin(101) && !gate.isSuppressed,"new physical contact cluster restores normal extraction")
            verify(!gate.suppress(100,pkg),"old async probe cannot reject new gesture")
            val output=File(args[0]).apply { check(isDirectory || mkdirs()) }
            val traceRoot=File(output,"trace-sandbox").apply { mkdirs() }
            val isolated=object: android.content.ContextWrapper(null) { override fun getFilesDir(): File = traceRoot }
            val unsafe=JSONObject().put("text","SYNTHETIC_PRIVATE_TEXT_MUST_NOT_BE_WRITTEN")
                .put("targetFacts",org.json.JSONArray().put(JSONObject().put("class","android.widget.Button")
                    .put("text","SYNTHETIC_PRIVATE_TEXT_MUST_NOT_BE_WRITTEN"))).toString()
            repeat(82) { VoiceGuardDiagnostics.record(isolated,1L,"synthetic","control_not_hit",true,12L,unsafe) }
            val trace=File(traceRoot,"diagnostics/voice-guard.jsonl")
            verify(trace.readLines().size==80 && trace.length()<=64000L,"diagnostics bounded to 80 metadata records")
            verify(!trace.readText().contains("SYNTHETIC_PRIVATE_TEXT_MUST_NOT_BE_WRITTEN"),"diagnostic allowlist removes all text fields")
            verify(trace.readLines().all { JSONObject(it).optJSONObject("nodeFacts")?.has("text") == false },"nested raw node text never saved")
            File(output,"voice-control-probe.json").writeText(JSONObject()
                .put("passed",true).put("checks",checks).put("type","synthetic_android_nodes_production_mapper_and_state")
                .put("noGui",true).put("noUiAutomation",true).put("noScreenCapture",true).put("noMicrophone",true)
                .put("noMessagesSent",true).put("notManualWechatEndToEnd",true).toString(2))
            println("VOICE_CONTROL_PROBE_PASS checks=$checks no_gui=true no_microphone=true no_messages=true")
            System.out.flush();Runtime.getRuntime().halt(0)
        } catch(error:Throwable) {
            error.printStackTrace();System.err.flush();Runtime.getRuntime().halt(1)
        }
    }
}
