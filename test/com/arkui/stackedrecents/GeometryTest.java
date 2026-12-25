/*
 * Off-device check of the stacked geometry.
 * SPDX-License-Identifier: Apache-2.0
 *
 * Geometry follows the screen-distance model of AOSPStackingRecent (see StackPose):
 * negative centre distance compresses onto a peek stack, positive centre distance is
 * pulled in by a capped amount. Fixture: 850 px card, 40 px page spacing, 1080 px
 * viewport, so the front card's offset (start - scroll) is the 115 px inset and a card
 * whose centre sits d px from the viewport centre has offset d + 115.
 */
package com.arkui.stackedrecents;

public final class GeometryTest {

    private static int checks;
    private static int failures;

    private static final int W = 850;
    private static final int SP = 40;
    private static final float STRIDE = W + SP;
    private static final float VIEW = 1080f;
    private static final float INSET = (VIEW - W) / 2f;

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

    /** Pose for a card whose centre is {@code distance} px from the viewport centre. */
    private static float[] at(float distance) {
        return StackPose.compute(W, SP, distance + INSET, 1f, 1f, 0.28f, 0.025f, VIEW);
    }

    /** Rendered centre distance after the pose translation is applied. */
    private static float renderedCentre(float distance) {
        return distance + at(distance)[1];
    }

    public static void main(String[] args) {
        System.out.println("distance  scale        tx  renderedCentre");
        for (int i = -3; i <= 3; i++) {
            float d = i * STRIDE;
            float[] p = at(d);
            System.out.printf("%8.0f  %.4f  %8.2f  %8.2f%n",
                    d, p[0], p[1], renderedCentre(d));
        }
        // No pose alpha: compute() returns exactly {scale, translation}, so cards
        // keep whatever alpha the Launcher assigned natively.
        ok("pose carries no alpha", at(-STRIDE).length == 2 && at(STRIDE).length == 2);

        // 1. The centred card is untouched, and both branches meet there continuously:
        //    a card crossing the middle must not jump.
        float[] centre = at(0f);
        near("centre tx", centre[1], 0f, 1e-6f);
        near("centre scale", centre[0], 1f, 1e-6f);
        ok("continuous left of centre", Math.abs(renderedCentre(-1f)) < 2f);
        ok("continuous right of centre", Math.abs(renderedCentre(1f)) < 2f);
        float prevRendered = renderedCentre(-3000f);
        for (float d = -2975f; d <= 3000f; d += 25f) {
            float rendered = renderedCentre(d);
            ok("no rendered jump at distance " + d,
                    Math.abs(rendered - prevRendered) < 30f);
            prevRendered = rendered;
        }

        // 2. Stacking side: the first card behind the front card is compressed to a centre
        //    ~144 px left of middle and exposes a clearly identifiable ~116 px sliver on
        //    the left (front card left edge at -425), not a near-total overlap.
        float leftCentre = renderedCentre(-STRIDE);
        near("first stacked centre", leftCentre, -144f, 6f);
        float leftEdge = leftCentre - W * at(-STRIDE)[0] / 2f;
        float exposed = -W / 2f - leftEdge;
        ok("first stacked card exposes a readable sliver", exposed > 90f && exposed < 150f);
        near("first stacked scale", at(-STRIDE)[0], 0.934f, 0.005f);

        // Deeper cards keep stepping left (centres strictly ordered at rest positions)
        // and shrink, but stay bounded near the stack instead of piling onto one point.
        float prevCentre = renderedCentre(-STRIDE);
        float prevScale = at(-STRIDE)[0];
        for (int i = 2; i <= 6; i++) {
            float c = renderedCentre(-i * STRIDE);
            float s = at(-i * STRIDE)[0];
            ok("deeper stacked centre steps left at rank " + i, c < prevCentre - 5f);
            ok("deeper stacked centre stays bounded at rank " + i, c > -430f);
            ok("deeper stacked scale never grows at rank " + i, s <= prevScale + 1e-6f);
            ok("stacked scale above floor at rank " + i, s >= StackPose.MIN_SCALE);
            prevCentre = c;
            prevScale = s;
        }
        // Mid-swipe the incoming card already sits on the stack plateau, so it does not
        // travel the whole page width before settling.
        ok("incoming card on stack plateau mid-swipe",
                renderedCentre(-STRIDE / 2f) > -170f && renderedCentre(-STRIDE / 2f) < -120f);

        // 3. Pull-in side: the next card is pulled left by the capped ~164 px so it
        //    overlaps the front card's right edge by ~134 px instead of sitting separated
        //    by the native page gap, and a readable part of it stays on screen.
        float[] right = at(STRIDE);
        near("right neighbour pull", right[1], -164.5f, 2f);
        float rightLeftEdge = renderedCentre(STRIDE) - W * right[0] / 2f;
        float overlap = W / 2f - rightLeftEdge;
        ok("right neighbour overlaps front card", overlap > 100f && overlap < 170f);
        ok("right neighbour readable on screen", VIEW / 2f - rightLeftEdge > 200f);
        near("right neighbour slight grow", right[0], 1.022f, 0.005f);
        // The pull is capped: deeper right cards keep their native separation.
        near("right pull saturates", at(2 * STRIDE)[1], right[1], 1e-6f);
        near("right centres keep stride separation",
                renderedCentre(2 * STRIDE) - renderedCentre(STRIDE), STRIDE, 1e-3f);

        // 4. direction == 0 means "no measurable order" (single card, or neighbours not
        //    laid out yet). The card must not move at all.
        for (float probe : new float[] {-900f, -240f, 0f, 240f, 900f}) {
            float[] none = StackPose.compute(W, SP, probe, 0f, 1f, 0.28f, 0.025f, VIEW);
            near("direction=0 keeps translation", none[1], 0f, 1e-6f);
            near("direction=0 keeps scale", none[0], 1f, 1e-6f);
        }

        // 5. amount == 0 is a no-op on both sides; amount scales the effect linearly.
        for (float d : new float[] {-STRIDE, STRIDE}) {
            float[] off = StackPose.compute(W, SP, d + INSET, 1f, 0f, 0.28f, 0.025f, VIEW);
            near("amount=0 scale", off[0], 1f, 1e-6f);
            near("amount=0 tx", off[1], 0f, 1e-6f);
            float[] half = StackPose.compute(W, SP, d + INSET, 1f, 0.5f, 0.28f, 0.025f, VIEW);
            near("amount=0.5 halves tx", half[1], at(d)[1] / 2f, 1e-3f);
        }

        // 6. The spacing setting drives both sides: wider spacing, wider peek/pull.
        float[] wideLeft = StackPose.compute(W, SP, -STRIDE + INSET, 1f, 1f, 0.56f, 0.025f, VIEW);
        float[] wideRight = StackPose.compute(W, SP, STRIDE + INSET, 1f, 1f, 0.56f, 0.025f, VIEW);
        ok("wider spacing pulls right card further in", wideRight[1] < right[1] - 20f);
        // Wider spacing = larger peek target, so the stacked card sits further left
        // and exposes more of itself.
        ok("wider spacing exposes more of left card",
                -STRIDE + wideLeft[1] < leftCentre - 100f);

        // 7. compute + CardSettle integration: an absorbed offset jump must not move the
        //     rendered card (residual restores the geometry input and anchors the output).
        CardSettle settle = new CardSettle();
        float naturalBefore = -2f * STRIDE + INSET;
        settle.update(naturalBefore, naturalBefore, STRIDE, false, 0L);
        float[] poseBefore = StackPose.compute(W, SP, naturalBefore + settle.positionResidual(),
                1f, 1f, 0.28f, 0.025f, VIEW);
        StackPose.applyPositionResidual(poseBefore, settle.positionResidual());
        float renderedBefore = naturalBefore + poseBefore[1];

        float naturalAfter = naturalBefore + 800f;   // jump > half a page: absorbed
        settle.update(naturalAfter, naturalAfter, STRIDE, false, 16L);
        near("jump absorbed into residual", settle.positionResidual(), -800f, 1e-3f);
        float[] poseAfter = StackPose.compute(W, SP, naturalAfter + settle.positionResidual(),
                1f, 1f, 0.28f, 0.025f, VIEW);
        StackPose.applyPositionResidual(poseAfter, settle.positionResidual());
        near("absorbed jump does not move rendered position",
                naturalAfter + poseAfter[1], renderedBefore, 1e-3f);
        near("absorbed jump does not change scale", poseAfter[0], poseBefore[0], 1e-6f);

        // 8. Unknown viewport falls back to a stride-derived estimate instead of NaN/zero.
        float[] fallback = StackPose.compute(W, SP, STRIDE + INSET, 1f, 1f, 0.28f, 0.025f, 0f);
        ok("fallback viewport still pulls in", fallback[1] < -50f && fallback[1] > -300f);

        // 9. Post-entry heal: switch the running card to a screenshot once the
        //    entry settles, once per overview session, bounded retries.
        ok("heal now when settled with running task",
                StackPose.healDecision(true, 1f, true, false, false, 0, 10)
                        == StackPose.HEAL_NOW);
        ok("heal waits while entry animating",
                StackPose.healDecision(true, 0.6f, true, false, false, 0, 10)
                        == StackPose.HEAL_RETRY);
        ok("heal gives up after retry budget",
                StackPose.healDecision(true, 0.6f, true, false, false, 10, 10)
                        == StackPose.HEAL_GIVE_UP);
        ok("heal once per session",
                StackPose.healDecision(true, 1f, true, true, false, 0, 10)
                        == StackPose.HEAL_NONE);
        ok("no heal without running task",
                StackPose.healDecision(true, 1f, false, false, false, 0, 10)
                        == StackPose.HEAL_NONE);
        ok("no heal while stack inactive",
                StackPose.healDecision(false, 1f, true, false, false, 0, 10)
                        == StackPose.HEAL_NONE);
        ok("heal never fires under the finger (scrub hold)",
                StackPose.healDecision(true, 1f, true, false, true, 0, 10)
                        == StackPose.HEAL_RETRY);
        ok("touch wait does not consume the retry budget",
                StackPose.healDecision(true, 1f, true, false, true, 10, 10)
                        == StackPose.HEAL_RETRY);
        ok("heal threshold is settled-only",
                StackPose.healDecision(true, 0.998f, true, false, false, 0, 10)
                        == StackPose.HEAL_RETRY
                        && StackPose.healDecision(true, 0.999f, true, false, false, 0, 10)
                                == StackPose.HEAL_NOW);

        System.out.printf("%n%d checks, %d failures%n", checks, failures);
        if (failures > 0) System.exit(1);
        System.out.println("PASS");
    }
}
