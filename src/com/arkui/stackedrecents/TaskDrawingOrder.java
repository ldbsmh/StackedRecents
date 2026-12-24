/*
 * Pure task-slot drawing-order mapping.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.arkui.stackedrecents;

public final class TaskDrawingOrder {
    private TaskDrawingOrder() {}

    /**
     * Reverses task slots only; non-task child slots retain their positions.
     *
     * This is the fallback for frames where no scroll position is known yet. It matches the
     * depth order below when the front card is the first task and depth grows with child
     * index, which is the resting state the one-sided stack was built for.
     */
    public static int[] build(boolean[] taskMask) {
        if (taskMask == null) throw new IllegalArgumentException("taskMask == null");
        float[] depth = new float[taskMask.length];
        for (int i = 0; i < depth.length; i++) depth[i] = i;
        return build(taskMask, depth);
    }

    /**
     * Depth order for the symmetric stack: task slots are filled farthest-first, so the card
     * nearest the front position is drawn last (on top) and cards on both sides peek out from
     * behind it. Non-task slots keep their positions, so Launcher chrome is neither promoted
     * nor demoted.
     *
     * @param depth per-child distance from the front position (any unit, larger = farther);
     *              only entries where {@code taskMask} is true are read. Equal depths draw the
     *              higher child index first, preserving the previous fixed order at the exact
     *              midpoint of a swipe; the order flips once the incoming card is nearer the
     *              front than the outgoing one, which is when it becomes the front card.
     */
    public static int[] build(boolean[] taskMask, float[] depth) {
        if (taskMask == null) throw new IllegalArgumentException("taskMask == null");
        if (depth == null || depth.length != taskMask.length) {
            throw new IllegalArgumentException("depth must match taskMask length");
        }
        int[] order = new int[taskMask.length];
        int[] slots = new int[taskMask.length];
        int count = 0;
        for (int i = 0; i < taskMask.length; i++) {
            order[i] = i;
            if (taskMask[i]) slots[count++] = i;
        }
        // Insertion sort: task counts are small and this runs once per update frame, not per
        // drawing slot. Sort the task child indexes farthest-first.
        int[] tasks = new int[count];
        System.arraycopy(slots, 0, tasks, 0, count);
        for (int i = 1; i < count; i++) {
            int task = tasks[i];
            int j = i - 1;
            while (j >= 0 && drawnAfter(tasks[j], task, depth)) {
                tasks[j + 1] = tasks[j];
                j--;
            }
            tasks[j + 1] = task;
        }
        for (int i = 0; i < count; i++) order[slots[i]] = tasks[i];
        return order;
    }

    /** True when {@code a} must be drawn after {@code b} (a is nearer, or tied with lower index). */
    private static boolean drawnAfter(int a, int b, float[] depth) {
        if (depth[a] != depth[b]) return depth[a] < depth[b];
        return a < b;
    }
}
