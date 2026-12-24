/*
 * Pure task-slot drawing-order mapping.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.arkui.stackedrecents;

public final class TaskDrawingOrder {
    private TaskDrawingOrder() {}

    /**
     * Monotonic deck order: task slots are filled highest child index first, so the lowest
     * task index is drawn last (on top) and every later (newer) card covers the one before
     * it - like a row of cards pushed over, each lying on the previous.
     *
     * Child index is task order in this pager: index 0 among tasks is the newest task and
     * the resting front card, and depth behind it grows with index (the fallback this
     * replaces already relied on that, and StackPose's "behind" side is the higher-index
     * side). The order therefore depends only on task order, never on the scroll position:
     * it cannot flip at a swipe midpoint. Swiping to an older card pushes the newer cards
     * off the front slot over the top of the deck (see StackPose: pulled in to overlap
     * the front card, AOSPStackingRecent style), so the revealed card ends up fully
     * visible underneath them once they clear, and the cards behind it peek out in
     * index order, each covered by the next.
     *
     * Non-task slots keep their positions, so Launcher chrome is neither promoted nor
     * demoted. A task that has not been laid out yet keeps its index rank: it has no size
     * to paint with, and promoting/demoting it for a frame would break the monotonic order
     * the moment it does lay out.
     */
    public static int[] build(boolean[] taskMask) {
        if (taskMask == null) throw new IllegalArgumentException("taskMask == null");
        int[] order = new int[taskMask.length];
        int[] slots = new int[taskMask.length];
        int count = 0;
        for (int i = 0; i < taskMask.length; i++) {
            order[i] = i;
            if (taskMask[i]) slots[count++] = i;
        }
        // Fill task slots highest-index first: slots[] is ascending, so walk it backwards.
        for (int i = 0; i < count; i++) order[slots[i]] = slots[count - 1 - i];
        return order;
    }
}
