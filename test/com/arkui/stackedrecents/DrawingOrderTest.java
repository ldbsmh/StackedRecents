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
        System.out.println(checks + " checks, " + failures + " failures");
        if (failures != 0) System.exit(1);
        System.out.println("PASS");
    }
}
