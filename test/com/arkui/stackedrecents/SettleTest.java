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
        // !(diff <= tol), not diff > tol: a NaN diff must fail, not slip through.
        if (!(Math.abs(got - want) <= tol)) {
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

        // 10. snap() is the reflow path (a task was dismissed and the pager re-laid out): whatever
        //     was absorbed is dropped at once and the new position becomes the baseline, so the
        //     next frame is NOT seen as another jump and nothing decays back.
        CardSettle reflow = new CardSettle();
        reflow.update(0f, 0f, PAGE, false, 0L);
        reflow.update(800f, 800f, PAGE, false, 16L);          // absorbed: residual -800
        near("jump absorbed before reflow", reflow.positionResidual(), -800f, 1e-3f);
        reflow.snap(800f);                                     // reflow: adopt 800 as baseline
        near("snap clears the residual", reflow.positionResidual(), 0f, 1e-6f);
        ok("snapped settle is idle", !reflow.isSettling());
        reflow.update(800f, 800f, PAGE, false, 32L);           // same position as the baseline
        near("no jump after snap", reflow.positionResidual(), 0f, 1e-6f);
        reflow.update(0f, 0f, PAGE, false, 48L);               // a new jump is still absorbed
        near("a fresh jump is absorbed after snap", reflow.positionResidual(), 800f, 1e-3f);
        // Snap during the hold window must also cancel the pending hold.
        reflow.snap(0f);
        reflow.update(0f, 0f, PAGE, false, 64L);
        near("snap clears the hold", reflow.positionResidual(), 0f, 1e-6f);

        System.out.printf("%n%d checks, %d failures%n", checks, failures);
        if (failures > 0) System.exit(1);
        System.out.println("PASS");
    }
}
