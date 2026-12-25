/*
 * Stacked Recents for Pixel Launcher
 * SPDX-License-Identifier: Apache-2.0
 *
 * Pure geometry. No Android, no Xposed, so it can be tested on a plain JVM.
 *
 * Geometry re-derived from the screen-distance model used by AOSPStackingRecent
 * (github.com/C70246247/AOSPStackingRecent, RecentsHook.handleUpdateCurveProperties; that
 * project ships no LICENSE, so only the geometric idea and its published default parameters
 * are borrowed here, no code): cards are classified by which side of the viewport centre
 * their centre sits on, not by task age. Negative-side cards are compressed toward the
 * centre with a Hill/sigmoid blend onto a per-rank peek target and shrink; positive-side
 * cards are pulled back toward the centre by a capped amount and grow slightly. The
 * reference's raw pixel constants assume a ~1080 px viewport, so they are scaled by
 * viewportSize / 1080 and driven by this module's existing stack_spacing setting
 * (0.28 maps to the reference's default spacing factor 4.7).
 *
 * Deliberately not ported: the reference also shrinks getPageSpacing() by 120 px and
 * rewires dismiss translation / getOffsetAdjustment. This module's pager stride, snap and
 * CardSettle absorber are built on the native spacing, so the pull/compression magnitudes
 * are expressed against the real stride instead of changing the layout underneath them.
 * Dismissal still composes because StackGeometry feeds the dismiss translation into the
 * offset this geometry sees, and hit-testing follows the composed view translation.
 */
package com.arkui.stackedrecents;

public final class StackPose {

    /** Prevent pathological settings from producing negative or absurd scales. */
    public static final float MIN_SCALE = 0.10f;
    public static final float MAX_SCALE = 1.10f;

    /** Reference defaults (AOSPStackingRecent): spacing factor and tightness. */
    private static final float REF_SPACING_FACTOR = 4.7f;
    private static final float REF_TIGHTNESS = 0.72f;
    /** stack_spacing value that maps onto the reference default spacing factor. */
    private static final float DEFAULT_SPACING = 0.28f;
    /** Viewport extent the reference's raw pixel constants were tuned on. */
    private static final float REF_VIEWPORT = 1080f;

    private StackPose() {}

    /**
     * Anchor a pose to the pre-jump rendered position.
     *
     * The pose must have been computed at {@code offset + residual} (the offset CardSettle
     * restored), not at the raw offset. compute() already returns a translation relative to the
     * offset it was given, so feeding it the raw jumped offset and then adding the residual here
     * compensates the jump twice. Feeding it the restored offset keeps scale and stacked
     * position at their pre-jump values, and adding the residual to the translation then cancels
     * the jump in the rendered position (natural + translation), which is the single absorption
     * CardSettle intends.
     */
    public static float applyPositionResidual(float[] pose, float residual) {
        if (pose == null || pose.length < 2) {
            throw new IllegalArgumentException("pose must contain scale and translation");
        }
        pose[1] += residual;
        return pose[1];
    }

    /**
     * @param primarySize  card extent along the pager axis, px
     * @param pageSpacing  gap between pages, px
     * @param offset       card start minus the pager scroll, px
     * @param direction    page-order sign; 0 means no measurable ordering (no stack)
     * @param amount       stack strength 0..1 (fullscreen / grid / modal gating applied)
     * @param spacing      stack_spacing, default 0.28 (= reference spacing factor 4.7)
     * @param scaleStep    stack_scale_step, default 0.025
     * @param viewportSize RecentsView extent along the pager axis, px (<= 0 if unknown)
     * @return {scale, translation}; cards keep their native alpha (no pose fade)
     */
    public static float[] compute(float primarySize, int pageSpacing, float offset,
            float direction, float amount, float spacing, float scaleStep, float viewportSize) {
        // direction == 0 means "no measurable ordering" (a single card, or neighbours not laid
        // out yet). There is no stack to build, so leave the card exactly where it is.
        if (direction == 0f || amount == 0f) return new float[] {1f, 0f};

        final float stride = Math.max(1f, primarySize + pageSpacing);
        final float viewport = viewportSize > 0f ? viewportSize : stride * 1.21f;
        // Signed distance of the card centre from the viewport centre: the reference's
        // classifying quantity. Negative = the stacking side, positive = the pull-in side.
        final float distance = offset + primarySize / 2f - viewport / 2f;
        final float absDistance = Math.abs(distance);

        // Reference pixel constants, rescaled to this viewport and to the user's spacing.
        final float spacingFactor = REF_SPACING_FACTOR * (spacing / DEFAULT_SPACING);
        final float unit = viewport / REF_VIEWPORT;

        final float extra;
        final float scale;
        if (distance < 0f) {
            // Stacking side: blend the natural centre distance onto a per-rank peek target.
            // Rank is pages from the centre; the reference counts intervening cards with a
            // smoothed weight, which at rest is exactly this quotient and mid-swipe differs
            // only by the smoothing this continuous quotient already provides.
            final float rank = absDistance / stride;
            final float peek = clamp(spacingFactor * 14f * unit,
                    viewport * 0.03f, viewport * 0.12f);
            final float stackTarget = -rank * peek;
            final float baseK = Math.max(1f, spacingFactor * 55f * unit);
            final double exponent = 1.20 + REF_TIGHTNESS * 0.80 + rank * 0.05;
            final double hill = 1.0 / (1.0 + Math.pow(absDistance / baseK, exponent));
            final float finalDistance = (float) (distance * hill + stackTarget * (1.0 - hill));
            extra = finalDistance - distance;

            // Reference shrinks up to 20% over 2.5 viewport widths (its matching
            // fade is deliberately not ported: cards stay at native alpha).
            // stack_scale_step 0.025 maps onto that 20% (8 * 0.025).
            final float progress = Math.min(1f, absDistance / (viewport * 2.5f));
            final float shrink = Math.min(0.35f, 8f * scaleStep);
            scale = 1f - shrink * progress;
        } else {
            // Pull-in side: capped pull toward the centre, saturating at 0.8 viewport widths
            // of distance, so the neighbouring card overlaps the front card's edge instead of
            // sitting separated by the full native page gap.
            final float peekRightMax = clamp(spacingFactor * 35f * unit,
                    viewport * 0.08f, viewport * 0.25f);
            final float decay = Math.min(1f, absDistance / (viewport * 0.8f));
            extra = -peekRightMax * decay;

            // Reference grows up to 4% over 1.5 viewport widths (its 2% fade is
            // likewise not ported).
            // stack_scale_step 0.025 maps onto that 4% (1.6 * 0.025).
            final float progress = Math.min(1f, absDistance / (viewport * 1.5f));
            final float grow = Math.min(0.08f, 1.6f * scaleStep);
            scale = 1f + grow * progress;
        }

        // Both branches pass through extra == 0 / scale == 1 at the centre, so a card
        // crossing the middle never jumps; amount scales the whole effect down for
        // the fullscreen / grid / modal transitions.
        return new float[] {
                clamp(1f + (scale - 1f) * amount, MIN_SCALE, MAX_SCALE),
                extra * amount,
        };
    }

    /*
     * Post-entry heal decision.
     *
     * The running card (current app entering overview) shows the app's live surface,
     * positioned outside the TaskView, so its content sits a few px off the posed
     * outline; every other card is a snapshot inside its TaskView and follows the
     * outline exactly. Taking a system screenshot makes the misalignment disappear
     * for the rest of the session because a screenshot ends live-tile mode:
     * RecentsAnimationListener.onSwitchToScreenshot() ->
     * RecentsView.switchToScreenshot() captures a fresh bitmap into the thumbnail
     * (setShowScreenshot(true)), after which the first card is an ordinary snapshot.
     *
     * So run that same switch proactively once the entry has settled (stack amount
     * back to 1, i.e. fullscreenProgress 0), once per overview session. Pure so the
     * scheduling policy can be tested off-device.
     */
    public static final int HEAL_NONE = 0;
    public static final int HEAL_NOW = 1;
    public static final int HEAL_RETRY = 2;
    public static final int HEAL_GIVE_UP = 3;

    /**
     * @param active         stack currently eligible/active in overview
     * @param amount         stack amount 0..1 (1 = entry animation settled:
     *                       fullscreenProgress/grid/modal all back to 0)
     * @param hasRunningTask a running (live-tile) card is present
     * @param alreadyHealed  heal already ran (or gave up) this overview session
     * @param touching       a pointer is down on the overview (swipe-up-and-hold
     *                       scrub / card drag): never end live-tile mode under the
     *                       user's finger, however settled the amount looks
     * @param attempts       retries already spent waiting for the amount to settle
     *                       (touch waits do not consume this budget)
     * @param maxAttempts    retry budget before giving up for this session
     */
    public static int healDecision(boolean active, float amount, boolean hasRunningTask,
            boolean alreadyHealed, boolean touching, int attempts, int maxAttempts) {
        if (!active || alreadyHealed || !hasRunningTask) return HEAL_NONE;
        if (touching) return HEAL_RETRY;
        if (amount >= 0.999f) return HEAL_NOW;
        return attempts < maxAttempts ? HEAL_RETRY : HEAL_GIVE_UP;
    }

    private static float clamp(float value, float min, float max) {
        return value < min ? min : (value > max ? max : value);
    }
}
