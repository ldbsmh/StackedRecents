/*
 * Stacked Recents for Pixel Launcher - launcher-process settings snapshot.
 * SPDX-License-Identifier: Apache-2.0
 *
 * The hooks run inside the Pixel launcher process, which cannot read the module's private
 * files. ModuleSettings (settings UI process) serves the values through
 * OverviewContentProvider; this class caches the snapshot and refreshes it at most once a
 * second, with a Settings.System fallback so `adb shell settings put system ...` still works.
 *
 * Kept free of view code so every hook (stack geometry, extras, clear-all, dock) reads the
 * same values from one place.
 */
package com.arkui.stackedrecents;

import android.content.Context;
import android.os.Bundle;

/** One snapshot of the module settings, read from the provider or Settings.System. */
public final class LauncherSettings {
    private static final long READ_INTERVAL_MS = 1000L;

    public boolean stackEnabled = true;
    public int stackSpacingPercent = 28;
    public int stackScaleStepPermille = 25;
    public boolean hapticFeedback = false;
    public boolean hideScreenshot = false;
    public boolean disableSelection = false;
    public boolean hideClearAll = true;
    public boolean dockEnabled = true;
    public String dockApps = "";
    public int cardScalePercent = 100;
    public int cardShiftDp = 0;

    private static volatile LauncherSettings sCurrent;
    private static volatile long sLastRead;

    private LauncherSettings() {}

    /** The current snapshot; re-read at most once a second. Never returns null. */
    public static LauncherSettings get(Context ctx) {
        long now = System.currentTimeMillis();
        LauncherSettings current = sCurrent;
        if (current != null && now - sLastRead < READ_INTERVAL_MS) return current;
        LauncherSettings next = read(ctx);
        sCurrent = next;
        sLastRead = now;
        return next;
    }

    /** Force the next get() to read again (used right after a known change). */
    public static void invalidate() {
        sLastRead = 0L;
    }

    private static LauncherSettings read(Context ctx) {
        LauncherSettings out = new LauncherSettings();
        Bundle snapshot = null;
        try {
            snapshot = ctx.getContentResolver().call(
                    OverviewContentProvider.URI, OverviewContentProvider.METHOD_READ, null, null);
        } catch (Throwable ignored) {
        }
        if (snapshot != null) {
            out.cardScalePercent = clamp(snapshot.getInt(OverviewContentProvider.KEY_SCALE,
                    out.cardScalePercent), ModuleSettings.MIN_CARD_SCALE, ModuleSettings.MAX_CARD_SCALE);
            out.cardShiftDp = clamp(snapshot.getInt(OverviewContentProvider.KEY_SHIFT,
                    out.cardShiftDp), ModuleSettings.MIN_CARD_SHIFT, ModuleSettings.MAX_CARD_SHIFT);
            out.stackEnabled = snapshot.getBoolean(OverviewContentProvider.KEY_STACK_ENABLED,
                    out.stackEnabled);
            out.stackSpacingPercent = clamp(snapshot.getInt(
                    OverviewContentProvider.KEY_STACK_SPACING, out.stackSpacingPercent),
                    ModuleSettings.MIN_STACK_SPACING, ModuleSettings.MAX_STACK_SPACING);
            out.stackScaleStepPermille = clamp(snapshot.getInt(
                    OverviewContentProvider.KEY_STACK_SCALE_STEP, out.stackScaleStepPermille),
                    ModuleSettings.MIN_STACK_SCALE_STEP, ModuleSettings.MAX_STACK_SCALE_STEP);
            out.hapticFeedback = snapshot.getBoolean(OverviewContentProvider.KEY_HAPTIC,
                    out.hapticFeedback);
            out.hideScreenshot = snapshot.getBoolean(OverviewContentProvider.KEY_HIDE_SCREENSHOT,
                    out.hideScreenshot);
            out.disableSelection = snapshot.getBoolean(OverviewContentProvider.KEY_DISABLE_SELECTION,
                    out.disableSelection);
            out.hideClearAll = snapshot.getBoolean(OverviewContentProvider.KEY_HIDE_CLEAR_ALL,
                    out.hideClearAll);
            out.dockEnabled = snapshot.getBoolean(OverviewContentProvider.KEY_DOCK,
                    out.dockEnabled);
            String apps = snapshot.getString(OverviewContentProvider.KEY_DOCK_APPS);
            out.dockApps = apps == null ? "" : apps.trim();
            return out;
        }
        // Provider unavailable (module not installed in this user, or old module): fall back to
        // the Settings.System keys the adb path writes.
        try {
            out.stackEnabled = android.provider.Settings.System.getInt(
                    ctx.getContentResolver(), ModuleSettings.KEY_STACK_ENABLED, 1) != 0;
            out.stackSpacingPercent = clamp(android.provider.Settings.System.getInt(
                    ctx.getContentResolver(), ModuleSettings.KEY_STACK_SPACING, 28),
                    ModuleSettings.MIN_STACK_SPACING, ModuleSettings.MAX_STACK_SPACING);
            out.stackScaleStepPermille = clamp(android.provider.Settings.System.getInt(
                    ctx.getContentResolver(), ModuleSettings.KEY_STACK_SCALE_STEP, 25),
                    ModuleSettings.MIN_STACK_SCALE_STEP, ModuleSettings.MAX_STACK_SCALE_STEP);
            out.hapticFeedback = android.provider.Settings.System.getInt(
                    ctx.getContentResolver(), ModuleSettings.KEY_HAPTIC, 0) != 0;
            out.hideScreenshot = android.provider.Settings.System.getInt(
                    ctx.getContentResolver(), ModuleSettings.KEY_HIDE_SCREENSHOT, 0) != 0;
            out.disableSelection = android.provider.Settings.System.getInt(
                    ctx.getContentResolver(), ModuleSettings.KEY_DISABLE_SELECTION, 0) != 0;
            out.hideClearAll = android.provider.Settings.System.getInt(
                    ctx.getContentResolver(), ModuleSettings.KEY_HIDE_CLEAR_ALL, 1) != 0;
            out.dockEnabled = android.provider.Settings.System.getInt(
                    ctx.getContentResolver(), ModuleSettings.KEY_DOCK, 1) != 0;
            String apps = android.provider.Settings.System.getString(
                    ctx.getContentResolver(), ModuleSettings.KEY_DOCK_APPS);
            out.dockApps = apps == null ? "" : apps.trim();
            out.cardScalePercent = clamp(android.provider.Settings.System.getInt(
                    ctx.getContentResolver(), ModuleSettings.KEY_CARD_SCALE, 100),
                    ModuleSettings.MIN_CARD_SCALE, ModuleSettings.MAX_CARD_SCALE);
            out.cardShiftDp = clamp(android.provider.Settings.System.getInt(
                    ctx.getContentResolver(), ModuleSettings.KEY_CARD_SHIFT, 0),
                    ModuleSettings.MIN_CARD_SHIFT, ModuleSettings.MAX_CARD_SHIFT);
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static int clamp(int value, int min, int max) {
        return value < min ? min : (value > max ? max : value);
    }
}
