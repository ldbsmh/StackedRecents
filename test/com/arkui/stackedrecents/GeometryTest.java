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

        // 4. First card behind exposes ~17.7% of its width (matches the upstream comment).
        float[] first = StackPose.compute(W, SP, STRIDE, 1f, 1f, 0.28f, 0.025f);
        near("first behind card exposure", (first[1] + STRIDE) / W, 0.177f, 0.005f);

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

        // 6. The stack is symmetric: cards on the passed side (negative offset) compress
        //    towards the front card with the mirror image of the behind-side pose, instead
        //    of staying at their flat page offsets with gaps between them.
        float[] passed = StackPose.compute(W, SP, -2 * STRIDE, 1f, 1f, 0.28f, 0.025f);
        float[] behind2 = StackPose.compute(W, SP, 2 * STRIDE, 1f, 1f, 0.28f, 0.025f);
        near("passed card tx mirrors behind card", passed[1], -behind2[1], 1e-6f);
        near("passed card scale mirrors behind card", passed[0], behind2[0], 1e-6f);
        ok("passed card is pulled towards the front card", passed[1] > 0f);
        // First passed card exposes the same sliver as the first behind card.
        float[] firstPassed = StackPose.compute(W, SP, -STRIDE, 1f, 1f, 0.28f, 0.025f);
        near("first passed card exposure", -(firstPassed[1] - STRIDE) / W, 0.177f, 0.005f);

        // 6b. Symmetry and continuity across the front card: rendered offset is an odd,
        //     monotonic function of position and scale an even one, with no jump or kink at
        //     position 0, so a card swiped through the centre moves smoothly and the settle
        //     residual keeps anchoring it on both sides.
        float prevRendered = -Float.MAX_VALUE;
        for (int i = -24; i <= 24; i++) {
            float pos = i * 0.25f;
            float[] plus = StackPose.compute(W, SP, pos * STRIDE, 1f, 1f, 0.28f, 0.025f);
            float[] minus = StackPose.compute(W, SP, -pos * STRIDE, 1f, 1f, 0.28f, 0.025f);
            near("scale symmetric at position " + pos, minus[0], plus[0], 1e-6f);
            near("rendered offset antisymmetric at position " + pos,
                    -pos * STRIDE + minus[1], -(pos * STRIDE + plus[1]), 1e-3f);
            float rendered = pos * STRIDE + plus[1];
            ok("rendered offset monotonic at position " + pos, rendered > prevRendered);
            prevRendered = rendered;
        }
        float eps = 0.001f * STRIDE;
        float renderedBeforeCentre = -eps
                + StackPose.compute(W, SP, -eps, 1f, 1f, 0.28f, 0.025f)[1];
        float renderedAfterCentre = eps
                + StackPose.compute(W, SP, eps, 1f, 1f, 0.28f, 0.025f)[1];
        ok("no jump through the centre",
                Math.abs(renderedAfterCentre - renderedBeforeCentre) < 0.01f * STRIDE);
        // Partial amount (fullscreen/grid/modal gating) stays symmetric too.
        float[] partialPlus = StackPose.compute(W, SP, 2 * STRIDE, 1f, 0.5f, 0.28f, 0.025f);
        float[] partialMinus = StackPose.compute(W, SP, -2 * STRIDE, 1f, 0.5f, 0.28f, 0.025f);
        near("partial amount tx symmetric", partialMinus[1], -partialPlus[1], 1e-6f);
        near("partial amount scale symmetric", partialMinus[0], partialPlus[0], 1e-6f);

        // 7. RTL mirrors the stacking direction. In RTL the older cards sit at negative offsets,
        // so mirroring the input is what mirrors the output.
        float[] ltr = StackPose.compute(W, SP, 2 * STRIDE, 1f, 1f, 0.28f, 0.025f);
        float[] rtl = StackPose.compute(W, SP, -2 * STRIDE, -1f, 1f, 0.28f, 0.025f);
        near("RTL mirrors tx", rtl[1], -ltr[1], 1e-6f);
        near("RTL mirrors scale", rtl[0], ltr[0], 1e-6f);

        System.out.printf("%n%d checks, %d failures%n", checks, failures);
        if (failures > 0) System.exit(1);
        System.out.println("PASS");
    }
}
