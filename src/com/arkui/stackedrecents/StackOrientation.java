/*
 * Stacked Recents for Pixel Launcher
 * SPDX-License-Identifier: Apache-2.0
 *
 * Small, dependency-free description of the primary axis used by Launcher recents.
 * The concrete handler name is used deliberately: unknown handlers fail closed instead of
 * silently being treated as portrait.
 */
package com.arkui.stackedrecents;

public final class StackOrientation {

    public static final int AXIS_X = 0;
    public static final int AXIS_Y = 1;

    // Android Configuration constants; kept numeric so this geometry class stays JVM-testable.
    public static final int CONFIG_ORIENTATION_PORTRAIT = 1;
    public static final int CONFIG_ORIENTATION_LANDSCAPE = 2;

    private final int axis;
    private final String handlerName;

    private StackOrientation(int axis, String handlerName) {
        this.axis = axis;
        this.handlerName = handlerName;
    }

    /**
     * Resolve only handler families verified in the target Pixel Launcher APK.
     * Portrait uses X; landscape and seascape use Y.
     */
    public static StackOrientation fromHandlerClassName(String className) {
        if (className == null) return null;
        final String simple = className.substring(className.lastIndexOf('.') + 1);
        if ("PortraitPagedViewHandler".equals(simple)) {
            return new StackOrientation(AXIS_X, simple);
        }
        if ("LandscapePagedViewHandler".equals(simple)
                || "SeascapePagedViewHandler".equals(simple)) {
            return new StackOrientation(AXIS_Y, simple);
        }
        return null;
    }

    public int axis() {
        return axis;
    }

    public boolean isHorizontalAxis() {
        return axis == AXIS_X;
    }

    public boolean isVerticalAxis() {
        return axis == AXIS_Y;
    }

    public String handlerName() {
        return handlerName;
    }

    public float primarySize(float width, float height) {
        return axis == AXIS_X ? width : height;
    }

    public float primaryStart(float left, float top) {
        return axis == AXIS_X ? left : top;
    }

    public float primaryScroll(float scrollX, float scrollY) {
        return axis == AXIS_X ? scrollX : scrollY;
    }

    public float primaryTranslationX(float primaryTranslation) {
        return axis == AXIS_X ? primaryTranslation : 0f;
    }

    public float primaryTranslationY(float primaryTranslation) {
        return axis == AXIS_Y ? primaryTranslation : 0f;
    }

    /**
     * Direction in the pager's primary coordinate space.
     *
     * Portrait pages are laid out horizontally and PagedView mirrors their order for RTL.
     * Landscape and seascape pages are laid out vertically: the supplied Pixel Launcher APK
     * uses getTop()/getScrollY() and the primary value is the Y component in both handlers.
     * Seascape reverses the vertical dismiss gesture, not the page-index/scroll coordinate order;
     * therefore it must not invert the stack direction.
     */
    public float direction(boolean isRtl) {
        return axis == AXIS_X && isRtl ? -1f : 1f;
    }

    /**
     * Resolve page-index progression from adjacent PagedView scroll positions.
     */
    public static float directionFromPageScroll(int currentPageScroll, int adjacentPageScroll,
            boolean adjacentIsNextPage, float fallbackDirection) {
        int delta = adjacentIsNextPage
                ? adjacentPageScroll - currentPageScroll
                : currentPageScroll - adjacentPageScroll;
        if (delta > 0) return 1f;
        if (delta < 0) return -1f;
        return fallbackDirection < 0f ? -1f : 1f;
    }

    /** Check that the resolved handler agrees with the current Configuration orientation. */
    public boolean matchesConfiguration(int configurationOrientation) {
        if (axis == AXIS_X) {
            return configurationOrientation == CONFIG_ORIENTATION_PORTRAIT;
        }
        return configurationOrientation == CONFIG_ORIENTATION_LANDSCAPE;
    }

    @Override public String toString() {
        return handlerName + "(axis=" + (axis == AXIS_X ? "X" : "Y") + ")";
    }
}
