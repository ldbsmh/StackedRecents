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

        // Depth order for the symmetric stack: farthest first, front card last (on top),
        // whichever side of it the other cards sit on.
        eq("front card in the middle",
                TaskDrawingOrder.build(new boolean[] {true, true, true, true, true},
                        new float[] {2f, 1f, 0f, 1f, 2f}),
                new int[] {4, 0, 3, 1, 2});
        eq("front card first, depth grows with index (old resting order)",
                TaskDrawingOrder.build(new boolean[] {true, true, true, true},
                        new float[] {0f, 1f, 2f, 3f}),
                new int[] {3, 2, 1, 0});
        eq("front card last, depth shrinks with index",
                TaskDrawingOrder.build(new boolean[] {true, true, true, true},
                        new float[] {3f, 2f, 1f, 0f}),
                new int[] {0, 1, 2, 3});
        eq("depth order keeps non-task slots",
                TaskDrawingOrder.build(new boolean[] {false, true, false, true, true},
                        new float[] {0f, 0f, 0f, 1f, 2f}),
                new int[] {0, 4, 2, 3, 1});
        // Swipe midpoint: equal depths keep the previous fixed order; once the incoming
        // card is nearer the front it is drawn on top.
        eq("swipe midpoint tie keeps old order",
                TaskDrawingOrder.build(new boolean[] {true, true}, new float[] {0.5f, 0.5f}),
                new int[] {1, 0});
        eq("incoming card nearer draws on top",
                TaskDrawingOrder.build(new boolean[] {true, true}, new float[] {0.6f, 0.4f}),
                new int[] {0, 1});
        checks++;
        try {
            TaskDrawingOrder.build(new boolean[] {true, true}, new float[] {1f});
            failures++;
            System.out.println("FAIL mismatched depth length accepted");
        } catch (IllegalArgumentException expected) {
            // expected
        }
        System.out.println(checks + " checks, " + failures + " failures");
        if (failures != 0) System.exit(1);
        System.out.println("PASS");
    }
}
