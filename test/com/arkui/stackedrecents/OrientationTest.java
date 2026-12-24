/*
 * Tests for primary-axis resolution and coordinate projection.
 * SPDX-License-Identifier: Apache-2.0
 *
 * Portrait uses the X axis; landscape and seascape use Y. Unknown handlers must resolve to null
 * and fall back to the stock carousel.
 */
package com.arkui.stackedrecents;

public final class OrientationTest {
    private static int checks;
    private static int failures;

    private static void ok(String name, boolean condition) {
        checks++;
        if (!condition) {
            failures++;
            System.out.println("FAIL " + name);
        }
    }

    private static void near(String name, float actual, float expected) {
        checks++;
        // !(diff <= tol), not diff > tol: a NaN diff must fail, not slip through.
        if (!(Math.abs(actual - expected) <= 1e-5f)) {
            failures++;
            System.out.printf("FAIL %s: got %.5f expected %.5f%n", name, actual, expected);
        }
    }

    public static void main(String[] args) {
        StackOrientation portrait = StackOrientation.fromHandlerClassName(
                "com.android.quickstep.orientation.PortraitPagedViewHandler");

        ok("portrait handler resolves", portrait != null);
        StackOrientation landscape = StackOrientation.fromHandlerClassName(
                "com.android.quickstep.orientation.LandscapePagedViewHandler");
        StackOrientation seascape = StackOrientation.fromHandlerClassName(
                "com.android.quickstep.orientation.SeascapePagedViewHandler");
        ok("landscape handler resolves", landscape != null);
        ok("seascape handler resolves", seascape != null);
        ok("landscape uses the vertical axis", landscape.axis() == StackOrientation.AXIS_Y);
        ok("seascape uses the vertical axis", seascape.axis() == StackOrientation.AXIS_Y);
        near("seascape measures height", seascape.primarySize(900f, 420f), 420f);
        near("seascape uses scrollY", seascape.primaryScroll(100f, 200f), 200f);
        near("landscape measures height", landscape.primarySize(900f, 420f), 420f);
        near("landscape uses scrollY", landscape.primaryScroll(100f, 200f), 200f);
        near("landscape start is top", landscape.primaryStart(12f, 34f), 34f);
        near("landscape translation goes to Y", landscape.primaryTranslationY(55f), 55f);
        near("landscape translation does not touch X", landscape.primaryTranslationX(55f), 0f);
        ok("unknown handler fails closed", StackOrientation.fromHandlerClassName(
                "com.example.UnknownOrientationHandler") == null);
        ok("null handler fails closed", StackOrientation.fromHandlerClassName(null) == null);

        ok("portrait uses X", portrait.axis() == StackOrientation.AXIS_X);
        ok("portrait is horizontal axis", portrait.isHorizontalAxis());

        near("portrait primary size is width", portrait.primarySize(900f, 420f), 900f);
        near("portrait primary start is left", portrait.primaryStart(12f, 34f), 12f);
        near("portrait primary scroll is scrollX", portrait.primaryScroll(100f, 200f), 100f);
        near("portrait translation goes to X", portrait.primaryTranslationX(55f), 55f);
        near("portrait translation does not touch Y", portrait.primaryTranslationY(55f), 0f);

        near("portrait LTR direction", portrait.direction(false), 1f);
        near("portrait RTL direction", portrait.direction(true), -1f);

        near("LTR next page scrolls forward", StackOrientation.directionFromPageScroll(
                100, 500, true, 1f), 1f);
        near("RTL next page scrolls backward", StackOrientation.directionFromPageScroll(
                500, 100, true, 1f), -1f);
        near("last page derives direction from previous page",
                StackOrientation.directionFromPageScroll(500, 100, false, 1f), 1f);
        near("zero delta uses handler fallback", StackOrientation.directionFromPageScroll(
                100, 100, true, -1f), -1f);

        ok("portrait matches portrait config", portrait.matchesConfiguration(1));
        ok("portrait rejects landscape config", !portrait.matchesConfiguration(2));
        ok("landscape matches landscape config", landscape.matchesConfiguration(2));
        ok("landscape rejects portrait config", !landscape.matchesConfiguration(1));

        // The pose maths is axis-agnostic; a portrait card and a shorter card must normalize the
        // same way, which is what lets the same formula serve any primary size.
        float[] wide = StackPose.compute(900f, 0, 900f, 1f, 1f, 0.28f, 0.025f, 900f * 1.27f);
        float[] narrow = StackPose.compute(420f, 0, 420f, 1f, 1f, 0.28f, 0.025f, 420f * 1.27f);
        near("size-independent scale", narrow[0], wide[0]);
        near("size-independent normalized translation", narrow[1] / 420f, wide[1] / 900f);
        near("size-independent alpha", narrow[2], wide[2]);

        System.out.printf("%n%d checks, %d failures%n", checks, failures);
        if (failures > 0) System.exit(1);
        System.out.println("PASS");
    }
}
