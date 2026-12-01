package com.hyperboom.core;

import org.junit.Test;
import static org.junit.Assert.*;

public final class SystemUiWindowPolicyTest {
    private static String window(int n, String title, String owner, String type, int display,
                                 String visibility, boolean surface, boolean onScreen, boolean visible) {
        return "  Window #" + n + " Window{abc" + n + " u0 " + title + "}:\n" +
                "    mDisplayId=" + display + " mSession=Session{abc}\n" +
                "    mOwnerUid=1000 package=" + owner + " appop=NONE\n" +
                "    mAttrs={(0,0)(fillxfill) ty=" + type + " fmt=TRANSLUCENT}\n" +
                "    mViewVisibility=0x" + visibility + " mHaveFrame=true\n" +
                "    mHasSurface=" + surface + " isReadyForDisplay()=" + onScreen + "\n" +
                "    Frames: display=[0,0][1280,2772] frame=[0,0][1280,2772]\n" +
                "    isOnScreen=" + onScreen + "\n    isVisible=" + visible + "\n";
    }
    private static String app() {
        return window(99, "example.app/.Main", "example.app", "BASE_APPLICATION", 0, "0", true, true, true);
    }
    private static String reason(String panel) {
        return SystemUiWindowPolicy.exclusionReason(panel + app(), 0);
    }
    private static String open(String title, String owner, String type) {
        return window(0, title, owner, type, 0, "0", true, true, true);
    }
    private static void blocked(String dump) {
        assertEquals(SystemUiWindowPolicy.EXCLUDED_SYSTEM_UI, reason(dump));
    }

    @Test public void notificationShadeWhileUnderlyingActivityHasFocus() {
        blocked(open("NotificationShade", "com.android.systemui", "NOTIFICATION_SHADE") +
                "mCurrentFocus=Window{abc99 u0 example.app/.Main}\n");
    }
    @Test public void noFocusIsNeeded() {
        blocked(open("NotificationShade", "com.android.systemui", "NOTIFICATION_SHADE"));
    }
    @Test public void controlCenterPluginOverlay() {
        blocked(open("ControlCenterWindow", "miui.systemui.plugin", "APPLICATION_OVERLAY"));
    }
    @Test public void controlCenterOwnerIsSystemUi() {
        blocked(open("MiuiControlCenter", "com.android.systemui", "STATUS_BAR_SUB_PANEL"));
    }
    @Test public void notificationModalSubPanel() {
        blocked(open("NotificationModalWindowManager", "com.android.systemui", "STATUS_BAR_SUB_PANEL"));
    }
    @Test public void numericNotificationShadeType() {
        blocked(open("VendorShade", "vendor.ui", "2040"));
    }
    @Test public void numericStatusPanelTypes() {
        blocked(open("VendorPanel", "vendor.ui", "2014"));
        blocked(open("VendorSubPanel", "vendor.ui", "2017"));
    }
    @Test public void tokenTypeFallback() {
        String dump = open("VendorShade", "vendor.ui", "2040")
                .replace("ty=2040", "") + " mToken=WindowToken{xyz type=2040 token}-topChild=Window{xyz}\n";
        blocked(dump);
    }
    @Test public void closedShadeIsNotBlocked() {
        assertNull(reason(window(0, "NotificationShade", "com.android.systemui", "NOTIFICATION_SHADE",
                0, "4", false, false, false)));
    }
    @Test public void closedControlCenterWithRetainedSurfaceIsNotBlocked() {
        assertNull(reason(window(0, "ControlCenterWindow", "miui.systemui.plugin", "APPLICATION_OVERLAY",
                0, "4", true, true, true)));
    }
    @Test public void goneNotificationModalIsNotBlocked() {
        assertNull(reason(window(0, "NotificationModalWindowManager", "com.android.systemui", "STATUS_BAR_SUB_PANEL",
                0, "8", true, true, true)));
    }
    @Test public void hiddenSurfaceCannotContributePixels() {
        assertNull(reason(window(0, "NotificationShade", "com.android.systemui", "NOTIFICATION_SHADE",
                0, "0", false, false, false)));
    }
    @Test public void obscuredDisplayedPanelStillExcluded() {
        blocked(window(0, "NotificationShade", "com.android.systemui", "NOTIFICATION_SHADE",
                0, "0", true, true, false));
    }
    @Test public void transparentPanelDoesNotBlock() {
        assertNull(reason(open("NotificationShade", "com.android.systemui", "NOTIFICATION_SHADE") + " alpha=0.0\n"));
    }
    @Test public void tinyNonzeroAlphaStillBlocks() {
        blocked(open("NotificationShade", "com.android.systemui", "NOTIFICATION_SHADE") + " alpha=0.01\n");
    }
    @Test public void normalThinStatusStripNeverBlocksApps() {
        assertNull(reason(open("StatusBar", "com.android.systemui", "STATUS_BAR")
                .replace("(fillxfill)", "(fillx152)").replace("frame=[0,0][1280,2772]", "frame=[0,0][1280,152]")));
    }
    @Test public void expandedLegacyStatusBarHostIsBlocked() {
        blocked(open("StatusBar", "com.android.systemui", "STATUS_BAR"));
    }
    @Test public void expandedLegacyHostWithNumericBoundsIsBlocked() {
        blocked(open("StatusBar", "com.android.systemui", "2000").replace("(fillxfill)", "(1280x2772)"));
    }
    @Test public void navigationStripDoesNotBlockApps() {
        assertNull(reason(open("NavigationBar0", "com.android.systemui", "NAVIGATION_BAR")));
    }
    @Test public void dynamicIslandPluginIsNotAControlCenter() {
        assertNull(reason(open("DynamicIslandWindow", "miui.systemui.plugin", "KEYGUARD_DIALOG")));
    }
    @Test public void systemUiDragTargetIsNotAControlCenter() {
        assertNull(reason(open("MiuiShellDropTarget", "com.android.systemui", "DRAG")));
    }
    @Test public void appNamedControlCenterIsNotSystemPanel() {
        assertNull(reason(open("ControlCenterApp", "example.app", "BASE_APPLICATION")));
    }
    @Test public void unrelatedVirtualDisplayPanelDoesNotBlockPhone() {
        assertNull(reason(window(0, "NotificationShade", "com.android.systemui", "NOTIFICATION_SHADE",
                2, "0", true, true, true)));
    }
    @Test public void validOrdinaryWindowSnapshotIsAllowed() {
        assertNull(SystemUiWindowPolicy.exclusionReason(app(), 0));
    }
    @Test public void emptySnapshotFailsClosed() {
        assertEquals(SystemUiWindowPolicy.STATE_UNAVAILABLE, SystemUiWindowPolicy.exclusionReason(null, 0));
        assertEquals(SystemUiWindowPolicy.STATE_UNAVAILABLE, SystemUiWindowPolicy.exclusionReason("", 0));
    }
    @Test public void permissionDeniedOutputFailsClosed() {
        assertEquals(SystemUiWindowPolicy.STATE_UNAVAILABLE,
                SystemUiWindowPolicy.exclusionReason("Permission Denial: can't dump window", 0));
    }
    @Test public void truncatedPanelMetadataFailsClosed() {
        assertEquals(SystemUiWindowPolicy.STATE_UNAVAILABLE,
                reason("  Window #0 Window{abc u0 NotificationShade}:\n mDisplayId=0 ty=NOTIFICATION_SHADE\n"));
    }
    @Test public void missingPanelDisplayFailsClosed() {
        assertEquals(SystemUiWindowPolicy.STATE_UNAVAILABLE,
                reason(open("NotificationShade", "com.android.systemui", "NOTIFICATION_SHADE")
                        .replace("mDisplayId=0", "displayUnavailable")));
    }
    @Test public void exclusionsAreNotNoText() {
        assertTrue(SystemUiWindowPolicy.isExclusion(SystemUiWindowPolicy.EXCLUDED_SYSTEM_UI));
        assertTrue(SystemUiWindowPolicy.isExclusion(SystemUiWindowPolicy.STATE_UNAVAILABLE));
        assertFalse(SystemUiWindowPolicy.isExclusion("no_text"));
        assertFalse(SystemUiWindowPolicy.isExclusion(null));
    }
    @Test public void actualRootPackageIncludesPluginOwner() {
        assertTrue(SystemUiWindowPolicy.isSystemUiPackage("com.android.systemui"));
        assertTrue(SystemUiWindowPolicy.isSystemUiPackage("miui.systemui.plugin"));
        assertFalse(SystemUiWindowPolicy.isSystemUiPackage("example.app"));
    }
}
