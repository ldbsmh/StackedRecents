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
     * @return {scale, translation, alpha}
     */
    public static float[] compute(float primarySize, int pageSpacing, float offset,
            float direction, float amount, float spacing, float scaleStep, float viewportSize) {
        // direction == 0 means "no measurable ordering" (a single card, or neighbours not laid
        // out yet). There is no stack to build, so leave the card exactly where it is.
        if (direction == 0f || amount == 0f) return new float[] {1f, 0f, 1f};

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
        final float alpha;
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

            // Reference: shrink up to 20% and fade up to 20% over 2.5 viewport widths.
            // stack_scale_step 0.025 maps onto that 20% (8 * 0.025).
            final float progress = Math.min(1f, absDistance / (viewport * 2.5f));
            final float shrink = Math.min(0.35f, 8f * scaleStep);
            scale = 1f - shrink * progress;
            alpha = 1f - 0.20f * progress;
        } else {
            // Pull-in side: capped pull toward the centre, saturating at 0.8 viewport widths
            // of distance, so the neighbouring card overlaps the front card's edge instead of
            // sitting separated by the full native page gap.
            final float peekRightMax = clamp(spacingFactor * 35f * unit,
                    viewport * 0.08f, viewport * 0.25f);
            final float decay = Math.min(1f, absDistance / (viewport * 0.8f));
            extra = -peekRightMax * decay;

            // Reference: grow up to 4% and fade 2% over 1.5 viewport widths.
            // stack_scale_step 0.025 maps onto that 4% (1.6 * 0.025).
            final float progress = Math.min(1f, absDistance / (viewport * 1.5f));
            final float grow = Math.min(0.08f, 1.6f * scaleStep);
            scale = 1f + grow * progress;
            alpha = 1f - 0.02f * progress;
        }

        // Both branches pass through extra == 0 / scale == 1 at the centre, so a card
        // crossing the middle never jumps; amount fades the whole effect for the
        // fullscreen / grid / modal transitions.
        return new float[] {
                clamp(1f + (scale - 1f) * amount, MIN_SCALE, MAX_SCALE),
                extra * amount,
                clamp(1f + (alpha - 1f) * amount, 0f, 1f),
        };
    }

    /*
     * Live-tile synchronisation for the running task.
     *
     * The first card when entering overview from an app is not a snapshot: it is the
     * app's live surface, positioned by TaskViewSimulator's matrix (task rect +
     * taskPrimary/SecondaryTranslation, then carouselScale about a fixed pivot, then
     * scroll, then recentsViewScale about the same pivot). That matrix is built from
     * simulator fields the Launcher copies specific native translations into; the pose
     * this module composes onto the TaskView (scale about the card centre + primary
     * translation) never reaches it. The card outline therefore moves/scales with the
     * pose while the live content stays at the native rect - the few-px content vs
     * outline misalignment seen only on the running card. (PR #9's snapshot-radius sync
     * cannot help: there is no snapshot on this path.)
     *
     * To make the surface undergo the same pose transform as the view, fold the pose
     * into the simulator fields for the duration of one apply():
     *   carouselScale' = carouselScale * poseScale
     *   taskPrimaryTranslation   += deltaPrimary
     *   taskSecondaryTranslation += deltaSecondary
     *   targetAlpha *= poseAlpha
     * Scaling about the simulator pivot instead of the card centre shifts the surface
     * by (1 - poseScale) * (centre - pivot) relative to the view; the deltas cancel
     * that and add the pose translation. The deltas are added before the carousel and
     * recents scales in the matrix chain, so they are divided by the composed scale
     * they will be multiplied by. With that, surface transform = pose ∘ native.
     */

    /**
     * @return {newCarouselScale, deltaPrimary, deltaSecondary, alphaFactor}; identity
     *         deltas when any scale in the chain is degenerate (surface collapsed).
     */
    public static float[] liveTileSync(float poseScale, float poseTranslation, float poseAlpha,
            float centrePrimary, float centreSecondary,
            float pivotPrimary, float pivotSecondary,
            float carouselScale, float recentsScale) {
        float composed = poseScale * carouselScale * recentsScale;
        if (composed == 0f || Float.isNaN(composed)) {
            return new float[] {carouselScale, 0f, 0f, 1f};
        }
        float deltaPrimary = (poseTranslation
                + (1f - poseScale) * (centrePrimary - pivotPrimary)) / composed;
        float deltaSecondary = (1f - poseScale) * (centreSecondary - pivotSecondary) / composed;
        return new float[] {carouselScale * poseScale, deltaPrimary, deltaSecondary, poseAlpha};
    }

    /*
     * Post-entry heal decision.
     *
     * On device, the running card's content vs outline misalignment survives both the
     * snapshot-radius sync and the live-tile simulator fold, but taking a system
     * screenshot makes it disappear for the rest of the overview session. A screenshot
     * ends live-tile mode: the screenshot UI window / WM cancels or finishes the
     * recents animation, which routes through RecentsAnimationListener
     * .onSwitchToScreenshot() -> RecentsView.switchToScreenshot() (fresh
     * screenshotTask bitmap into the thumbnail, setShowScreenshot(true)) and
     * onRecentsAnimationComplete() (setRunningTaskViewShowScreenshot(true),
     * setCurrentTask(-1)). From then on the first card is an ordinary snapshot drawn
     * inside the TaskView, so it follows the posed outline exactly - which is why
     * only the first card was wrong and why the fix is permanent within the session.
     *
     * So run that same switch proactively once the entry has settled (stack amount
     * back to 1, i.e. fullscreenProgress 0), instead of waiting for a screenshot.
     * This decision is pure so the scheduling policy can be tested off-device.
     */
    public static final int HEAL_NONE = 0;
    public static final int HEAL_NOW = 1;
    public static final int HEAL_RETRY = 2;
    public static final int HEAL_GIVE_UP = 3;

    /**
     * @param active         stack currently eligible/active in overview
     * @param amount         stack amount 0..1 (1 = entry animation settled)
     * @param hasRunningTask a running (live-tile) card is present
     * @param alreadyHealed  heal already ran (or gave up) this overview session
     * @param attempts       heal retries already spent waiting for the entry to settle
     * @param maxAttempts    retry budget before giving up for this session
     */
    public static int healDecision(boolean active, float amount, boolean hasRunningTask,
            boolean alreadyHealed, int attempts, int maxAttempts) {
        if (!active || alreadyHealed || !hasRunningTask) return HEAL_NONE;
        if (amount >= 0.999f) return HEAL_NOW;
        return attempts < maxAttempts ? HEAL_RETRY : HEAL_GIVE_UP;
    }

    /*
     * Alpha composition state: {nativeAlpha, poseAlpha, resultAlpha, nativeKnown}.
     *
     * The pose alpha cannot just be multiplied in from the MultiValueAlpha.apply() hook:
     * that hook only runs when the Launcher recomputes its own alpha channels, while the
     * pose alpha changes on every swipe frame. A card that was deep in the stack (pose
     * alpha ~0.85) and is swiped to the centre (pose alpha 1) would keep the stale 0.85
     * until some unrelated Launcher state change re-applied alpha - the card stays
     * translucent and the card behind ghosts through it. So StackGeometry also pushes
     * alpha actively when the pose alpha changes, using the last native alpha the hook
     * observed. These transitions are pure so they can be tested off-device.
     */

    /** Fresh alpha state; native alpha unknown until the Launcher applies alpha once. */
    public static float[] newAlphaState() {
        return new float[] {1f, 1f, 1f, 0f};
    }

    /**
     * The Launcher's MultiValueAlpha.apply() just ran and the view alpha is
     * {@code currentAlpha}. Normally that is the freshly assigned native alpha and the
     * pose factor multiplies on top. But apply() can also early-return without touching
     * the view (aggregated value unchanged), in which case currentAlpha is still our
     * previous result and multiplying again would compound the fade every call; that
     * case is recognised by currentAlpha equalling the previous result.
     *
     * @return alpha to set on the view
     */
    public static float alphaOnNativeApply(float[] state, float currentAlpha, float poseAlpha) {
        if (state[3] != 0f && currentAlpha == state[2]) {
            // No native reset happened; keep the recorded native alpha.
            state[1] = poseAlpha;
            state[2] = state[0] * poseAlpha;
            return state[2];
        }
        state[0] = currentAlpha;
        state[1] = poseAlpha;
        state[2] = currentAlpha * poseAlpha;
        state[3] = 1f;
        return state[2];
    }

    /**
     * The pose alpha changed outside any Launcher alpha apply; push the recomposed
     * alpha actively. Returns NaN when the native alpha was never observed, in which
     * case the caller must not touch the view alpha (it may be a native 0 hiding the
     * card) and the next native apply will compose correctly via alphaOnNativeApply.
     */
    public static float alphaOnPoseChange(float[] state, float poseAlpha) {
        if (state[3] == 0f) return Float.NaN;
        state[1] = poseAlpha;
        state[2] = state[0] * poseAlpha;
        return state[2];
    }

    /** Pose removed: restore the native alpha. NaN when native was never observed. */
    public static float alphaOnClear(float[] state) {
        if (state[3] == 0f) return Float.NaN;
        state[1] = 1f;
        state[2] = state[0];
        return state[2];
    }

    private static float clamp(float value, float min, float max) {
        return value < min ? min : (value > max ? max : value);
    }
}
