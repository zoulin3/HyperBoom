package com.hyperboom.capture

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PressContentWindowContractTest {
    private fun root():File=generateSequence(File(System.getProperty("user.dir"))){it.parentFile}.first{File(it,"app/build.gradle.kts").isFile}
    private fun source(path:String)=File(root(),"app/src/main/kotlin/com/hyperboom/$path").readText()
    @Test fun downRecordsWindowBeforeTheNativeMenuAndEnablesWechatRootPrefetch() {
        val s=source("service/BoomRunService.kt")
        assertTrue(s.contains("SystemUiWindowGuard.downWindow(pkg,x,y,portalGestureStartedAt)"))
        val pre=s.substringAfter("private fun prefetchRootNodes(").substringBefore("private fun takePrefetch(")
        assertFalse(pre.contains("PortalRoutingPolicy.supports(pkg)) return"))
        assertTrue(pre.contains("pressContentWindow = origin"))
    }
    @Test fun nativeCacheDoesNotManufactureEmptyPasswordSafety() {
        val s=source("service/BoomRunService.kt").substringAfter("var outcome = when").substringBefore("val rootFinishedAt")
        assertTrue(s.contains("prefetchedHit.outcome"));assertFalse(s.contains("passwordRects = emptyList()"))
    }
    @Test fun everyRootReadCarriesThePinnedWindowAndPreferredId() {
        val s=source("service/BoomRunService.kt").substringAfter("private fun triggerCapture(")
        assertTrue(s.contains("portalImageBounds=imageBounds,pressContentWindow=origin?.window"))
        assertTrue(s.contains("preferredWindowId=origin?.windowId ?: -1"))
        assertEquals(2,Regex("readCurrentSource\\(nativeSignal\\?\\.imageBounds\\)").findAll(s).count())
        assertTrue(source("capture/root/RootNodeClient.kt").contains("\"press_content_window\""))
    }
    @Test fun rootFallbackRefreshesOriginalRootAndNeverSwitchesToActivePopup() {
        val s=source("capture/root/RootNodeMain.kt")
        assertTrue(s.contains("live.refresh()"));assertTrue(s.contains("knownContentId || safeUnfocusedContent"));assertTrue(s.contains("validation?.nativePopupFocused != true"))
        assertTrue(s.contains("window.id != preferredId && validation?.nativePopupFocused == true && window.isFocused"))
        assertTrue(s.contains("origin.bounds.androidRect()"))
    }
    @Test fun originalWindowIsRevalidatedAtPublication() {
        assertTrue(source("service/BoomRunService.kt").contains("SystemUiWindowGuard.validateContentOrigin(it,x,y)"))
    }
    @Test fun ocrUsesOriginalContentBoundsButDoesNotIgnoreMenuPixels() {
        val s=source("capture/root/PressWindowSnapshot.kt")
        assertTrue(s.contains("pressedToken: String? = null"));assertTrue(s.contains("occlusions.add(Rect(obstacle))"))
        assertFalse(s.contains("nativePopupBounds"))
        assertTrue(source("capture/root/RootNodeMain.kt").contains("PressWindowSnapshot.parseDetailed(dump,pressedToken,nativePopupTokens)"))
    }
    @Test fun newWindowPinHasNoFrameLoopScreenshotOrUiOperation() {
        val s=source("capture/PressContentWindow.kt")
        for(forbidden in listOf("withFrameNanos","takeScreenshot(","startActivity(","force-stop","Thread.sleep"))assertFalse(s.contains(forbidden))
        assertTrue(s.contains("w.parent==origin.token"));assertTrue(s.contains("w.uid!=origin.ownerUid"))
    }

    @Test fun realAttachmentMetadataIsRequestedInSameBoundedSnapshot() {
        assertTrue(source("core/SystemUiWindowGuard.kt").contains("dumpsys -t 1 window -a"))
        val java=File(root(),"app/src/main/java/com/hyperboom/core/SystemUiWindowPolicy.java").readText()
        assertTrue(java.contains("\"1\", \"window\", \"-a\""))
    }

    @Test fun windowHeaderRegexEscapesLiteralClosingBraceForAndroidIcu() {
        val s=source("capture/PressContentWindow.kt")
        assertFalse(s.contains("([^}]+)}:"))
    }
}
