package com.hyperboom.ui

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class UiCleanupContractTest {
    private fun source(name:String)=File("src/main/kotlin/com/hyperboom/$name").readText()
    private fun ui(name:String)=source("ui/$name")
    @Test fun mainPagerHasOnlyThreeTabsAndNoToolboxPage() {
        val s=ui("MainScreen.kt")
        assertTrue(s.contains("private const val PAGE_COUNT = 3"))
        assertTrue(s.contains("private const val PAGE_SETTINGS = 2"))
        assertFalse(s.contains("PAGE_TOOLS"));assertFalse(s.contains("ToolboxPage("))
        assertFalse(s.contains("NavigationItem(\"功能\""))
    }
    @Test fun allRemovedPreviewPagesAndRoutesAreActuallyGone() {
        for (name in listOf("BoomPanelPreviewPage.kt","TextPanelDemoPage.kt","ToolboxPage.kt"))assertFalse(File("src/main/kotlin/com/hyperboom/ui/$name").exists())
        val nav=ui("AppRoot.kt");val route=ui("Route.kt")
        assertFalse(nav.contains("Route.BoomPanelPreview"));assertFalse(route.contains("data object TextPanelDemo"))
        assertFalse(source("MainActivity.kt").contains("ACTION_PREVIEW"))
    }
    @Test fun actualWordPanelsAndAllToolboxBackendStillExist() {
        for(name in listOf("ui/overlay/TextPanel.kt","ui/overlay/BoomSplitPanel.kt","service/FloatingBallController.kt","service/BoomRunService.kt"))assertTrue(File("src/main/kotlin/com/hyperboom/$name").isFile)
        assertTrue(File("src/main/kotlin/com/hyperboom/toolbox").isDirectory)
    }
    @Test fun hidingBallPreferenceDoesNotChangeStoredValueOrController() {
        val s=ui("BoomSettingsPage.kt")
        assertFalse(s.contains("checked = settings.showBall"));assertFalse(s.contains("persistShowBall("))
        assertTrue(ui("Route.kt").contains("fun persistShowBall(value: Boolean)"))
        assertTrue(source("core/Prefs.kt").contains("var showBall"))
    }
    @Test fun requestedDragTitleAndDescriptionAreExact() {
        val strings=File("src/main/res/values/strings.xml").readText()
        assertTrue(strings.contains("<string name=\"expand_on_drag\">长按拖动识别球</string>"))
        assertTrue(strings.contains("<string name=\"expand_on_drag_summary\">长按后支持继续拖动识别球</string>"))
    }
    @Test fun systemLongPressOnlyLostRootDisclaimerNotItsWritePath() {
        val s=ui("BoomSettingsPage.kt")
        assertFalse(s.contains("（需 root）"))
        assertTrue(s.contains("SystemLongPress.write(target)"))
        assertTrue(s.contains("SystemLongPress.read(context)"))
    }
    @Test fun existingSettingsIconsHaveSameSizeAndFullForegroundAsTabs() {
        val s=ui("SettingsPage.kt")
        assertTrue(s.contains("SETTINGS_ICON_SIZE = NavigationBarDefaults.IconSize"))
        assertFalse(s.contains("onSurfaceVariantSummary"));assertFalse(s.contains(".size(20.dp)"))
        assertTrue(s.contains("tint = MiuixTheme.colorScheme.onSurface"))
        assertTrue(ui("MainScreen.kt").contains("modifier = Modifier.size(SETTINGS_ICON_SIZE)"))
    }
    @Test fun aboutHasNeutralHeroAndOnlyAppNameVersion() {
        val s=ui("AboutPage.kt")
        assertTrue(s.contains("Text(\"HyperBoom\""));assertTrue(s.contains("Text(\"v\$version\""))
        assertTrue(s.contains("if (dark) Color.Black else Color.White"))
        assertTrue(s.contains("if (dark) Color.White else Color.Black"))
        assertFalse(s.contains("appVersionLine()"));assertFalse(s.contains("ctx.packageName"))
        assertFalse(s.contains("Brush."));assertFalse(s.contains("作者"))
    }
    @Test fun aboutRemovedWorkPrincipleTriggerAndPrivacySections() {
        val s=ui("AboutPage.kt")
        for(label in listOf("工作原理","触发方式","触摸方式","不采集内容","报告不含正文"))assertFalse(label,s.contains(label))
        assertFalse(s.contains("SmallTitle(text = \"隐私\")"))
        assertTrue(s.contains("长按取词 · 离线识别"))
    }
    @Test fun verifiedOpenSourceProjectsAndLicensesAreExactlyAttributed() {
        assertEquals(listOf("novatext","miuix"),OpenSourceCredits.libraries.map{it.id})
        assertEquals("https://github.com/CashewTeam/BigBang_NovaText",OpenSourceCredits.find("novatext")!!.repository)
        assertEquals("GPL-3.0",OpenSourceCredits.find("novatext")!!.license)
        assertEquals("https://github.com/compose-miuix-ui/miuix",OpenSourceCredits.find("miuix")!!.repository)
        assertEquals("Apache-2.0",OpenSourceCredits.find("miuix")!!.license)
    }
    @Test fun licensesAndOriginalNoticeAreBundledOffline() {
        for(entry in OpenSourceCredits.libraries)for(asset in entry.assets)assertTrue(File("src/main/assets/$asset").isFile)
        val notice=File("src/main/assets/licenses/novatext-notice.txt").readText()
        assertTrue(notice.contains("SmartisanTech"));assertTrue(notice.contains("Apache License 2.0"))
        assertNull(OpenSourceCredits.find("unverified-project"))
    }
    @Test fun licenseDetailsUseSamePredictiveBackStackNotOverlay() {
        val s=ui("AppRoot.kt")
        assertTrue(s.contains("entry<Route.License>(swipeDismiss = swipeDismiss)"))
        assertTrue(s.contains("OpenSourceLicensePage(libraryId = route.libraryId"))
        assertTrue(s.contains("NavigationBackHandler("))
    }
    @Test fun clearEntryIsVisibleWhenLoggingOffAndRequiresConfirmation() {
        val s=ui("SettingsPage.kt");assertTrue(s.contains("ClearLogsPreference()"))
        val clear=ui("LogClearPreference.kt")
        assertTrue(clear.contains("OverlayDialog("));assertTrue(clear.contains("LogMaintenance.clearAll()"))
        assertTrue(clear.contains("withContext(Dispatchers.IO)"));assertTrue(clear.contains("Text(\"取消\")"))
    }
    @Test fun logClearRemovesBufferedFilesAndRejectsQueuedResurrection() {
        val boom=source("core/BoomLog.kt");val debug=source("core/DebugTrace.kt")
        assertTrue(boom.contains("pending.clear()"));assertTrue(boom.contains("LogClearPolicy.clear(logDir(), \"boom\")"))
        assertTrue(debug.contains("writeGeneration.invalidate()"));assertTrue(debug.contains("writeGeneration.accepts(ticket)"))
        assertTrue(source("core/LogMaintenance.kt").contains("BoomLog.clear() + DebugTrace.clear()"))
    }
    @Test fun preferenceKeysAndActualDragBehaviorRemainWired() {
        val s=ui("BoomSettingsPage.kt")
        assertTrue(s.contains("settings.persistExpandOnDrag(it)"));assertTrue(s.contains("BoomRunService.refresh(context)"))
        assertTrue(s.contains("settings.persistWebSearchEngine(it)"));assertTrue(s.contains("settings.persistDictSearchEngine(it)"))
        assertTrue(source("service/BoomRunService.kt").contains("triggerCapture(lastDragX, lastDragY)"))
    }
}
