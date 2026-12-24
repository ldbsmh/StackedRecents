/*
 * Stacked Recents - card position smoothing.
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from PixelLauncherEnhanced's RecentsStyles.settle() (GPL-3.0); reimplemented here for
 * Apache-2.0 use. The problem it solves:
 *
 *   getPrimaryScroll() / page offsets do not move monotonically while the carousel settles. They
 *   can jump by hundreds of px between passes even when the user is not touching the screen, and
 *   a card sitting exactly on a geometry boundary (e.g. the 4th card at behind == 3) then flips
 *   between two poses frame after frame. That is the "card blinks in and out" symptom.
 *
 * The fix is to absorb unexpected jumps instead of propagating them:
 *   * a jump larger than half a page, while not flinging, is subtracted into a residual, so the
 *     rendered position does not move at all;
 *   * the residual is held for HOLD_MS so the jitter cannot immediately undo it;
 *   * afterwards it decays exponentially, so the card still ends up where layout wants it.
 *
 * Pure logic, no Android types, so it is unit-testable by driving `now` directly.
 */
package com.arkui.stackedrecents;

public final class CardSettle {

    /** Time constant of the residual decay, in ms. */
    public static final float TIME_CONSTANT_MS = 80f;
    /** Residuals smaller than this are dropped, so they cannot linger forever. */
    public static final float MIN_RESIDUAL = 0.5f;
    /** How long a freshly absorbed jump is protected from decay, in ms. */
    public static final long HOLD_MS = 80L;
    /** A change larger than this fraction of a page counts as a jump rather than motion. */
    public static final float JUMP_FRACTION = 0.5f;

    private float naturalPosition = Float.NaN;
    private float lastDistance = Float.NaN;
    private float positionResidual;
    private float distanceResidual;
    private long residualAt;
    private long holdUntil;

    /**
     * Legacy accessor. The current integration has no independent page-distance signal, so this
     * remains zero to prevent double compensation of the same primary-axis jump.
     */
    public float distanceResidual() {
        return 0f;
    }

    /**
     * Residual of the absorbed jump. The caller adds it to the offset fed into the geometry
     * (restoring the pre-jump offset, so scale and stacked position do not move) and to the
     * resulting translation (anchoring the rendered position, natural + translation, which
     * would otherwise follow the jumped natural position). It must not be added to a pose
     * computed from the raw jumped offset: that translation already compensates the jump.
     */
    public float positionResidual() {
        return positionResidual;
    }

    /** Whether a non-zero residual still needs animation frames to decay. */
    public boolean isSettling() {
        return positionResidual != 0f;
    }

    /**
     * @param natural  where layout actually put the card (primary start - primary scroll), px
     * @param distance the page distance used for the geometry, px
     * @param pageSize card primary-axis size + page spacing, px
     * @param flinging true while the scroller is still running; real motion is never absorbed
     * @param now      uptime millis
     * @return true while a residual is still non-zero, i.e. another frame is needed
     */
    public boolean update(float natural, float distance, float pageSize, boolean flinging,
            long now) {
        if (now > holdUntil) {
            long since = Math.max(residualAt, holdUntil);
            double decay = Math.exp(-(now - since) / (double) TIME_CONSTANT_MS);
            positionResidual = settled((float) (positionResidual * decay));
            distanceResidual = settled((float) (distanceResidual * decay));
        }

        final float threshold = pageSize * JUMP_FRACTION;

        float positionJump = natural - naturalPosition;
        if (!flinging && !Float.isNaN(positionJump) && Math.abs(positionJump) > threshold) {
            positionResidual -= positionJump;
            holdUntil = now + HOLD_MS;
        }

        // `distance` currently represents the same laid-out primary-axis value as `natural`
        // at the call site, so it must not absorb the jump a second time. Keep the legacy
        // accessor for compatibility, but carry the jump in the single positionResidual until
        // the caller supplies an independently measured distance.
        distanceResidual = 0f;

        naturalPosition = natural;
        lastDistance = distance;
        residualAt = now;

        return positionResidual != 0f;
    }

    /** Drop all state, used when the card leaves the stack. */
    public void reset() {
        naturalPosition = Float.NaN;
        lastDistance = Float.NaN;
        positionResidual = 0f;
        distanceResidual = 0f;
        residualAt = 0L;
        holdUntil = 0L;
    }

    /**
     * Drop any absorbed jump and adopt {@code natural} as the new baseline, so the very next
     * update() measures its jump from the current layout instead of from the frame before a
     * reflow. Used while the list is being re-laid out (a task was dismissed): the layout is
     * genuinely moving, nothing should be "absorbed" and decayed back.
     */
    public void snap(float natural) {
        positionResidual = 0f;
        distanceResidual = 0f;
        holdUntil = 0L;
        naturalPosition = natural;
        lastDistance = natural;
        residualAt = 0L;
    }

    private static float settled(float value) {
        return Math.abs(value) < MIN_RESIDUAL ? 0f : value;
    }
}
