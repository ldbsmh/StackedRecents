/*
 * Stacked Recents for Pixel Launcher - hide the "Clear all" button in Recents.
 * SPDX-License-Identifier: Apache-2.0
 *
 * Analysis of Pixel Launcher 17 (907):
 *   - The button is `com.android.quickstep.views.ClearAllButton`, the last page of RecentsView.
 *   - Whether it is shown is one state bit: OverviewState.getVisibleElements() returns
 *     0x198 (portrait phone) / 0x118 (landscape, tablet); bit 0x10 is "clear all".
 *       RecentsViewStateController.setAlphas(): areElementsVisible(ui, 0x10) -> VISIBILITY_ALPHA
 *       LauncherRecentsView.setOverviewStateEnabled(): getVisibleElements(ui) & 0x10 ->
 *           setDisallowScrollToClearAll(bit == 0)
 *   - MultiValueAlpha aggregates by multiplication, ClearAllButton's alpha listener calls
 *     setClickable(alpha >= 1), and mDisallowScrollToClearAll makes computeMaxScroll() stop at
 *     the last task, so the clear-all page can neither be clicked nor scrolled to.
 *   - OverviewModalTaskState (0x8) and SplitScreenSelectState (0x40) already hide the button
 *     this way; clearing the bit is the launcher's own "hide clear all" path.
 *
 * This class makes OverviewState.getVisibleElements() report the same mask minus 0x10.
 * It runs in the Launcher process only and never touches dismissal logic.
 */
package com.arkui.stackedrecents;

import android.content.Context;
import android.provider.Settings;

import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

public final class ClearAllHider {
    /** Settings.System key: 0 = stock launcher behaviour, anything else = hide. Default 1 (on). */
    public static final String KEY_HIDE = "launcher_stack_hide_clear_all";
    /** Bit of OverviewState.getVisibleElements() that owns the ClearAllButton. */
    private static final int CLEAR_ALL_BIT = 0x10;

    private static Method mGetVisibleElements;
    private static Class<?> sUiStateClass;
    private static volatile boolean sHide = true;
    private static volatile long sHideReadAt;
    private static final long HIDE_CACHE_MS = 1000L;

    private ClearAllHider() {}

    static void install(ClassLoader cl) throws Throwable {
        Class<?> overviewState = XposedHelpers.findClass(
                "com.android.launcher3.uioverrides.states.OverviewState", cl);
        sUiStateClass = XposedHelpers.findClass("com.android.launcher3.LauncherUiState", cl);
        mGetVisibleElements = overviewState.getDeclaredMethod("getVisibleElements", sUiStateClass);
        HookTransactions.findAndHookMethod(overviewState, "getVisibleElements", sUiStateClass,
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            Object result = p.getResult();
                            if (!(result instanceof Integer)) return;
                            int mask = (Integer) result;
                            if ((mask & CLEAR_ALL_BIT) == 0) return;
                            Context ctx = HookContext.app();
                            if (ctx == null || !hideEnabled(ctx)) return;
                            p.setResult(mask & ~CLEAR_ALL_BIT);
                        } catch (Throwable ignored) {
                        }
                    }
                });
    }

    static boolean hideEnabled(Context ctx) {
        long now = System.currentTimeMillis();
        if (now - sHideReadAt < HIDE_CACHE_MS) return sHide;
        sHideReadAt = now;
        try {
            sHide = Settings.System.getInt(ctx.getContentResolver(), KEY_HIDE, 1) != 0;
        } catch (Throwable t) {
            sHide = true;
        }
        return sHide;
    }
}
