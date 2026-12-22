/*
 * Stacked Recents for Pixel Launcher - unified settings store for the whole module.
 * SPDX-License-Identifier: Apache-2.0
 *
 * One key=value file in the module's private storage (settings.conf), written by the settings
 * UI and read by the launcher hooks through OverviewContentProvider. Plain text keys keep the
 * file inspectable with `adb shell run-as com.arkui.stackedrecents cat files/settings.conf`.
 *
 * Every key has a Settings.System fallback so the old adb path (`settings put system ...`)
 * still works on a device where the module settings UI was never opened.
 *
 * Keys:
 *   stack_enabled            1/0   launcher_stack_recents          default 1
 *   stack_spacing            percent (28)                          launcher_stack_spacing
 *   stack_scale_step         permille (25)                         launcher_stack_scale_step
 *   haptic_feedback          1/0                                   launcher_stack_swipe_vibration
 *   hide_screenshot          1/0   launcher_stack_popup_remove_screenshot   default 0
 *   disable_selection        1/0   launcher_stack_popup_disable_selection  default 0
 *   hide_clear_all           1/0   launcher_stack_hide_clear_all          default 1
 *   dock_enabled             1/0   launcher_stack_dock                    default 1
 *   dock_apps                comma separated package names         launcher_stack_dock_apps
 *   card_scale_percent       70..130 (100)                         launcher_stack_overview_card_scale
 *   card_shift_dp            0..60  (0)                            launcher_stack_overview_card_shift
 */
package com.arkui.stackedrecents;

import android.content.Context;
import android.provider.Settings;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Module settings, stored in a single key=value file plus Settings.System fallbacks. */
public final class ModuleSettings {
    // Global switches
    public static final String KEY_STACK_ENABLED = "launcher_stack_recents";
    public static final String KEY_STACK_SPACING = "launcher_stack_spacing";
    public static final String KEY_STACK_SCALE_STEP = "launcher_stack_scale_step";
    public static final String KEY_HAPTIC = "launcher_stack_swipe_vibration";
    public static final String KEY_HIDE_SCREENSHOT = "launcher_stack_popup_remove_screenshot";
    public static final String KEY_DISABLE_SELECTION = "launcher_stack_popup_disable_selection";
    public static final String KEY_HIDE_CLEAR_ALL = "launcher_stack_hide_clear_all";
    public static final String KEY_DOCK = "launcher_stack_dock";
    public static final String KEY_DOCK_APPS = "launcher_stack_dock_apps";
    public static final String KEY_CARD_SCALE = "launcher_stack_overview_card_scale";
    public static final String KEY_CARD_SHIFT = "launcher_stack_overview_card_shift";

    // File keys (shorter, stable, independent of the public Settings.System names)
    static final String F_STACK_ENABLED = "stack_enabled";
    static final String F_STACK_SPACING = "stack_spacing";
    static final String F_STACK_SCALE_STEP = "stack_scale_step";
    static final String F_HAPTIC = "haptic_feedback";
    static final String F_HIDE_SCREENSHOT = "hide_screenshot";
    static final String F_DISABLE_SELECTION = "disable_selection";
    static final String F_HIDE_CLEAR_ALL = "hide_clear_all";
    static final String F_DOCK = "dock_enabled";
    static final String F_DOCK_APPS = "dock_apps";
    static final String F_CARD_SCALE = "card_scale_percent";
    static final String F_CARD_SHIFT = "card_shift_dp";

    // Defaults and ranges
    public static final boolean DEFAULT_STACK_ENABLED = true;
    public static final int DEFAULT_STACK_SPACING = 28;        // percent
    public static final int MIN_STACK_SPACING = 5;
    public static final int MAX_STACK_SPACING = 80;
    public static final int DEFAULT_STACK_SCALE_STEP = 25;      // permille
    public static final int MIN_STACK_SCALE_STEP = 1;
    public static final int MAX_STACK_SCALE_STEP = 100;
    public static final boolean DEFAULT_HAPTIC = false;
    public static final boolean DEFAULT_HIDE_SCREENSHOT = false;
    public static final boolean DEFAULT_DISABLE_SELECTION = false;
    public static final boolean DEFAULT_HIDE_CLEAR_ALL = true;
    public static final boolean DEFAULT_DOCK_ENABLED = true;
    /** The dock pill fits exactly this many icons on the overview screen. */
    public static final int MAX_DOCK_APPS = 5;
    public static final int MIN_CARD_SCALE = 70;
    public static final int MAX_CARD_SCALE = 130;
    public static final int DEFAULT_CARD_SCALE = 100;
    public static final int MIN_CARD_SHIFT = 0;
    public static final int MAX_CARD_SHIFT = 60;
    public static final int DEFAULT_CARD_SHIFT = 0;

    private ModuleSettings() {}

    // ------------------------------------------------------------------ file storage

    private static final String FILE_NAME = "settings.conf";

    static synchronized Map<String, String> readAll(Context ctx) {
        Map<String, String> out = new LinkedHashMap<>();
        try {
            File dir = ctx.getFilesDir();
            if (dir == null) return out;
            File f = new File(dir, FILE_NAME);
            if (!f.exists()) return out;
            BufferedReader r = new BufferedReader(new InputStreamReader(
                    new FileInputStream(f), StandardCharsets.UTF_8));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    int eq = line.indexOf('=');
                    if (eq <= 0) continue;
                    out.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
                }
            } finally {
                r.close();
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    static synchronized void writeAll(Context ctx, Map<String, String> values) {
        try {
            File dir = ctx.getFilesDir();
            if (dir == null) return;
            if (!dir.exists()) dir.mkdirs();
            File f = new File(dir, FILE_NAME);
            FileOutputStream out = new FileOutputStream(f, false);
            try {
                OutputStreamWriter w = new OutputStreamWriter(out, StandardCharsets.UTF_8);
                for (Map.Entry<String, String> e : values.entrySet()) {
                    if (e.getKey() == null || e.getValue() == null) continue;
                    w.write(e.getKey() + "=" + e.getValue() + "\n");
                }
                w.flush();
            } finally {
                out.close();
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ typed access (UI side)

    public static boolean getFlag(Context ctx, String fileKey, String systemKey, boolean def) {
        String v = readAll(ctx).get(fileKey);
        if (v != null) {
            try { return "1".equals(v) || "true".equalsIgnoreCase(v); }
            catch (Throwable ignored) { }
        }
        try {
            return Settings.System.getInt(ctx.getContentResolver(), systemKey, def ? 1 : 0) != 0;
        } catch (Throwable t) {
            return def;
        }
    }

    public static int getInt(Context ctx, String fileKey, String systemKey, int def, int min, int max) {
        String v = readAll(ctx).get(fileKey);
        if (v != null) {
            try { return clamp(Integer.parseInt(v), min, max); }
            catch (Throwable ignored) { }
        }
        try {
            return clamp(Settings.System.getInt(ctx.getContentResolver(), systemKey, def), min, max);
        } catch (Throwable t) {
            return def;
        }
    }

    public static String getString(Context ctx, String fileKey, String systemKey, String def) {
        String v = readAll(ctx).get(fileKey);
        if (v != null) return v;
        try {
            String s = Settings.System.getString(ctx.getContentResolver(), systemKey);
            return s == null ? def : s;
        } catch (Throwable t) {
            return def;
        }
    }

    public static void setFlag(Context ctx, String fileKey, boolean value) {
        Map<String, String> all = readAll(ctx);
        all.put(fileKey, value ? "1" : "0");
        writeAll(ctx, all);
    }

    public static void setInt(Context ctx, String fileKey, int value) {
        Map<String, String> all = readAll(ctx);
        all.put(fileKey, Integer.toString(value));
        writeAll(ctx, all);
    }

    public static void setString(Context ctx, String fileKey, String value) {
        Map<String, String> all = readAll(ctx);
        all.put(fileKey, value == null ? "" : value);
        writeAll(ctx, all);
    }

    // ------------------------------------------------------------------ convenience accessors

    public static boolean stackEnabled(Context ctx) {
        return getFlag(ctx, F_STACK_ENABLED, KEY_STACK_ENABLED, DEFAULT_STACK_ENABLED);
    }
    public static void setStackEnabled(Context ctx, boolean v) { setFlag(ctx, F_STACK_ENABLED, v); }

    public static int stackSpacing(Context ctx) {
        return getInt(ctx, F_STACK_SPACING, KEY_STACK_SPACING,
                DEFAULT_STACK_SPACING, MIN_STACK_SPACING, MAX_STACK_SPACING);
    }
    public static void setStackSpacing(Context ctx, int v) {
        setInt(ctx, F_STACK_SPACING, clamp(v, MIN_STACK_SPACING, MAX_STACK_SPACING));
    }

    public static int stackScaleStep(Context ctx) {
        return getInt(ctx, F_STACK_SCALE_STEP, KEY_STACK_SCALE_STEP,
                DEFAULT_STACK_SCALE_STEP, MIN_STACK_SCALE_STEP, MAX_STACK_SCALE_STEP);
    }
    public static void setStackScaleStep(Context ctx, int v) {
        setInt(ctx, F_STACK_SCALE_STEP, clamp(v, MIN_STACK_SCALE_STEP, MAX_STACK_SCALE_STEP));
    }

    public static boolean hapticFeedback(Context ctx) {
        return getFlag(ctx, F_HAPTIC, KEY_HAPTIC, DEFAULT_HAPTIC);
    }
    public static void setHapticFeedback(Context ctx, boolean v) { setFlag(ctx, F_HAPTIC, v); }

    public static boolean hideScreenshot(Context ctx) {
        return getFlag(ctx, F_HIDE_SCREENSHOT, KEY_HIDE_SCREENSHOT, DEFAULT_HIDE_SCREENSHOT);
    }
    public static void setHideScreenshot(Context ctx, boolean v) { setFlag(ctx, F_HIDE_SCREENSHOT, v); }

    public static boolean disableSelection(Context ctx) {
        return getFlag(ctx, F_DISABLE_SELECTION, KEY_DISABLE_SELECTION, DEFAULT_DISABLE_SELECTION);
    }
    public static void setDisableSelection(Context ctx, boolean v) { setFlag(ctx, F_DISABLE_SELECTION, v); }

    public static boolean hideClearAll(Context ctx) {
        return getFlag(ctx, F_HIDE_CLEAR_ALL, KEY_HIDE_CLEAR_ALL, DEFAULT_HIDE_CLEAR_ALL);
    }
    public static void setHideClearAll(Context ctx, boolean v) { setFlag(ctx, F_HIDE_CLEAR_ALL, v); }

    public static boolean dockEnabled(Context ctx) {
        return getFlag(ctx, F_DOCK, KEY_DOCK, DEFAULT_DOCK_ENABLED);
    }
    public static void setDockEnabled(Context ctx, boolean v) { setFlag(ctx, F_DOCK, v); }

    /** Package list in display order; empty means the built-in default set. Capped at 5. */
    public static List<String> dockApps(Context ctx) {
        String raw = getString(ctx, F_DOCK_APPS, KEY_DOCK_APPS, "");
        List<String> apps = parsePackageList(raw);
        if (apps.size() > MAX_DOCK_APPS) {
            return new ArrayList<>(apps.subList(0, MAX_DOCK_APPS));
        }
        return apps;
    }
    public static void setDockApps(Context ctx, List<String> packages) {
        List<String> capped = packages == null ? new ArrayList<String>() : packages;
        if (capped.size() > MAX_DOCK_APPS) {
            capped = new ArrayList<>(capped.subList(0, MAX_DOCK_APPS));
        }
        setString(ctx, F_DOCK_APPS, joinPackageList(capped));
    }

    /**
     * Put the already-selected apps first (in their chosen order), keeping the rest of the
     * list after them. Used by the app picker so checked entries are pinned to the top.
     */
    public static List<String> orderWithSelectedFirst(List<String> all, List<String> selected) {
        List<String> out = new ArrayList<>();
        if (selected != null) {
            for (String pkg : selected) {
                if (pkg != null && !out.contains(pkg)) out.add(pkg);
            }
        }
        if (all != null) {
            for (String pkg : all) {
                if (pkg != null && !out.contains(pkg)) out.add(pkg);
            }
        }
        return out;
    }

    public static int cardScale(Context ctx) {
        return getInt(ctx, F_CARD_SCALE, KEY_CARD_SCALE, DEFAULT_CARD_SCALE,
                MIN_CARD_SCALE, MAX_CARD_SCALE);
    }
    public static void setCardScale(Context ctx, int v) {
        setInt(ctx, F_CARD_SCALE, clamp(v, MIN_CARD_SCALE, MAX_CARD_SCALE));
    }

    public static int cardShift(Context ctx) {
        return getInt(ctx, F_CARD_SHIFT, KEY_CARD_SHIFT, DEFAULT_CARD_SHIFT,
                MIN_CARD_SHIFT, MAX_CARD_SHIFT);
    }
    public static void setCardShift(Context ctx, int v) {
        setInt(ctx, F_CARD_SHIFT, clamp(v, MIN_CARD_SHIFT, MAX_CARD_SHIFT));
    }

    // ------------------------------------------------------------------ helpers

    static List<String> parsePackageList(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        for (String part : raw.split(",")) {
            String pkg = part.trim();
            if (pkg.length() > 0 && !out.contains(pkg)) out.add(pkg);
        }
        return out;
    }

    static String joinPackageList(List<String> packages) {
        StringBuilder sb = new StringBuilder();
        if (packages != null) {
            for (String pkg : packages) {
                String p = pkg == null ? "" : pkg.trim();
                if (p.length() == 0) continue;
                if (sb.length() > 0) sb.append(',');
                sb.append(p);
            }
        }
        return sb.toString();
    }

    static int clamp(int value, int min, int max) {
        return value < min ? min : (value > max ? max : value);
    }
}
