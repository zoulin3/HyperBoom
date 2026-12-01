package com.hyperboom.capture

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class WeChatResilienceContractTest {
    private fun root():File=generateSequence(File(System.getProperty("user.dir"))){it.parentFile}.first{File(it,"app/build.gradle.kts").isFile}
    private fun source(path:String)=File(root(),"app/src/main/kotlin/com/hyperboom/$path").readText()
    @Test fun rootHitsNoLongerWaitForNativeCallbacks() {
        val s=source("service/BoomRunService.kt").substringAfter("// At short holds").substringBefore("nativeFinishedAt =")
        assertTrue(s.contains("outcome.result == null"));assertFalse(s.contains("outcome.result != null ||"))
    }
    @Test fun realCollectionSemanticsAndParentChainAreRetained() {
        val s=source("capture/root/RootNodeMain.kt")
        assertTrue(s.contains("node.collectionItemInfo"));assertTrue(s.contains("node.collectionInfo"))
        assertTrue(s.contains("directListChild = isCollection, inheritedRowId = rowId"))
        assertTrue(s.contains("NodeCapturePolicy.sameTextScope(a.node, b.node)"))
    }
    @Test fun accessFlagsAreAppliedAndReadBackRatherThanAssumed() {
        val s=source("capture/root/RootNodeMain.kt")
        assertTrue(s.contains("FLAG_INCLUDE_NOT_IMPORTANT_VIEWS"));assertTrue(s.contains("FLAG_REPORT_VIEW_IDS"));assertTrue(s.contains("node access flags="))
    }
    @Test fun binderCapturePrecedesNativeGateAndAlwaysProceeds() {
        val s=source("hook/portal/WeChatPortalCapture.kt").substringAfter("private fun installIncoming(").substringBefore("private fun findMethod(")
        assertTrue(s.contains("\"onContentReceived\""));assertTrue(s.indexOf("NativePortalEventReader.readAny(") < s.indexOf("chain.proceed()"))
        assertTrue(s.contains("insideIncoming.remove()"));assertTrue(s.contains("finally"))
    }
    @Test fun taskCleanupIsInFinallyAndSourceScoped() {
        val hook=source("hook/portal/WeChatPortalCapture.kt").substringAfter("// Native task starts").substringBefore("findMethod(cls, \"onCreate\"")
        assertTrue(hook.contains("finally"));assertTrue(hook.contains("resetTaskFlag(chain.thisObject)"))
        val endpoint=source("capture/PortalNativeEndpoint.kt")
        assertTrue(endpoint.contains("sIsClipboardViewShowing"));assertTrue(endpoint.contains("PortalRoutingPolicy.supports"));assertFalse(endpoint.contains("cancelTask("))
    }
    @Test fun listenerRefreshIsAuthorizedRateLimitedAndHasNoGuiOrRestart() {
        val client=source("service/PortalRecoveryClient.kt");val bridge=source("hook/portal/PortalRecoveryBridge.kt")
        assertTrue(client.contains("setShareIdentityEnabled(true)"));assertTrue(client.contains(".setPackage(PortalSuppressHooks.PORTAL_PACKAGE)"))
        assertTrue(bridge.contains("PortalRecoveryPolicy.authorized(sentFromUid"));assertTrue(bridge.contains("COOLDOWN_MS"));assertTrue(bridge.contains("pending.finish()"))
        for(s in listOf(client,bridge,source("capture/PortalRecoveryPolicy.kt"))) {
            assertFalse(s.contains("force-stop"));assertFalse(s.contains("startActivity"));assertFalse(s.contains("while ("));assertFalse(s.contains("withFrameNanos"))
        }
    }
    @Test fun controlEventsNeverReplayOldTextAndImages() {
        assertTrue(source("capture/NativePortalEventReader.kt").contains("containsKey(\"observe_control_event\")"))
    }
    /**
     * 现场调试入口不能被 -keep 保住。
     *
     * 2026-12-01 起 `WeChatResilienceProbeMain` 等一批 `*ProbeMain` 不再保留：
     * 它们只该在开发机上用，进 release 包等于随包附送内部工具。
     * 这条测试从"必须保留"翻成"必须不保留"。
     */
    @Test fun probeFixturesAreNotKeptInReleaseBuild() {
        val rules = File(root(), "app/proguard-rules.pro").readText()
        assertTrue(
            "-keep 里不能出现 WeChatResilienceProbeMain，否则它会进 release 包",
            !rules.contains("WeChatResilienceProbeMain"),
        )
        /* 但真正需要的四个 app_process 入口必须还被点名保留。 */
        for (kept in listOf("TouchDaemon", "RootNodeMain", "ProbeIoctl", "ProbeTouchDevice")) {
            assertTrue("必须保留 $kept", rules.contains(kept))
        }
    }
    @Test fun explicitlyRequestedTextFallbackStillRequiresValidatedRootRegion() {
        assertTrue(PortalRoutingPolicy.permitsOcr(PortalRoutingPolicy.WECHAT,false))
        assertTrue(PortalRoutingPolicy.permitsOcr(PortalRoutingPolicy.QQ,false))
        assertTrue(source("service/BoomRunService.kt").contains("outcome.canOcr && com.hyperboom.capture.PortalRoutingPolicy.permitsOcr"))
    }
}
