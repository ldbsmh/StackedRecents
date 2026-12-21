/*
 * Stacked Recents for Pixel Launcher - settings for the overview (recents) cards.
 * SPDX-License-Identifier: Apache-2.0
 *
 * Two values:
 *   launcher_stack_overview_card_scale  percent 70..130, default 100 (stock overview_max_scale 0.70)
 *   launcher_stack_overview_card_shift  dp      0..60,   default 0
 *
 * Storage: the module's private files dir (overview_card.conf), read/written by the settings UI.
 * Settings.System is only a read fallback (values pushed with adb):
 *     adb shell settings put system launcher_stack_overview_card_scale 110
 * Writing Settings.System needs WRITE_SETTINGS, a permission the user has to grant in Settings,
 * which is why the UI does not use it (it threw a SecurityException on the target device).
 *
 * The hook runs in the Pixel launcher process, which cannot read the module's private files:
 * OverviewCardHook asks OverviewContentProvider for the current pair instead.
 */
package com.arkui.stackedrecents;

import android.content.Context;
import android.provider.Settings;

public final class OverviewSettings {
    public static final String KEY_CARD_SCALE_PERCENT = "launcher_stack_overview_card_scale";
    public static final String KEY_CARD_SHIFT_DP = "launcher_stack_overview_card_shift";

    public static final int DEFAULT_CARD_SCALE_PERCENT = 100;
    public static final int MIN_CARD_SCALE_PERCENT = 70;
    public static final int MAX_CARD_SCALE_PERCENT = 130;

    public static final int DEFAULT_CARD_SHIFT_DP = 0;
    public static final int MIN_CARD_SHIFT_DP = 0;
    public static final int MAX_CARD_SHIFT_DP = 60;

    private OverviewSettings() {}

    public static int getCardScalePercent(Context ctx) {
        int file = OverviewSettingsStore.readScalePercent(ctx, Integer.MIN_VALUE);
        if (file != Integer.MIN_VALUE) {
            return clamp(file, MIN_CARD_SCALE_PERCENT, MAX_CARD_SCALE_PERCENT);
        }
        try {
            return clamp(Settings.System.getInt(ctx.getContentResolver(),
                    KEY_CARD_SCALE_PERCENT, DEFAULT_CARD_SCALE_PERCENT),
                    MIN_CARD_SCALE_PERCENT, MAX_CARD_SCALE_PERCENT);
        } catch (Throwable t) {
            return DEFAULT_CARD_SCALE_PERCENT;
        }
    }

    public static int getCardShiftDp(Context ctx) {
        int file = OverviewSettingsStore.readShiftDp(ctx, Integer.MIN_VALUE);
        if (file != Integer.MIN_VALUE) {
            return clamp(file, MIN_CARD_SHIFT_DP, MAX_CARD_SHIFT_DP);
        }
        try {
            return clamp(Settings.System.getInt(ctx.getContentResolver(),
                    KEY_CARD_SHIFT_DP, DEFAULT_CARD_SHIFT_DP),
                    MIN_CARD_SHIFT_DP, MAX_CARD_SHIFT_DP);
        } catch (Throwable t) {
            return DEFAULT_CARD_SHIFT_DP;
        }
    }

    /** UI write path: file store only, never throws. */
    public static void setCardScalePercent(Context ctx, int percent) {
        int scale = clamp(percent, MIN_CARD_SCALE_PERCENT, MAX_CARD_SCALE_PERCENT);
        int shift = clamp(OverviewSettingsStore.readShiftDp(ctx, DEFAULT_CARD_SHIFT_DP),
                MIN_CARD_SHIFT_DP, MAX_CARD_SHIFT_DP);
        OverviewSettingsStore.write(ctx, scale, shift);
    }

    public static void setCardShiftDp(Context ctx, int dp) {
        int shift = clamp(dp, MIN_CARD_SHIFT_DP, MAX_CARD_SHIFT_DP);
        int scale = clamp(OverviewSettingsStore.readScalePercent(ctx, DEFAULT_CARD_SCALE_PERCENT),
                MIN_CARD_SCALE_PERCENT, MAX_CARD_SCALE_PERCENT);
        OverviewSettingsStore.write(ctx, scale, shift);
    }

    static int clamp(int value, int min, int max) {
        return value < min ? min : (value > max ? max : value);
    }
}
