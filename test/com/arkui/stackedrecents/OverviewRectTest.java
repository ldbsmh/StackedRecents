/*
 * Tests for the overview card size / shift helper.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.arkui.stackedrecents;

public final class OverviewRectTest {
    private static int checks;
    private static int failures;

    private static void ok(String what, boolean cond) {
        checks++;
        if (!cond) {
            failures++;
            System.out.println("FAIL " + what);
        }
    }

    private static void eq(String what, int got, int want) {
        checks++;
        if (got != want) {
            failures++;
            System.out.printf("FAIL %s: got %d want %d%n", what, got, want);
        }
    }

    private static void near(String what, float got, float want, float tol) {
        checks++;
        // !(diff <= tol), not diff > tol: a NaN diff must fail, not slip through.
        if (!(Math.abs(got - want) <= tol)) {
            failures++;
            System.out.printf("FAIL %s: got %.4f want %.4f%n", what, got, want);
        }
    }

    public static void main(String[] args) {
        // Scale factors are percent/100 and clamped to the UI range.
        near("100% is stock", OverviewRect.scaleFactor(100), 1f, 1e-6f);
        near("130%", OverviewRect.scaleFactor(130), 1.3f, 1e-6f);
        near("70%", OverviewRect.scaleFactor(70), 0.7f, 1e-6f);
        near("too large clamps", OverviewRect.scaleFactor(999), 1.3f, 1e-6f);
        near("too small clamps", OverviewRect.scaleFactor(-5), 0.7f, 1e-6f);

        // Shift is clamped, density multiplication is the caller's job.
        eq("0 shift", OverviewRect.shiftDp(0), 0);
        eq("20 shift", OverviewRect.shiftDp(20), 20);
        eq("too negative clamps to 0", OverviewRect.shiftDp(-3), 0);
        eq("too large clamps to 60", OverviewRect.shiftDp(500), 60);

        // Scaling about the centre keeps the centre and scales both dimensions.
        int[] r = {100, 200, 1100, 1800};            // 1000 x 1600, centre (600, 1000)
        OverviewRect.scaleAboutCenter(r, 1.3f);
        eq("scale left", r[0], 600 - 650);
        eq("scale right", r[2], 600 + 650);
        eq("scale top", r[1], 1000 - 1040);
        eq("scale bottom", r[3], 1000 + 1040);
        eq("centre x kept", (r[0] + r[2]) / 2, 600);
        eq("centre y kept", (r[1] + r[3]) / 2, 1000);

        // Stock scale is a no-op.
        int[] stock = {100, 200, 1100, 1800};
        OverviewRect.scaleAboutCenter(stock, 1f);
        eq("stock left", stock[0], 100);
        eq("stock bottom", stock[3], 1800);

        // Shift moves both edges down by the same amount.
        int[] s = {100, 200, 1100, 1800};
        OverviewRect.shiftDown(s, 48);
        eq("shift top", s[1], 248);
        eq("shift bottom", s[3], 1848);
        OverviewRect.shiftDown(s, 0);
        eq("zero shift top", s[1], 248);

        // fitShift never pushes the bottom edge below the screen, and never moves it up.
        eq("fits entirely", OverviewRect.fitShift(200, 1800, 2400, 48), 48);
        eq("clamped to screen bottom", OverviewRect.fitShift(200, 2390, 2400, 48), 10);
        eq("already past bottom", OverviewRect.fitShift(200, 2450, 2400, 48), 0);
        eq("negative shift untouched", OverviewRect.fitShift(200, 1800, 2400, -5), -5);

        System.out.println("OverviewRectTest: " + checks + " checks, " + failures + " failures");
        if (failures != 0) System.exit(1);
    }
}
