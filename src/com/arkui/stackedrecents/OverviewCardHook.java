/*
 * Stacked Recents for Pixel Launcher - overview (recents) card size / shift.
 * SPDX-License-Identifier: Apache-2.0
 *
 * Two independent tweaks, edited from the module's own settings UI
 * (OverviewSettingsActivity) and stored in Settings.System:
 *
 *   launcher_stack_overview_card_scale  percent, 100 = stock  (70..130)
 *   launcher_stack_overview_card_shift  dp,       0 = stock  (0..60)
 *
 * They do not depend on the stack switch (launcher_stack_recents) and work on a stock Pixel
 * launcher too.
 *
 * Where the card geometry is computed (Pixel Launcher 17 / 907):
 *
 *   RecentsView.updateSizeAndPadding() -> getTaskSize(Rect)
 *       -> BaseContainerInterface.calculateTaskSize(...)
 *              runs the size through Gravity.CENTER (17) inside the screen rect minus
 *              insets minus the space the bottom actions row claims.
 *
 * Everything downstream reads that one rect: the TaskView layout params width/height
 * (TaskView.updateTaskSize), page spacing, thumbnail matrix, the launch simulator
 * (TaskViewSimulator.calculateTaskSize -> mFullTaskSize/mTaskRect), pivots (RecentsView
 * updatePivots -> getFullScreenScaleAndPivot), and the overview actions row bottom margin
 * (OverviewActionsView.getBottomMargin -> heightPx - mTaskSize.bottom).
 *
 * So the hook modifies the rect returned by getTaskSize(Rect): first scale it about its own
 * centre (the placement Gravity already chose stays), then offset it down. The same rect is
 * read by every consumer above, which is what makes the change consistent instead of a
 * view-only translation that pages, thumbnails and the launch animation would ignore.
 */
package com.arkui.stackedrecents;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Rect;
import android.net.Uri;
import android.view.View;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

final class OverviewCardHook {
    private static volatile float sScale = 1f;
    private static volatile int sShiftPx = 0;
    private static volatile long sLastRead;
    private static final long READ_INTERVAL_MS = 1000L;
    /** Last values read from the module's provider (or the Settings.System fallback). */
    private static volatile int sPercent = OverviewSettings.DEFAULT_CARD_SCALE_PERCENT;
    private static volatile int sDp = OverviewSettings.DEFAULT_CARD_SHIFT_DP;
    /** Last values pushed into the launcher layout; a change asks the RecentsView to re-layout. */
    private static volatile float sAppliedScale = 1f;
    private static volatile int sAppliedShiftPx = 0;
    /**
     * Whether settings have been read at least once. Tracked independently of the applied
     * values: a first read that returns the defaults (scale 1, shift 0) is still a read, so a
     * later change away from the defaults must requestLayout instead of being mistaken for the
     * first read.
     */
    private static volatile boolean sHasReadSettings;

    private OverviewCardHook() {}

    static void install(ClassLoader cl) throws Throwable {
        final Class<?> recentsViewClass = XposedHelpers.findClass(
                "com.android.quickstep.views.RecentsView", cl);

        // getTaskSize(Rect) is called from updateSizeAndPadding() (on every layout/orientation
        // change), getMaxScaleForFullScreen() and OverviewState.getWorkspaceScaleAndTranslation().
        // Its output rect is what all of them use, so adjusting it here reaches every consumer.
        HookTransactions.findAndHookMethod(recentsViewClass, "getTaskSize", Rect.class,
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            Object r = p.args[0];
                            if (!(r instanceof Rect)) return;
                            Rect rect = (Rect) r;
                            if (rect.isEmpty()) return;
                            View recents = (View) p.thisObject;
                            Context ctx = recents.getContext();
                            refresh(ctx, recents);
                            if (sScale == 1f && sShiftPx == 0) return;

                            int[] box = { rect.left, rect.top, rect.right, rect.bottom };
                            if (sScale != 1f) OverviewRect.scaleAboutCenter(box, sScale);
                            if (sShiftPx != 0) {
                                int screenH = ctx.getResources().getDisplayMetrics().heightPixels;
                                int dy = OverviewRect.fitShift(box[1], box[3], screenH, sShiftPx);
                                OverviewRect.shiftDown(box, dy);
                            }
                            rect.set(box[0], box[1], box[2], box[3]);
                        } catch (Throwable ignored) {
                        }
                    }
                });
    }

    /**
     * Ask the module's ContentProvider for the current values. The provider is exported and only
     * answers the Pixel launcher uid (see OverviewContentProvider), so no permission is needed.
     * Returns null when the module process is gone or the provider is not installed.
     */
    private static android.os.Bundle readFromProvider(Context ctx) {
        try {
            return ctx.getContentResolver().call(
                    OverviewContentProvider.URI, OverviewContentProvider.METHOD_READ, null, null);
        } catch (Throwable t) {
            // Fall back to the exported query() shape for providers that only route through query.
            Cursor c = null;
            try {
                c = ctx.getContentResolver().query(OverviewContentProvider.URI,
                        null, null, null, null);
                if (c == null || !c.moveToFirst()) return null;
                android.os.Bundle b = new android.os.Bundle();
                b.putInt(OverviewContentProvider.KEY_SCALE,
                        c.getInt(c.getColumnIndexOrThrow("card_scale_percent")));
                b.putInt(OverviewContentProvider.KEY_SHIFT,
                        c.getInt(c.getColumnIndexOrThrow("card_shift_dp")));
                return b;
            } catch (Throwable ignored) {
                return null;
            } finally {
                if (c != null) try { c.close(); } catch (Throwable ignored) {}
            }
        }
    }

    /** Re-read both prefs at most once per second, same cadence as StackGeometry.readPrefs. */
    private static void refresh(Context ctx, View recents) {
        long now = System.currentTimeMillis();
        if (now - sLastRead < READ_INTERVAL_MS) return;
        sLastRead = now;
        try {
            int percent = sPercent;
            int dp = sDp;
            android.os.Bundle snapshot = readFromProvider(ctx);
            if (snapshot != null) {
                percent = OverviewSettings.clamp(snapshot.getInt(
                        OverviewContentProvider.KEY_SCALE, sPercent),
                        OverviewSettings.MIN_CARD_SCALE_PERCENT,
                        OverviewSettings.MAX_CARD_SCALE_PERCENT);
                dp = OverviewSettings.clamp(snapshot.getInt(
                        OverviewContentProvider.KEY_SHIFT, sDp),
                        OverviewSettings.MIN_CARD_SHIFT_DP, OverviewSettings.MAX_CARD_SHIFT_DP);
            } else {
                // Provider unreachable (module data cleared, provider missing): fall back to the
                // Settings.System keys, which adb can still set.
                percent = OverviewSettings.getCardScalePercent(ctx);
                dp = OverviewSettings.getCardShiftDp(ctx);
            }
            sPercent = percent;
            sDp = dp;
            boolean firstRead = !sHasReadSettings;
            sHasReadSettings = true;
            float density = ctx.getResources().getDisplayMetrics().density;
            sScale = OverviewRect.scaleFactor(percent);
            sShiftPx = Math.round(OverviewRect.shiftDp(dp) * density);
            if (sScale != sAppliedScale || sShiftPx != sAppliedShiftPx) {
                sAppliedScale = sScale;
                sAppliedShiftPx = sShiftPx;
                // A value changed while the launcher is running: force the RecentsView to
                // recompute its size/padding now instead of waiting for the next gesture. The
                // first read needs no requestLayout: refresh() runs inside getTaskSize(), so
                // the rect being computed already uses the new values.
                if (!firstRead) recents.requestLayout();
            }
        } catch (Throwable t) {
            sScale = 1f;
            sShiftPx = 0;
        }
    }
}
