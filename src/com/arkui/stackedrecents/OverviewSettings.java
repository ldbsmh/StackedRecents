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
        return getCardSettings(ctx)[0];
    }

    public static int getCardShiftDp(Context ctx) {
        return getCardSettings(ctx)[1];
    }

    /**
     * Both effective values as one snapshot: {scalePercent, shiftDp}. The file pair is read in
     * a single open; each dimension missing from the file falls back to its Settings.System
     * (adb) value, then to the default. Callers serving both values together (the content
     * provider) must use this instead of two independent reads, which could straddle a write.
     */
    public static int[] getCardSettings(Context ctx) {
        int[] file = OverviewSettingsStore.readPair(ctx);
        int scale = file[0] != OverviewSettingsStore.MISSING
                ? clamp(file[0], MIN_CARD_SCALE_PERCENT, MAX_CARD_SCALE_PERCENT)
                : systemValue(ctx, KEY_CARD_SCALE_PERCENT, DEFAULT_CARD_SCALE_PERCENT,
                        MIN_CARD_SCALE_PERCENT, MAX_CARD_SCALE_PERCENT);
        int shift = file[1] != OverviewSettingsStore.MISSING
                ? clamp(file[1], MIN_CARD_SHIFT_DP, MAX_CARD_SHIFT_DP)
                : systemValue(ctx, KEY_CARD_SHIFT_DP, DEFAULT_CARD_SHIFT_DP,
                        MIN_CARD_SHIFT_DP, MAX_CARD_SHIFT_DP);
        return new int[] {scale, shift};
    }

    private static int systemValue(Context ctx, String key, int fallback, int min, int max) {
        try {
            return clamp(Settings.System.getInt(ctx.getContentResolver(), key, fallback),
                    min, max);
        } catch (Throwable t) {
            return fallback;
        }
    }

    /**
     * UI write path: file store only, never throws. The dimension not being edited keeps its
     * currently effective value (file, else the adb Settings.System fallback), so saving one
     * slider cannot reset the other dimension to its default.
     */
    public static void setCardScalePercent(Context ctx, int percent) {
        int scale = clamp(percent, MIN_CARD_SCALE_PERCENT, MAX_CARD_SCALE_PERCENT);
        int shift = getCardShiftDp(ctx);
        OverviewSettingsStore.write(ctx, scale, shift);
    }

    public static void setCardShiftDp(Context ctx, int dp) {
        int shift = clamp(dp, MIN_CARD_SHIFT_DP, MAX_CARD_SHIFT_DP);
        int scale = getCardScalePercent(ctx);
        OverviewSettingsStore.write(ctx, scale, shift);
    }

    static int clamp(int value, int min, int max) {
        return value < min ? min : (value > max ? max : value);
    }
}
