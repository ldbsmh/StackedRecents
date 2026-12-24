/*
 * Pure task-slot drawing-order mapping.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.arkui.stackedrecents;

public final class TaskDrawingOrder {
    private TaskDrawingOrder() {}

    /** Reverses task slots only; non-task child slots retain their positions. */
    public static int[] build(boolean[] taskMask) {
        if (taskMask == null) throw new IllegalArgumentException("taskMask == null");
        int[] order = new int[taskMask.length];
        int[] slots = new int[taskMask.length];
        int count = 0;
        for (int i = 0; i < taskMask.length; i++) {
            order[i] = i;
            if (taskMask[i]) slots[count++] = i;
        }
        for (int i = 0; i < count; i++) order[slots[i]] = slots[count - 1 - i];
        return order;
    }
}
