/*
 * Stacked Recents for Pixel Launcher
 * SPDX-License-Identifier: Apache-2.0
 *
 * Pure geometry. No Android, no Xposed, so it can be tested on a plain JVM.
 *
 * Derived from RecentsView.updateStackedTaskTransform() in the ArkUI Launcher3 tree. Deliberate
 * changes: the original stopped at three cards behind (Math.min(3f, behind) plus an alpha fade
 * that reached 0 at behind == 3); both limits are removed here, so every task in the list
 * participates in the stack and stays fully opaque. The stack is also symmetric: ArkUI only
 * compressed the cards behind the front card and left the cards on the other side at their
 * flat page offsets, so swiping back towards them showed separated cards with gaps. Here both
 * sides compress towards the front card with the same curve (iOS-style deck), which requires
 * the caller to draw nearer cards above farther ones on both sides (see TaskDrawingOrder).
 */
package com.arkui.stackedrecents;

public final class StackPose {

    /** Prevent pathological task counts or malformed settings from producing negative scales. */
    public static final float MIN_SCALE = 0.10f;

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
     * @param primarySize card extent along the pager axis, px
     * @param pageSpacing gap between pages, px
     * @param offset      card start minus the pager scroll, px
     * @param direction   sign that maps a coordinate delta onto "pages behind"
     * @param amount      stack strength 0..1 (fullscreen / grid / modal gating applied)
     * @param spacing     stack_spacing, ArkUI default 0.28
     * @param scaleStep   stack_scale_step, ArkUI default 0.025
     * @return {scale, translation, alpha}
     */
    public static float[] compute(float primarySize, int pageSpacing, float offset,
            float direction, float amount, float spacing, float scaleStep) {
        // direction == 0 means "no measurable ordering" (a single card, or neighbours not laid
        // out yet). There is no stack to build, so leave the card exactly where it is; scaling the
        // empty formula by zero would still emit a translation equal to -offset.
        if (direction == 0f) return new float[] {1f, 0f, 1f};

        final float stride = Math.max(1f, primarySize + pageSpacing);
        final float position = direction * offset / stride;
        // Depth is unsigned: both sides of the front card stack. position > 0 is the side
        // ArkUI compressed ("behind"); position < 0 is the side it left flat, which is the
        // side revealed when swiping back, and the one that used to show separated cards.
        final float depth = Math.abs(position);

        // The asymptotic curve exposes a thinner sliver for every successive card without a
        // hard depth cap. Mirroring it by sign keeps the rendered offset an odd function of
        // position, so it is continuous (and smooth) through the front card at position 0:
        // a card crossing the centre neither jumps nor changes speed abruptly, and the
        // settle residual anchoring above keeps working on both sides.
        final float stackedOffset = Math.signum(position) * direction * primarySize * spacing
                * (1f - (float) Math.exp(-depth));

        // Keep the module's existing unbounded-depth scaling and fully opaque cards.
        final float scale = Math.max(MIN_SCALE, 1f - scaleStep * depth * amount);
        final float alpha = 1f;
        return new float[] {scale, (stackedOffset - offset) * amount, alpha};
    }
}
