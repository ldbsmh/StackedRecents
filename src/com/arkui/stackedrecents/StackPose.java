/*
 * Stacked Recents for Pixel Launcher
 * SPDX-License-Identifier: Apache-2.0
 *
 * Pure geometry. No Android, no Xposed, so it can be tested on a plain JVM.
 *
 * Derived from RecentsView.updateStackedTaskTransform() in the ArkUI Launcher3 tree. Deliberate
 * changes: the original stopped at three cards behind (Math.min(3f, behind) plus an alpha fade
 * that reached 0 at behind == 3); both limits are removed here, so every task in the list
 * participates in the stack and stays fully opaque. The deck is monotonic, like a row of
 * cards pushed over: each later (newer) card lies on top of the one before it, for the whole
 * swipe - the z-order never flips at the midpoint (see TaskDrawingOrder). Cards behind the
 * front card are therefore offset to the back side (left in LTR, mirrored in RTL), each
 * successive one peeking out a thinner sliver from behind the card covering it.
 *
 * The passed side follows the geometry idea of AOSPStackingRecent
 * (github.com/C70246247/AOSPStackingRecent, no licence file - idea only, no code copied):
 * cards on the incoming side are pulled in towards the front card so they overlap it
 * instead of sitting a full page away separated, and scaled up very slightly for depth.
 * Leaving that side flat was what made the deck look split in two on device.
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
        // Signed page position relative to the front slot. position > 0 is the "behind"
        // side: older tasks, higher child index, naturally laid out past the front card
        // (to the right in LTR). position < 0 is the passed side: newer tasks, lower
        // child index, which the monotonic z-order keeps on top of this card.
        final float position = direction * offset / stride;

        if (position <= 0f) {
            // Front card (position == 0) is the identity. Passed cards (newer tasks, on
            // the incoming side) are pulled in towards the front card, AOSPStackingRecent
            // style, so the next card overlaps the front card's edge instead of sitting
            // a full page away with a gap - that separation is what read as "not
            // stacked" on device. The pull saturates smoothly with depth
            // (depth / (depth + 0.35)): at one page out it is ~74% of its maximum,
            // ~21% of card width at the default spacing, so the incoming card covers
            // roughly a fifth of the front card; deeper cards pull only slightly more,
            // keeping their relative order and spacing. The pull's slope is bounded
            // (max pull / 0.35 per page < stride at any sane spacing), so the rendered
            // position stays monotonic through the front slot with no jump at 0, and a
            // card swiped away still clears the deck, just from the overlapped start.
            // A very slight scale-up (capped by the same saturation) gives the
            // incoming side its depth cue; alpha stays opaque like the rest of the deck.
            final float depth = -position;
            final float saturation = depth / (depth + 0.35f);
            final float pull = primarySize * spacing * 0.75f * saturation;
            final float scale = 1f + scaleStep * 1.6f * saturation * amount;
            return new float[] {scale, direction * pull * amount, 1f};
        }

        // Behind cards stack to the back side - left in LTR, mirrored in RTL - opposite
        // their natural page side. The asymptotic curve exposes a thinner sliver for
        // every successive card without a hard depth cap: the first card behind peeks
        // out by ~17.7% of its width at the default spacing, deeper cards converge
        // towards spacing * primarySize behind the front card. The rendered offset is
        // continuous through position 0 (both branches render at 0 there), so a card
        // swiped into the front slot neither jumps nor pops; the settle residual
        // anchoring above keeps working because compute() still returns a translation
        // relative to the offset it was given.
        final float stackedOffset = -direction * primarySize * spacing
                * (1f - (float) Math.exp(-position));

        // Keep the module's existing unbounded-depth scaling and fully opaque cards.
        final float scale = Math.max(MIN_SCALE, 1f - scaleStep * position * amount);
        final float alpha = 1f;
        return new float[] {scale, (stackedOffset - offset) * amount, alpha};
    }
}
