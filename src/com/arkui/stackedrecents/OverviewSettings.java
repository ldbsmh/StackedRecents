/*
 * Stacked Recents for Pixel Launcher - settings for the overview (recents) cards.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.arkui.stackedrecents;

import android.content.Context;
import android.provider.Settings;

/**
 * 最近任务卡片的两项独立参数：放大 / 下移。
 *
 * Both keys live in Settings.System, readable and writable by the module UI (and by adb without
 * any permission), named the same way as the existing launcher_stack_* keys:
 *
 *   launcher_stack_overview_card_scale   percent, default 100 (stock overview_max_scale = 0.70)
 *   launcher_stack_overview_card_shift   dp,      default 0   (stock position)
 *
 * The values are clamped where they are written and again where they are read, so a stale or
 * hand-edited value can never push the card outside the screen.
 */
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
        return clampInt(Settings.System.getInt(ctx.getContentResolver(),
                KEY_CARD_SCALE_PERCENT, DEFAULT_CARD_SCALE_PERCENT),
                MIN_CARD_SCALE_PERCENT, MAX_CARD_SCALE_PERCENT);
    }

    public static void setCardScalePercent(Context ctx, int percent) {
        Settings.System.putInt(ctx.getContentResolver(), KEY_CARD_SCALE_PERCENT,
                clampInt(percent, MIN_CARD_SCALE_PERCENT, MAX_CARD_SCALE_PERCENT));
    }

    public static int getCardShiftDp(Context ctx) {
        return clampInt(Settings.System.getInt(ctx.getContentResolver(),
                KEY_CARD_SHIFT_DP, DEFAULT_CARD_SHIFT_DP), MIN_CARD_SHIFT_DP, MAX_CARD_SHIFT_DP);
    }

    public static void setCardShiftDp(Context ctx, int dp) {
        Settings.System.putInt(ctx.getContentResolver(), KEY_CARD_SHIFT_DP,
                clampInt(dp, MIN_CARD_SHIFT_DP, MAX_CARD_SHIFT_DP));
    }

    private static int clampInt(int value, int min, int max) {
        return value < min ? min : (value > max ? max : value);
    }
}
