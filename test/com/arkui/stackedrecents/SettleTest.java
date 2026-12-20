/*
 * Tests for the jump absorber.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.arkui.stackedrecents;

public final class SettleTest {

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
        if (Math.abs(got - want) > tol) {
            failures++;
            System.out.printf("FAIL %s: got %.4f want %.4f%n", what, got, want);
        }
    }

    public static void main(String[] args) {
        final float PAGE = 1000f;
        final float THRESHOLD = PAGE * CardSettle.JUMP_FRACTION;   // 500

        // 1. A sudden jump must not move the rendered position at all.
        CardSettle s = new CardSettle();
        s.update(0f, 0f, PAGE, false, 0L);
        s.update(800f, 800f, PAGE, false, 16L);          // jump of 800 > 500
        near("jump is fully absorbed", s.positionResidual(), -800f, 1e-3f);
        near("same signal is not compensated twice", s.distanceResidual(), 0f, 1e-6f);

        // 2. Small motion must pass through untouched.
        CardSettle small = new CardSettle();
        small.update(0f, 0f, PAGE, false, 0L);
        small.update(200f, 200f, PAGE, false, 16L);      // 200 < 500
        near("small motion is not absorbed", small.positionResidual(), 0f, 1e-6f);

        // 3. While flinging, real motion must never be absorbed.
        CardSettle fling = new CardSettle();
        fling.update(0f, 0f, PAGE, true, 0L);
        fling.update(900f, 900f, PAGE, true, 16L);
        near("fling is not absorbed", fling.positionResidual(), 0f, 1e-6f);

        // 3b. While the finger is dragging the pager the scroller is idle, so the caller passes
        //     "real motion" (flinging=true) too. A fast drag frame (more than half a page) must
        //     pass through untouched - absorbing it produced the rightward bounce while swiping
        //     towards the last card, as the residual then decayed back.
        CardSettle drag = new CardSettle();
        drag.update(1000f, 1000f, PAGE, false, 0L);      // resting, finger not down
        drag.update(400f, 400f, PAGE, true, 16L);        // 600 px drag frame (> 500 threshold)
        near("drag frame is not absorbed", drag.positionResidual(), 0f, 1e-6f);
        drag.update(-200f, -200f, PAGE, true, 32L);      // next drag frame, another 600 px
        near("second drag frame is not absorbed", drag.positionResidual(), 0f, 1e-6f);

        // 4. After the hold window the residual decays back to zero.
        CardSettle decay = new CardSettle();
        decay.update(0f, 0f, PAGE, false, 0L);
        decay.update(800f, 800f, PAGE, false, 16L);
        // Past hold (16 + 80 = 96) plus several time constants.
        decay.update(800f, 800f, PAGE, false, 96L + 800L);
        near("residual decays away", decay.positionResidual(), 0f, 1e-3f);

        // 5. A jump back and forth must not accumulate a runaway residual.
        CardSettle flip = new CardSettle();
        flip.update(0f, 0f, PAGE, false, 0L);
        flip.update(800f, 800f, PAGE, false, 16L);       // jump right
        flip.update(0f, 0f, PAGE, false, 32L);           // jump back within hold
        // Both jumps are absorbed; net residual should cancel out.
        near("flip-flop cancels", flip.positionResidual(), 0f, 1e-3f);

        // 6. Small jitter (sub-threshold) must pass through untouched, so real motion is smooth.
        CardSettle jitter = new CardSettle();
        jitter.update(3000f, 3000f, PAGE, false, 0L);
        float rendered1 = 3000f + jitter.positionResidual();
        jitter.update(3050f, 3050f, PAGE, false, 16L);
        float rendered2 = 3050f + jitter.positionResidual();
        near("sub-threshold jitter passes through", rendered2 - rendered1, 50f, 1e-3f);

        // 7. The real blinking case: the layout value oscillates by MORE than half a page, which
        //    is what made the 4th card flip between two poses. The rendered position must stay
        //    inside the hold window instead of following the oscillation.
        CardSettle blink = new CardSettle();
        blink.update(3000f, 3000f, PAGE, false, 0L);
        float base = 3000f + blink.positionResidual();
        boolean stayed = true;
        for (int i = 1; i <= 6; i++) {
            // Alternate by 700 px, well above the 500 px threshold, every 16 ms.
            float pos = (i % 2 == 0) ? 3000f : 3700f;
            blink.update(pos, pos, PAGE, false, i * 16L);
            float rendered = pos + blink.positionResidual();
            if (Math.abs(rendered - base) > 1e-3f) stayed = false;
        }
        ok("boundary oscillation does not move the card", stayed);

        // 8. reset() clears everything.
        CardSettle r = new CardSettle();
        r.update(0f, 0f, PAGE, false, 0L);
        r.update(800f, 800f, PAGE, false, 16L);
        r.reset();
        near("reset clears position", r.positionResidual(), 0f, 1e-6f);
        near("reset clears distance", r.distanceResidual(), 0f, 1e-6f);

        // 9. update() reports whether another frame is still needed.
        CardSettle busy = new CardSettle();
        busy.update(0f, 0f, PAGE, false, 0L);
        ok("idle is not busy", !busy.update(0f, 0f, PAGE, false, 16L));
        ok("after a jump it is busy", busy.update(800f, 800f, PAGE, false, 32L));

        System.out.printf("%n%d checks, %d failures%n", checks, failures);
        if (failures > 0) System.exit(1);
        System.out.println("PASS");
    }
}
