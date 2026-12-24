/*
 * Stacked Recents for Pixel Launcher - launcher-process settings snapshot.
 * SPDX-License-Identifier: Apache-2.0
 *
 * The hooks run inside the Pixel launcher process, which cannot read the module's private
 * files. ModuleSettings (settings UI process) serves the values through
 * OverviewContentProvider; this class caches the snapshot in a StaleCache: get() is
 * memory-only (the hooks call it from draw/input paths, where a synchronous Binder
 * round-trip ANR'd the launcher) and refreshes happen on a background thread, with a
 * Settings.System fallback so `adb shell settings put system ...` still works.
 *
 * Kept free of view code so every hook (stack geometry, extras, clear-all, dock) reads the
 * same values from one place.
 */
package com.arkui.stackedrecents;

import android.content.Context;
import android.os.Bundle;

/** One snapshot of the module settings, read from the provider or Settings.System. */
public final class LauncherSettings {

    public boolean stackEnabled = true;
    public int stackSpacingPercent = 28;
    public int stackScaleStepPermille = 25;
    public boolean hapticFeedback = false;
    public boolean hideScreenshot = false;
    public boolean disableSelection = false;
    public boolean hideClearAll = true;
    public boolean dockEnabled = true;
    public String dockApps = "";
    public boolean dockFollowShape = true;

    /** Returned until the first background load lands; callers only read fields. */
    private static final LauncherSettings DEFAULTS = new LauncherSettings();

    private static volatile Context sAppContext;

    private static final StaleCache<LauncherSettings> CACHE =
            new StaleCache<LauncherSettings>(500L, 1000L, new StaleCache.Loader<LauncherSettings>() {
                @Override public LauncherSettings load() {
                    Context ctx = sAppContext;
                    return ctx == null ? null : read(ctx);
                }
            });

    private LauncherSettings() {}

    /**
     * The current snapshot. Never null, never blocks: before the first load this is the
     * defaults, afterwards the last loaded value, refreshed in the background once it is
     * older than the cache TTL (so a settings change lands within about a second).
     */
    public static LauncherSettings get(Context ctx) {
        if (ctx != null) {
            Context app = ctx.getApplicationContext();
            sAppContext = app != null ? app : ctx;
        }
        LauncherSettings current = CACHE.get();
        return current != null ? current : DEFAULTS;
    }

    /** Force the next get() to refresh in the background (used right after a known change). */
    public static void invalidate() {
        CACHE.invalidate();
    }

    private static LauncherSettings read(Context ctx) {
        LauncherSettings out = new LauncherSettings();
        Bundle snapshot;
        try {
            snapshot = ctx.getContentResolver().call(
                    OverviewContentProvider.URI, OverviewContentProvider.METHOD_READ, null, null);
        } catch (IllegalArgumentException | SecurityException e) {
            // Provider not installed in this user, or this caller is not allowed: the
            // Settings.System fallback below is the intended path.
            snapshot = null;
        } catch (Throwable t) {
            // Provider unreachable right now (module process restarting, system busy):
            // keep the previous snapshot instead of overwriting it with fallback defaults.
            return null;
        }
        if (snapshot != null) {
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
            out.dockFollowShape = snapshot.getBoolean(OverviewContentProvider.KEY_DOCK_FOLLOW_SHAPE,
                    out.dockFollowShape);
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
            out.dockFollowShape = android.provider.Settings.System.getInt(
                    ctx.getContentResolver(), ModuleSettings.KEY_DOCK_FOLLOW_SHAPE, 1) != 0;
            String apps = android.provider.Settings.System.getString(
                    ctx.getContentResolver(), ModuleSettings.KEY_DOCK_APPS);
            out.dockApps = apps == null ? "" : apps.trim();
        } catch (Throwable t) {
            return null;
        }
        return out;
    }

    private static int clamp(int value, int min, int max) {
        return value < min ? min : (value > max ? max : value);
    }
}
