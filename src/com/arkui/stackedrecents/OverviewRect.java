/*
 * Stacked Recents for Pixel Launcher - pure geometry for the overview card size / shift.
 * SPDX-License-Identifier: Apache-2.0
 *
 * Kept Android-free (only javac'd, no android.jar needed) so it can be unit tested on a plain
 * JVM next to StackPose / CardSettle / StackOrientation.
 */
package com.arkui.stackedrecents;

public final class OverviewRect {
    public static final int MAX_SCALE_PERCENT = 130;
    public static final int MIN_SCALE_PERCENT = 70;
    public static final int DEFAULT_SCALE_PERCENT = 100;
    public static final int MAX_SHIFT_DP = 60;
    public static final int DEFAULT_SHIFT_DP = 0;

    private OverviewRect() {}

    /** Card size as a multiplier of the stock rect (1f = stock). */
    public static float scaleFactor(int percent) {
        int clamped = clamp(percent, MIN_SCALE_PERCENT, MAX_SCALE_PERCENT);
        return clamped / 100f;
    }

    /** Card shift in dp, clamped to the range the settings UI offers. */
    public static int shiftDp(int dp) {
        return clamp(dp, 0, MAX_SHIFT_DP);
    }

    /**
     * Scale a rect about its own centre (in place). The launcher has already positioned the
     * rect (Gravity.CENTER inside the area left by the bottom inset), so scaling about the
     * centre keeps that placement and the card grows/shrinks evenly.
     */
    public static void scaleAboutCenter(int[] rect, float scale) {
        if (scale == 1f) return;
        int cx = (rect[0] + rect[2]) / 2;
        int cy = (rect[1] + rect[3]) / 2;
        int halfW = Math.round((rect[2] - rect[0]) * scale / 2f);
        int halfH = Math.round((rect[3] - rect[1]) * scale / 2f);
        rect[0] = cx - halfW;
        rect[1] = cy - halfH;
        rect[2] = cx + halfW;
        rect[3] = cy + halfH;
    }

    /** Move the rect down by dy (in place). */
    public static void shiftDown(int[] rect, int dy) {
        if (dy == 0) return;
        rect[1] += dy;
        rect[3] += dy;
    }

    /**
     * Clamp a shift so the card's bottom stays within the screen (its top may go above 0 only
     * when the card is taller than the screen, which cannot happen for the stock rect).
     */
    public static int fitShift(int top, int bottom, int screenHeight, int dy) {
        if (dy <= 0) return dy;
        int maxDown = screenHeight - bottom;
        return Math.min(dy, Math.max(0, maxDown));
    }

    private static int clamp(int value, int min, int max) {
        return value < min ? min : (value > max ? max : value);
    }
}
