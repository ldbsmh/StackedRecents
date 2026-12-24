/*
 * Off-device check of the stacked geometry.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.arkui.stackedrecents;

public final class GeometryTest {

    private static int checks;
    private static int failures;

    private static void ok(String what, boolean cond) {
        checks++;
        if (!cond) {
            failures++;
            System.out.println("FAIL " + what);
        }
    }

    private static void near(String what, float got, float want, float tol) {
        checks++;
        // !(diff <= tol), not diff > tol: a NaN diff must fail, not slip through.
        if (!(Math.abs(got - want) <= tol)) {
            failures++;
            System.out.printf("FAIL %s: got %.6f want %.6f%n", what, got, want);
        }
    }

    public static void main(String[] args) {
        final int W = 960;
        final int SP = 40;
        final float STRIDE = W + SP;

        System.out.println("behind  scale    alpha   tx");
        for (int i = 0; i <= 8; i++) {
            float[] p = StackPose.compute(W, SP, i * STRIDE, 1f, 1f, 0.28f, 0.025f);
            System.out.printf("%5d  %.4f  %.2f  %9.2f%n", i, p[0], p[2], p[1]);
        }

        // 1. Every card stays fully opaque: this is the whole point of removing the 3-card cap.
        for (int i = 0; i <= 20; i++) {
            float[] p = StackPose.compute(W, SP, i * STRIDE, 1f, 1f, 0.28f, 0.025f);
            near("alpha at behind=" + i, p[2], 1f, 1e-6f);
        }

        // 2. Scale decreases with depth until the safety floor, then remains non-negative.
        float prev = Float.MAX_VALUE;
        for (int i = 0; i <= 100; i++) {
            float s = StackPose.compute(W, SP, i * STRIDE, 1f, 1f, 0.28f, 0.025f)[0];
            ok("scale never increases at behind=" + i, s <= prev + 1e-6f);
            ok("scale stays above floor at behind=" + i, s >= StackPose.MIN_SCALE);
            prev = s;
        }
        near("deep stack clamps at minimum scale",
                StackPose.compute(W, SP, 100 * STRIDE, 1f, 1f, 0.28f, 0.025f)[0],
                StackPose.MIN_SCALE, 1e-6f);

        // 3. The 4th card must differ from the 3rd (upstream clamped both to 0.925).
        float s3 = StackPose.compute(W, SP, 3 * STRIDE, 1f, 1f, 0.28f, 0.025f)[0];
        float s4 = StackPose.compute(W, SP, 4 * STRIDE, 1f, 1f, 0.28f, 0.025f)[0];
        ok("4th card is not clamped to the 3rd", s4 < s3 - 1e-4f);
        near("scale at behind=4", s4, 0.90f, 1e-4f);

        // 4. First card behind peeks out ~17.7% of its width on the back side (left in
        //    LTR): its rendered offset is negative even though its page sits past the
        //    front card, so each successive card is covered by the one before it.
        float[] first = StackPose.compute(W, SP, STRIDE, 1f, 1f, 0.28f, 0.025f);
        near("first behind card exposure", -(first[1] + STRIDE) / W, 0.177f, 0.005f);
        ok("first behind card renders on the back side", first[1] + STRIDE < 0f);

        // 4b. direction == 0 means "no measurable order" (single card, or neighbours not laid out
        //     yet). The card must not move at all - an empty stack must not emit a translation.
        for (float probe : new float[] {-900f, -240f, 0f, 240f, 900f}) {
            float[] none = StackPose.compute(W, SP, probe, 0f, 1f, 0.28f, 0.025f);
            near("direction=0 keeps translation", none[1], 0f, 1e-6f);
            near("direction=0 keeps scale", none[0], 1f, 1e-6f);
            near("direction=0 keeps alpha", none[2], 1f, 1e-6f);
        }

        // 4c. compute + CardSettle integration: an absorbed offset jump must not move the
        //     rendered card. The residual restores the offset fed into the geometry and
        //     anchors the translation, so natural + translation and the scale stay put.
        //     (Feeding compute() the raw jumped offset and adding the residual to its
        //     translation compensates the jump twice and throws the card backwards.)
        CardSettle settle = new CardSettle();
        float naturalBefore = 2f * STRIDE;
        settle.update(naturalBefore, naturalBefore, STRIDE, false, 0L);
        float[] poseBefore = StackPose.compute(W, SP, naturalBefore + settle.positionResidual(),
                1f, 1f, 0.28f, 0.025f);
        StackPose.applyPositionResidual(poseBefore, settle.positionResidual());
        float renderedBefore = naturalBefore + poseBefore[1];

        float naturalAfter = naturalBefore + 800f;   // jump > half a page: absorbed
        settle.update(naturalAfter, naturalAfter, STRIDE, false, 16L);
        near("jump absorbed into residual", settle.positionResidual(), -800f, 1e-3f);
        float[] poseAfter = StackPose.compute(W, SP, naturalAfter + settle.positionResidual(),
                1f, 1f, 0.28f, 0.025f);
        StackPose.applyPositionResidual(poseAfter, settle.positionResidual());
        near("absorbed jump does not move rendered position",
                naturalAfter + poseAfter[1], renderedBefore, 1e-3f);
        near("absorbed jump does not change scale", poseAfter[0], poseBefore[0], 1e-6f);

        // The jump back is absorbed the same way: still no rendered movement.
        settle.update(naturalBefore, naturalBefore, STRIDE, false, 32L);
        float[] poseBack = StackPose.compute(W, SP, naturalBefore + settle.positionResidual(),
                1f, 1f, 0.28f, 0.025f);
        StackPose.applyPositionResidual(poseBack, settle.positionResidual());
        near("jump back does not move rendered position",
                naturalBefore + poseBack[1], renderedBefore, 1e-3f);
        near("jump back does not change scale", poseBack[0], poseBefore[0], 1e-6f);

        // 5. amount == 0 is a no-op.
        float[] off = StackPose.compute(W, SP, 5 * STRIDE, 1f, 0f, 0.28f, 0.025f);
        near("amount=0 scale", off[0], 1f, 1e-6f);
        near("amount=0 tx", off[1], 0f, 1e-6f);
        near("amount=0 alpha", off[2], 1f, 1e-6f);

        // 6. Passed cards (negative position, newer tasks, incoming side) are pulled
        //    in towards the front card, AOSPStackingRecent style, so the next card
        //    overlaps the front card instead of sitting a full page away separated.
        //    Front slot itself is the identity.
        float[] front = StackPose.compute(W, SP, 0f, 1f, 1f, 0.28f, 0.025f);
        near("front card tx", front[1], 0f, 1e-6f);
        near("front card scale", front[0], 1f, 1e-6f);
        float prevPull = -1f;
        for (float pos : new float[] {-0.5f, -1f, -2f, -3f, -8f}) {
            float[] passed = StackPose.compute(W, SP, pos * STRIDE, 1f, 1f, 0.28f, 0.025f);
            // direction=1: passed cards sit at negative offset, pull is towards +x.
            ok("passed card pulled towards front at " + pos, passed[1] > 0f);
            ok("passed pull saturates monotonically at " + pos, passed[1] > prevPull);
            ok("passed pull bounded at " + pos, passed[1] < 0.28f * 0.75f * W);
            ok("passed card slightly scaled up at " + pos,
                    passed[0] > 1f && passed[0] < 1.05f);
            prevPull = passed[1];
        }
        // One page out the incoming card overlaps the front card by roughly a fifth
        // of its width (pull minus the page gap), the reference look; two pages out
        // it has cleared the front slot again despite the pull.
        float[] incoming = StackPose.compute(W, SP, -STRIDE, 1f, 1f, 0.28f, 0.025f);
        float overlap = (-STRIDE + incoming[1] + W) / W;
        ok("incoming card overlaps front card", overlap > 0.10f && overlap < 0.25f);
        float[] cleared = StackPose.compute(W, SP, -2 * STRIDE, 1f, 1f, 0.28f, 0.025f);
        ok("passed card clears the front slot by two pages",
                -2 * STRIDE + cleared[1] + W <= 0f);
        // amount == 0 leaves passed cards untouched too.
        float[] passedOff = StackPose.compute(W, SP, -STRIDE, 1f, 0f, 0.28f, 0.025f);
        near("amount=0 passed tx", passedOff[1], 0f, 1e-6f);
        near("amount=0 passed scale", passedOff[0], 1f, 1e-6f);

        // 6b. Behind cards layer in order: rendered offset moves monotonically to the
        //     back side with depth, each successive sliver thinner than the last, and
        //     deep cards converge instead of marching off screen.
        float prevRendered = 0f;
        float prevSliver = Float.MAX_VALUE;
        for (int i = 1; i <= 12; i++) {
            float[] p = StackPose.compute(W, SP, i * STRIDE, 1f, 1f, 0.28f, 0.025f);
            float rendered = i * STRIDE + p[1];
            ok("behind rendered moves back at depth " + i, rendered < prevRendered);
            float sliver = prevRendered - rendered;
            ok("behind sliver thins at depth " + i, sliver < prevSliver);
            ok("behind rendered bounded at depth " + i, rendered > -0.28f * W);
            prevRendered = rendered;
            prevSliver = sliver;
        }

        // 6c. Continuity through the front slot: no jump as a card is swiped from the
        //     stack into the front position and on out the passed side, and the pose
        //     at the front slot itself is the identity from both branches.
        float eps = 0.001f * STRIDE;
        float renderedBeforeCentre = -eps
                + StackPose.compute(W, SP, -eps, 1f, 1f, 0.28f, 0.025f)[1];
        float renderedAfterCentre = eps
                + StackPose.compute(W, SP, eps, 1f, 1f, 0.28f, 0.025f)[1];
        ok("no jump through the centre",
                Math.abs(renderedAfterCentre - renderedBeforeCentre) < 0.01f * STRIDE);
        float prevSwipe = -Float.MAX_VALUE;
        for (int i = -40; i <= 0; i++) {
            // Swipe progression of one card: behind (position 2) to front (0) is the
            // second half; here position runs -2..0 (front to passed) rendered must
            // move monotonically away, never back over the revealed card.
            float pos = i * 0.05f;
            float rendered = pos * STRIDE
                    + StackPose.compute(W, SP, pos * STRIDE, 1f, 1f, 0.28f, 0.025f)[1];
            ok("passed rendered monotonic at " + pos, rendered > prevSwipe);
            prevSwipe = rendered;
        }
        // Partial amount (fullscreen/grid/modal gating) interpolates towards the deck
        // pose on both sides.
        float[] partialBehind = StackPose.compute(W, SP, 2 * STRIDE, 1f, 0.5f, 0.28f, 0.025f);
        float[] fullBehind = StackPose.compute(W, SP, 2 * STRIDE, 1f, 1f, 0.28f, 0.025f);
        near("partial amount tx interpolates", partialBehind[1], fullBehind[1] * 0.5f, 1e-3f);
        float[] partialPassed = StackPose.compute(W, SP, -2 * STRIDE, 1f, 0.5f, 0.28f, 0.025f);
        float[] fullPassed = StackPose.compute(W, SP, -2 * STRIDE, 1f, 1f, 0.28f, 0.025f);
        near("partial amount passed tx interpolates", partialPassed[1],
                fullPassed[1] * 0.5f, 1e-3f);
        near("partial amount passed scale interpolates", partialPassed[0] - 1f,
                (fullPassed[0] - 1f) * 0.5f, 1e-6f);

        // 7. RTL mirrors the deck: behind cards peek out to the right instead of the
        //    left, passed cards are pulled in from the right.
        float[] ltr = StackPose.compute(W, SP, 2 * STRIDE, 1f, 1f, 0.28f, 0.025f);
        float[] rtl = StackPose.compute(W, SP, -2 * STRIDE, -1f, 1f, 0.28f, 0.025f);
        near("RTL mirrors tx", rtl[1], -ltr[1], 1e-6f);
        near("RTL mirrors scale", rtl[0], ltr[0], 1e-6f);
        ok("RTL behind card renders on the back side", -2 * STRIDE + rtl[1] > 0f);
        float[] rtlPassed = StackPose.compute(W, SP, STRIDE, -1f, 1f, 0.28f, 0.025f);
        float[] ltrPassed = StackPose.compute(W, SP, -STRIDE, 1f, 1f, 0.28f, 0.025f);
        near("RTL passed pull mirrors", rtlPassed[1], -ltrPassed[1], 1e-6f);
        near("RTL passed scale mirrors", rtlPassed[0], ltrPassed[0], 1e-6f);
        ok("RTL incoming card overlaps front card",
                STRIDE + rtlPassed[1] < W);

        System.out.printf("%n%d checks, %d failures%n", checks, failures);
        if (failures > 0) System.exit(1);
        System.out.println("PASS");
    }
}
