package com.hyperboom.capture

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.Rect
import android.os.Bundle
import com.hyperboom.capture.root.NodeCapturePolicy
import java.io.File
import org.json.JSONObject

/** Fabricated Android payload/reflection tests only: no UI, Activity, accessibility connection or screenshot. */
object WeChatResilienceProbeMain {
    class Injector(private val pkg:String){fun getPkgName()=pkg}
    class Event(private val pkg:String,private val payload:Map<String,Map<String,Any>>,private val control:String?=null){
        fun getInjectorToken()=Injector(pkg)
        fun getParams(key:String):Map<String,Any>?=payload[key]
        fun getPropertyMap():Map<String,String> = if(control!=null)mapOf("coordinate" to "650-220","observe_control_event" to control) else mapOf("coordinate" to "650-220")
    }
    open class EndpointFixture {
        private val mCallback=Any()
        private val mContentToken=Any()
        private var sIsTaskFinished=false
        private var sIsClipboardViewShowing=false
        private var sInjectorPackage=PortalRoutingPolicy.WECHAT
        var registered=0
        private fun registerContentListener(){registered++}
        fun token()=mContentToken
        fun finished()=sIsTaskFinished
        fun clipboard(value:Boolean){sIsClipboardViewShowing=value}
    }
    class InheritedEndpoint:EndpointFixture()
    class ManagerFixture{
        var token:Any?=null
        fun unregisterContentListener(value:Any){token=value}
    }
    @JvmStatic fun main(args:Array<String>){
        try{
            require(args.size==1)
            var checks=0
            fun verify(value:Boolean,message:String){check(value){message};checks++}
            val row=NodeCapturePolicy.Node(1,CaptureBounds(0,100,1280,320),description="合成联系人姓名",
                className="android.view.View",childCount=3,clickable=true,listRow=true,rowId=1)
            verify(NodeCapturePolicy.select(listOf(row),650f,220f,2f).route==NodeCapturePolicy.Route.TEXT,"container row description")
            verify(!NodeCapturePolicy.isImage(row.copy(childCount=0),2f),"wide row is not photograph")
            val text=NodeCapturePolicy.Node(2,CaptureBounds(200,180,900,260),text="合成姓名",className="android.widget.TextView",depth=3,rowId=1)
            verify(NodeCapturePolicy.select(listOf(row,text),650f,220f,2f).node?.id==2,"precise actual descendant text")
            val next=row.copy(id=4,bounds=CaptureBounds(0,320,1280,540),rowId=4)
            verify(!NodeCapturePolicy.sameTextScope(row,next),"separate rows cannot merge")
            val icon=NodeCapturePolicy.Node(3,CaptureBounds(30,180,130,280),description="头像",className="android.widget.ImageView",depth=3,rowId=1)
            verify(NodeCapturePolicy.select(listOf(row,icon,text),100f,220f,2f).route!=NodeCapturePolicy.Route.TEXT,"tiny avatar not parent contact name")
            val bundle=Bundle().apply{
                putCharSequence("viewContent"," 微信合成列表正文 ")
                putParcelable("view_rect",Rect(0,100,1280,320))
                putParcelableArray("touch_points",arrayOf(PointF(650f,220f)))
            }
            val event=Event(PortalRoutingPolicy.WECHAT,mapOf("text_pick" to mapOf("pick_mode" to bundle)))
            verify(NativePortalEventReader.readAny(event)?.text=="微信合成列表正文","Binder payload before state gate")
            verify(NativePortalEventReader.readAny(Event(PortalRoutingPolicy.QQ,mapOf("text_pick" to mapOf("pick_mode" to "QQ 合成正文"))))?.text=="QQ 合成正文","QQ Binder text still supported")
            verify(NativePortalEventReader.readAny(Event("other.app",mapOf("text_pick" to mapOf("pick_mode" to bundle))))==null,"unsupported app")
            for(control in listOf("257","258"))verify(NativePortalEventReader.readAny(Event(PortalRoutingPolicy.WECHAT,mapOf("text_pick" to mapOf("pick_mode" to bundle)),control))==null,"control $control cannot replay text")
            val bitmap=Bitmap.createBitmap(320,240,Bitmap.Config.ARGB_8888)
            try{
                val image=Bundle().apply{putParcelable("view_rect",Rect(0,100,1280,700));putParcelable("viewBitmap",bitmap)}
                val imageEvent=Event(PortalRoutingPolicy.WECHAT,mapOf("image_pick" to mapOf("image_pick_mode" to image)))
                verify(NativePortalEventReader.readAny(imageEvent)?.image==true,"fresh real image evidence")
                verify(NativePortalEventReader.readAny(Event(PortalRoutingPolicy.WECHAT,mapOf("image_pick" to mapOf("image_pick_mode" to image)),"257"))==null,"control cannot replay image")
                verify(!bitmap.isRecycled&&bitmap.width==320,"no native bitmap ownership change")
                val other=Bundle().apply{putParcelable("view_rect",Rect(0,100,1280,700))}
                verify(NativePortalEventReader.readAny(Event(PortalRoutingPolicy.WECHAT,mapOf("image_pick" to mapOf("image_pick_mode" to other))))==null,"OTHER is not a confirmed photograph")
            }finally{bitmap.recycle()}
            val service=InheritedEndpoint();val manager=ManagerFixture()
            verify(PortalNativeEndpoint.callback(service)!=null,"inherited native callback field")
            verify(!service.finished(),"synthetic busy flag starts false")
            PortalNativeEndpoint.refresh(service,manager)
            verify(manager.token===service.token()&&service.registered==1,"native token reused and listener refreshed once")
            verify(service.finished(),"only suppressed supported native task released")
            val clipboard=EndpointFixture();clipboard.clipboard(true)
            verify(!PortalNativeEndpoint.finishSuppressedTask(clipboard)&&!clipboard.finished(),"clipboard state not reset")
            val recovery=PortalRecoveryPolicy()
            verify(!recovery.observe(PortalRoutingPolicy.WECHAT,1,1000,false,false,false,"no_text"),"first miss cannot refresh")
            verify(recovery.observe(PortalRoutingPolicy.WECHAT,2,2000,false,false,false,"no_text"),"two native-dependent misses request refresh")
            verify(!recovery.observe(PortalRoutingPolicy.WECHAT,3,3000,false,false,false,"no_text"),"cooldown enforced")
            verify(PortalRecoveryPolicy.authorized(10372,10372,PortalRoutingPolicy.WECHAT,1000,1500),"trusted shared identity")
            verify(!PortalRecoveryPolicy.authorized(0,10372,PortalRoutingPolicy.WECHAT,1000,1500),"root shell cannot spoof app refresh sender")
            verify(!PortalRecoveryPolicy.authorized(-1,10372,PortalRoutingPolicy.WECHAT,1000,1500),"missing identity denied")
            verify(PortalRoutingPolicy.permitsOcr(PortalRoutingPolicy.WECHAT,false),"user requested WeChat fallback OCR")
            verify(PortalRoutingPolicy.permitsOcr(PortalRoutingPolicy.QQ,false),"user requested QQ fallback OCR")
            verify(PortalRoutingPolicy.permitsOcr(PortalRoutingPolicy.WECHAT,true),"confirmed picture OCR retained")
            val output=File(args[0]).apply{check(isDirectory||mkdirs())}
            File(output,"wechat-resilience-probe.json").writeText(JSONObject().put("passed",true).put("checks",checks)
                .put("type","synthetic_android_payload_reflection_and_production_policies")
                .put("noGui",true).put("noUiAutomation",true).put("noScreenCapture",true)
                .put("notManualWechatEndToEnd",true).toString(2))
            println("WECHAT_RESILIENCE_PROBE_PASS checks=$checks no_gui=true no_screen=true")
            System.out.flush();Runtime.getRuntime().halt(0)
        }catch(error:Throwable){error.printStackTrace();System.err.flush();Runtime.getRuntime().halt(1)}
    }
}
