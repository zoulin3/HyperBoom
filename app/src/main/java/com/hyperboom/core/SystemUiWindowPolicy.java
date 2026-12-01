package com.hyperboom.core;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * System panels are windows, not foreground Activities. Never infer their visibility from
 * mCurrentFocus, the foreground package, or their mere presence in the WindowManager dump.
 * This Android-independent policy is shared by the service and the root capture helper.
 */
public final class SystemUiWindowPolicy {
    public static final String EXCLUDED_SYSTEM_UI = "excluded_system_ui";
    public static final String STATE_UNAVAILABLE = "system_ui_state_unavailable";
    private static final int MAX_DUMP_BYTES = 1024 * 1024;
    private static final Pattern WINDOW = Pattern.compile(
            "^\\s*Window #\\d+ Window\\{([^ }]+) [^ }]+ ([^}]+)\\}:", Pattern.MULTILINE);
    private static final Pattern DISPLAY = Pattern.compile("\\bmDisplayId=(\\d+)\\b");
    private static final Pattern TYPE = Pattern.compile("\\bty=([A-Z_]+|\\d+)\\b");
    private static final Pattern TOKEN_TYPE = Pattern.compile("WindowToken\\{[^}]*\\btype=(\\d+)\\b");
    private static final Pattern OWNER = Pattern.compile("\\b(?:package=|pkg\\s*=\\s*)([A-Za-z0-9_.]+)");
    private static final Pattern VIEW = Pattern.compile("\\bmViewVisibility=0x([0-9a-fA-F]+)\\b");
    private static final Pattern ZERO_ALPHA = Pattern.compile("\\balpha=0(?:\\.0+)?(?=\\s|[)}]|$)");
    private static final Pattern FRAME = Pattern.compile(
            "\\bframe=\\[\\s*(-?\\d+),\\s*(-?\\d+)\\]\\[\\s*(-?\\d+),\\s*(-?\\d+)\\]");
    private static final Pattern DISPLAY_FRAME = Pattern.compile(
            "\\bdisplay=\\[\\s*(-?\\d+),\\s*(-?\\d+)\\]\\[\\s*(-?\\d+),\\s*(-?\\d+)\\]");
    private static final Set<String> PANEL_TYPES = Set.of(
            "NOTIFICATION_SHADE", "STATUS_BAR_PANEL", "STATUS_BAR_SUB_PANEL",
            "2040", "2014", "2017");
    private static final Set<String> SYSTEM_UI_PACKAGES = Set.of(
            "com.android.systemui", "com.miui.systemui", "miui.systemui.plugin",
            "com.android.systemui.plugin", "com.miui.systemui.plugin");

    private SystemUiWindowPolicy() {}

    public static boolean isSystemUiPackage(String packageName) {
        return packageName != null && SYSTEM_UI_PACKAGES.contains(packageName);
    }

    public static boolean isExclusion(String reason) {
        return EXCLUDED_SYSTEM_UI.equals(reason) || STATE_UNAVAILABLE.equals(reason);
    }

    /** Null = a valid snapshot with no displayed system panel. Unreadable = fail closed. */
    public static String exclusionReason(String dump, int displayId) {
        try {
            return parseExclusionReason(dump, displayId);
        } catch (RuntimeException malformedSnapshot) {
            return STATE_UNAVAILABLE;
        }
    }

    private static String parseExclusionReason(String dump, int displayId) {
        if (dump == null || dump.isBlank()) return STATE_UNAVAILABLE;
        Matcher headers = WINDOW.matcher(dump);
        if (!headers.find()) return STATE_UNAVAILABLE;
        boolean sawDisplay = false;
        boolean incompletePanel = false;
        int start = headers.start();
        String name = headers.group(2).trim();
        while (true) {
            boolean more = headers.find();
            int end = more ? headers.start() : dump.length();
            String block = dump.substring(start, end);
            Matcher display = DISPLAY.matcher(block);
            Matcher type = TYPE.matcher(block);
            String windowType = type.find() ? type.group(1) : "";
            if (windowType.isEmpty()) {
                Matcher token = TOKEN_TYPE.matcher(block);
                if (token.find()) windowType = token.group(1);
            }
            Matcher owner = OWNER.matcher(block);
            String packageName = owner.find() ? owner.group(1) : "";
            String title = name.toLowerCase(Locale.ROOT).replaceAll("[\\s_-]", "");
            boolean panel = PANEL_TYPES.contains(windowType) ||
                    (isSystemUiPackage(packageName) && (title.contains("controlcenter") ||
                            title.contains("notificationpanel") || title.contains("notificationshade") ||
                            title.contains("statusbarpanel") || title.contains("statusbarexpanded"))) ||
                    (isSystemUiPackage(packageName) &&
                            (windowType.equals("STATUS_BAR") || windowType.equals("2000")) &&
                            isExpandedStatusBar(block));
            if (display.find()) {
                if (Integer.parseInt(display.group(1)) == displayId) {
                    sawDisplay = true;
                    if (panel) {
                        String visibility = displayedPanelReason(block);
                        if (EXCLUDED_SYSTEM_UI.equals(visibility)) return visibility;
                        incompletePanel |= STATE_UNAVAILABLE.equals(visibility);
                    }
                }
            } else if (panel) {
                incompletePanel = true;
            }
            if (!more) break;
            start = headers.start();
            name = headers.group(2).trim();
        }
        return !sawDisplay || incompletePanel ? STATE_UNAVAILABLE : null;
    }

    private static String displayedPanelReason(String block) {
        Matcher view = VIEW.matcher(block);
        // INVISIBLE/GONE panels are kept in WMS after collapse. They must not block apps.
        if (view.find() && Integer.parseInt(view.group(1), 16) != 0) return null;
        if (ZERO_ALPHA.matcher(block).find()) return null;
        Boolean surface = flag(block, "mHasSurface");
        if (Boolean.FALSE.equals(surface)) return null;
        Boolean onScreen = flag(block, "isOnScreen");
        Boolean visible = flag(block, "isVisible");
        Boolean requested = flag(block, "isVisibleRequestedOrAdding");
        if (surface == null || (onScreen == null && visible == null && requested == null)) {
            return STATE_UNAVAILABLE;
        }
        // isVisible alone is insufficient: our own overlay may obscure a displayed panel.
        return Boolean.TRUE.equals(onScreen) || Boolean.TRUE.equals(visible) ||
                Boolean.TRUE.equals(requested) ? EXCLUDED_SYSTEM_UI : null;
    }

    private static Boolean flag(String block, String name) {
        Matcher match = Pattern.compile("\\b" + name + "=(true|false)\\b").matcher(block);
        return match.find() ? Boolean.valueOf(match.group(1)) : null;
    }

    private static boolean isExpandedStatusBar(String block) {
        if (block.contains("(fillxfill)")) return true;
        Matcher frame = FRAME.matcher(block);
        Matcher display = DISPLAY_FRAME.matcher(block);
        if (!frame.find() || !display.find()) return false;
        long height = Long.parseLong(frame.group(4)) - Long.parseLong(frame.group(2));
        long displayHeight = Long.parseLong(display.group(4)) - Long.parseLong(display.group(2));
        // Only the legacy expanded STATUS_BAR host, never the normal thin status strip.
        return displayHeight > 0 && height > displayHeight / 3;
    }

    /** Root helper only. Bounded pipe draining avoids readBytes()/waitFor() deadlocks. */
    public static String readNativeWindowDump() {
        Process process = null;
        Thread reader = null;
        try {
            process = new ProcessBuilder("/system/bin/dumpsys", "-t", "1", "window", "-a")
                    .redirectErrorStream(true).start();
            final Process child = process;
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            AtomicBoolean failed = new AtomicBoolean(false);
            reader = new Thread(() -> {
                try (InputStream stream = child.getInputStream()) {
                    byte[] buffer = new byte[8192];
                    int count;
                    while ((count = stream.read(buffer)) != -1) {
                        if (output.size() + count > MAX_DUMP_BYTES) {
                            failed.set(true);
                            child.destroyForcibly();
                            return;
                        }
                        output.write(buffer, 0, count);
                    }
                } catch (Exception failure) {
                    failed.set(true);
                }
            }, "hb-panel-dump-reader");
            reader.setDaemon(true);
            reader.start();
            if (!process.waitFor(1200, TimeUnit.MILLISECONDS)) return null;
            reader.join(150);
            if (reader.isAlive() || failed.get() || process.exitValue() != 0) return null;
            return output.toString(StandardCharsets.UTF_8);
        } catch (Exception failure) {
            return null;
        } finally {
            if (process != null) process.destroyForcibly();
            if (reader != null && reader.isAlive()) reader.interrupt();
        }
    }
}
