/*
 * Drawing-order mapping tests.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.arkui.stackedrecents;

import java.util.Arrays;

public final class DrawingOrderTest {
    private static int checks;
    private static int failures;
    private static void eq(String name, int[] got, int[] expected) {
        checks++;
        if (!Arrays.equals(got, expected)) {
            failures++;
            System.out.println("FAIL " + name + " got=" + Arrays.toString(got)
                    + " expected=" + Arrays.toString(expected));
        }
    }
    public static void main(String[] args) {
        eq("two tasks", TaskDrawingOrder.build(new boolean[] {true, true}),
                new int[] {1, 0});
        eq("three tasks", TaskDrawingOrder.build(new boolean[] {true, true, true}),
                new int[] {2, 1, 0});
        eq("non-task slots", TaskDrawingOrder.build(
                new boolean[] {false, true, false, true, false}),
                new int[] {0, 3, 2, 1, 4});
        eq("single task", TaskDrawingOrder.build(new boolean[] {false, true, false}),
                new int[] {0, 1, 2});
        boolean[] ten = new boolean[10];
        Arrays.fill(ten, true);
        eq("ten tasks", TaskDrawingOrder.build(ten),
                new int[] {9,8,7,6,5,4,3,2,1,0});

        // Monotonic deck order: every later (newer, lower-index) card is drawn after -
        // on top of - the one before it, regardless of scroll position. There is no
        // depth input and no midpoint flip to test: the same mask always yields the
        // same order, at rest and mid-swipe alike.
        int[] order = TaskDrawingOrder.build(ten);
        for (int i = 0; i + 1 < ten.length; i++) {
            checks++;
            int posNewer = -1;
            int posOlder = -1;
            for (int slot = 0; slot < order.length; slot++) {
                if (order[slot] == i) posNewer = slot;
                if (order[slot] == i + 1) posOlder = slot;
            }
            if (!(posNewer > posOlder)) {
                failures++;
                System.out.println("FAIL card " + i + " not above card " + (i + 1));
            }
        }
        // Non-task chrome interleaved with tasks keeps its slot while task order stays
        // monotonic around it.
        eq("monotonic with chrome slots", TaskDrawingOrder.build(
                new boolean[] {true, false, true, true, false, true}),
                new int[] {5, 1, 3, 2, 4, 0});
        checks++;
        try {
            TaskDrawingOrder.build(null);
            failures++;
            System.out.println("FAIL null mask accepted");
        } catch (IllegalArgumentException expected) {
            // expected
        }
        System.out.println(checks + " checks, " + failures + " failures");
        if (failures != 0) System.exit(1);
        System.out.println("PASS");
    }
}
