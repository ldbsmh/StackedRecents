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
 * Change propagation is push-based: ModuleSettings.writeAll() notifies the provider URI
 * after every write and this class observes it (plus the Settings.System fallback keys),
 * refreshing once per change. The cache TTL therefore only has to cover the window before
 * the observer registers and act as a missed-notification safety net afterwards. It used
 * to be a flat 500 ms poll, which cold-started the module process on nearly every overview
 * interaction and kept it resident in the background for no functional reason.
 *
 * Kept free of view code so every hook (stack geometry, extras, clear-all, dock) reads the
 * same values from one place.
 */
package com.arkui.stackedrecents;

import android.content.Context;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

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

    /** Polling TTL used until the push observer is registered (and if registering fails). */
    private static final long POLL_TTL_MS = 500L;
    /**
     * Safety-net TTL once push is live. Long on purpose: every refresh cold-starts the
     * module process, and with the observer delivering changes there is nothing to poll
     * for. A missed notification self-heals within a day, or on the next launcher restart.
     */
    private static final long PUSH_TTL_MS = 24L * 60L * 60L * 1000L;
    /** Retry delay after a failed provider read; a write notification overrides it. */
    private static final long FAILURE_BACKOFF_MS = 30_000L;

    private static final StaleCache<LauncherSettings> CACHE =
            new StaleCache<LauncherSettings>(POLL_TTL_MS, FAILURE_BACKOFF_MS,
                    new StaleCache.Loader<LauncherSettings>() {
                        @Override public LauncherSettings load() {
                            Context ctx = sAppContext;
                            return ctx == null ? null : read(ctx);
                        }
                    });

    private static final AtomicBoolean OBSERVER_REGISTRATION_STARTED = new AtomicBoolean(false);

    /**
     * Kept in a static field for the life of the launcher process: the system only holds
     * the observer's Binder, so dropping this reference would silently stop delivery.
     */
    private static volatile ContentObserver sObserver;

    private LauncherSettings() {}

    /**
     * The current snapshot. Never null, never blocks: before the first load this is the
     * defaults, afterwards the last loaded value. Refreshes happen in the background when
     * a settings write is pushed to the observer, or once the safety-net TTL expires.
     */
    public static LauncherSettings get(Context ctx) {
        if (ctx != null) {
            Context app = ctx.getApplicationContext();
            sAppContext = app != null ? app : ctx;
            ensureObserverRegistered();
        }
        LauncherSettings current = CACHE.get();
        return current != null ? current : DEFAULTS;
    }

    /**
     * Register the push observer once, off the caller's thread (get() runs on draw/input
     * paths and registration is a Binder call). Until it lands the short polling TTL
     * covers changes; if registration fails the polling TTL simply stays, which is the
     * pre-push behaviour rather than a broken one.
     */
    private static void ensureObserverRegistered() {
        if (!OBSERVER_REGISTRATION_STARTED.compareAndSet(false, true)) return;
        Executor executor = StaleCache.newDaemonExecutor("stacked-recents-observer");
        try {
            executor.execute(new Runnable() {
                @Override public void run() {
                    registerObserver();
                }
            });
        } catch (Throwable t) {
            OBSERVER_REGISTRATION_STARTED.set(false);
        }
    }

    private static void registerObserver() {
        Context ctx = sAppContext;
        if (ctx == null) {
            OBSERVER_REGISTRATION_STARTED.set(false);
            return;
        }
        try {
            ContentObserver observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
                @Override public void onChange(boolean selfChange, Uri uri) {
                    // A settings write landed (module UI, or an adb Settings.System put):
                    // drop the snapshot's freshness and refresh once in the background.
                    // The module process is already awake for its own write, so this
                    // refresh does not resurrect it later.
                    CACHE.invalidate();
                    CACHE.get();
                }
            };
            android.content.ContentResolver resolver = ctx.getContentResolver();
            resolver.registerContentObserver(OverviewContentProvider.URI, false, observer);
            String[] systemKeys = {
                    ModuleSettings.KEY_STACK_ENABLED,
                    ModuleSettings.KEY_STACK_SPACING,
                    ModuleSettings.KEY_STACK_SCALE_STEP,
                    ModuleSettings.KEY_HAPTIC,
                    ModuleSettings.KEY_HIDE_SCREENSHOT,
                    ModuleSettings.KEY_DISABLE_SELECTION,
                    ModuleSettings.KEY_HIDE_CLEAR_ALL,
                    ModuleSettings.KEY_DOCK,
                    ModuleSettings.KEY_DOCK_APPS,
                    ModuleSettings.KEY_DOCK_FOLLOW_SHAPE,
            };
            for (String key : systemKeys) {
                resolver.registerContentObserver(Settings.System.getUriFor(key), false, observer);
            }
            sObserver = observer;
            CACHE.setTtlMs(PUSH_TTL_MS);
            // Close the gap between the first load and registration: one refresh now,
            // then push takes over.
            CACHE.invalidate();
            CACHE.get();
        } catch (Throwable t) {
            // Stay on the polling TTL; allow a later get() to retry registration.
            OBSERVER_REGISTRATION_STARTED.set(false);
        }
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
