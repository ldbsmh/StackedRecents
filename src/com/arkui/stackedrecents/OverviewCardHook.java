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
    private static Class<?> sRecentsViewClass;
    private static volatile int sAppliedShiftPx = 0;

    private OverviewCardHook() {}

    static void install(ClassLoader cl) throws Throwable {
        final Class<?> recentsViewClass = XposedHelpers.findClass(
                "com.android.quickstep.views.RecentsView", cl);
        sRecentsViewClass = recentsViewClass;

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

        // getTaskSize is only called from updateSizeAndPadding / getMaxScaleForFullScreen.
        // Entering the overview again (with a changed setting) does not necessarily call it, so
        // a change would otherwise only take effect after a launcher restart. updateCurveProperties
        // runs on every page scroll / overview frame: use it as the cheap "something happened"
        // trigger for the once-per-second pref read (and the updateSizeAndPadding call it makes
        // when the value actually changed).
        HookTransactions.findAndHookMethod(recentsViewClass, "updateCurveProperties",
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            if (p.getThrowable() != null) return;
                            View recents = (View) p.thisObject;
                            refresh(recents.getContext(), recents);
                        } catch (Throwable ignored) {
                        }
                    }
                });
    }

    /** Re-read both prefs at most once per second, same cadence as StackGeometry.readPrefs. */
    private static void refresh(Context ctx, View recents) {
        long now = System.currentTimeMillis();
        if (now - sLastRead < READ_INTERVAL_MS) return;
        sLastRead = now;
        try {
            LauncherSettings snapshot = LauncherSettings.get(ctx);
            int percent = snapshot.cardScalePercent;
            int dp = snapshot.cardShiftDp;
            sPercent = percent;
            sDp = dp;
            float density = ctx.getResources().getDisplayMetrics().density;
            sScale = OverviewRect.scaleFactor(percent);
            sShiftPx = Math.round(OverviewRect.shiftDp(dp) * density);
            if (sScale != sAppliedScale || sShiftPx != sAppliedShiftPx) {
                boolean firstRead = sAppliedScale == 1f && sAppliedShiftPx == 0;
                sAppliedScale = sScale;
                sAppliedShiftPx = sShiftPx;
                // A value changed while the launcher is running: re-run the full size
                // computation, not just requestLayout(). updateSizeAndPadding() is what reads
                // getTaskSize (the rect this hook shrinks) and derives mTaskWidth/mTaskHeight,
                // the pager padding and each TaskView's layout size from it. Without it the
                // outline changes but the card content keeps the old size until the next
                // launcher restart.
                if (!firstRead) {
                    // updateSizeAndPadding() is private on RecentsView; the running object is a
                    // LauncherRecentsView subclass, so callMethod(runtime class) cannot see it.
                    // Resolve it on RecentsView itself and invoke against the instance.
                    try {
                        Class<?> type = sRecentsViewClass != null
                                ? sRecentsViewClass : recents.getClass();
                        java.lang.reflect.Method m = type.getDeclaredMethod("updateSizeAndPadding");
                        m.setAccessible(true);
                        m.invoke(recents);
                    } catch (Throwable ignored) {
                    }
                    recents.requestLayout();
                }
            }
        } catch (Throwable t) {
            sScale = 1f;
            sShiftPx = 0;
        }
    }
}
