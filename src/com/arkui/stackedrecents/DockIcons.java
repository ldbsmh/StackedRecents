/*
 * Stacked Recents for Pixel Launcher
 * SPDX-License-Identifier: Apache-2.0
 *
 * Builds a dock icon the same way the launcher builds a workspace icon: the app drawable goes
 * through BaseIconFactory.createBadgedIconBitmap() (normalises legacy / non-adaptive icons,
 * adds shadows, sizes the bitmap) and then BitmapInfo.newIcon(ctx, flags, desktopIconShape)
 * renders it with the desktop icon shape. When the follow-shape switch is off the adaptive
 * icon is composed into a circle (the launcher's default shape) instead: on this Android
 * version the system icon mask is the user's desktop shape, so a normal render would keep it.
 * Anything that cannot run the launcher pipeline falls back to the plain drawable.
 */
package com.arkui.stackedrecents;

import android.content.Context;
import android.graphics.drawable.Drawable;

import java.lang.reflect.Method;

import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

final class DockIcons {
    private static final String TAG = "[StackedRecents][DockIcons] ";
    private static final String L3 = "com.android.launcher3.";

    /** Launcher classloader captured at install: launcher3 classes are only reachable via it. */
    private static volatile ClassLoader sLoader;

    private DockIcons() {}

    static void install(ClassLoader cl) {
        sLoader = cl;
    }

    /** Calls BitmapInfo.newIcon(ctx, flags=0, shape) and returns the drawable, or fallback. */
    private static Drawable newIcon(Object bitmapInfo, Context ctx, Object shape,
            Drawable fallback) {
        try {
            Method newIcon = null;
            for (Method m : bitmapInfo.getClass().getMethods()) {
                if ("newIcon".equals(m.getName()) && m.getParameterCount() == 3) {
                    newIcon = m;
                    break;
                }
            }
            if (newIcon == null) return fallback;
            Object result = newIcon.invoke(bitmapInfo, ctx, 0, shape);
            return result instanceof Drawable ? (Drawable) result : fallback;
        } catch (Throwable t) {
            return fallback;
        }
    }

    /**
     * Renders an adaptive app icon into a bitmap clipped to a circle (the launcher default),
     * composing its background and foreground layers the same way AdaptiveIconDrawable does
     * (both layers are 1 + 2*extraInsetFraction larger than the icon and centred).
     * Used when "follow desktop shape" is off: on this Android version the system icon mask
     * is the desktop icon shape, so a normally rendered icon would keep the desktop shape.
     * Returns a BitmapDrawable, or null for non-adaptive drawables.
     */
    private static Drawable circleMasked(Context ctx, Drawable drawable, int size) {
        try {
            android.graphics.drawable.Drawable circleSource = drawable;
            if (!(circleSource instanceof android.graphics.drawable.AdaptiveIconDrawable)) {
                // Legacy (non-adaptive) icon, e.g. QQ's white-square PNG: wrap it into an
                // AdaptiveIconDrawable the way the launcher does (white background + icon
                // foreground); the circle compose below then cuts the white square to a circle.
                ClassLoader cl = sLoader != null ? sLoader : ctx.getClassLoader();
                Class<?> factory = XposedHelpers.findClass(L3 + "icons.BaseIconFactory", cl);
                Class<?> optionsClass = XposedHelpers.findClass(
                        L3 + "icons.BaseIconFactory$IconOptions", cl);
                Object options = optionsClass.newInstance();
                java.lang.reflect.Method wrap = null;
                for (java.lang.reflect.Method m : factory.getMethods()) {
                    if ("wrapToAdaptiveIcon".equals(m.getName()) && m.getParameterCount() == 2) {
                        wrap = m;
                        break;
                    }
                }
                if (wrap == null) return null;
                Object wrapped = wrap.invoke(null, circleSource, options);
                if (!(wrapped instanceof android.graphics.drawable.AdaptiveIconDrawable)) return null;
                circleSource = (android.graphics.drawable.Drawable) wrapped;
            }
            android.graphics.drawable.AdaptiveIconDrawable ai =
                    (android.graphics.drawable.AdaptiveIconDrawable) circleSource;
            android.graphics.drawable.Drawable fg = ai.getForeground();
            android.graphics.drawable.Drawable bg = ai.getBackground();
            if (fg == null && bg == null) return null;
            float frac = android.graphics.drawable.AdaptiveIconDrawable.getExtraInsetFraction();
            int layerSize = Math.round(size * (1 + 2 * frac));
            int offset = (layerSize - size) / 2;
            android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(
                    size, size, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas canvas = new android.graphics.Canvas(bitmap);
            android.graphics.Path circle = new android.graphics.Path();
            circle.addCircle(size / 2f, size / 2f, size / 2f,
                    android.graphics.Path.Direction.CW);
            canvas.clipPath(circle);
            canvas.translate(-offset, -offset);
            if (bg != null) {
                bg.setBounds(0, 0, layerSize, layerSize);
                bg.draw(canvas);
            }
            if (fg != null) {
                fg.setBounds(0, 0, layerSize, layerSize);
                fg.draw(canvas);
            }
            return new android.graphics.drawable.BitmapDrawable(ctx.getResources(), bitmap);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "circleMasked FAILED " + t);
            return null;
        }
    }

    /** Width of the BitmapInfo's icon bitmap (the size its IconShape was built for). */
    private static int iconSize(Object bitmapInfo, Context ctx) {
        try {
            Object icon = XposedHelpers.getObjectField(bitmapInfo, "icon");
            if (icon instanceof android.graphics.Bitmap) {
                int w = ((android.graphics.Bitmap) icon).getWidth();
                if (w > 0) return w;
            }
        } catch (Throwable ignored) {
        }
        return Math.round(48 * ctx.getResources().getDisplayMetrics().density);
    }

    /**
     * The dock icon for an app: the launcher's own badged bitmap renderer, drawn with the
     * desktop icon shape when {@code followShape} is true, or with the launcher's default shape
     * (system mask, a circle) when it is false. Returns {@code fallback} when the launcher
     * pipeline is unavailable.
     */
    static Drawable render(Context ctx, Drawable fallback, boolean followShape) {
        if (ctx == null || fallback == null) return fallback;
        Object icons = null;
        try {
            ClassLoader cl = sLoader != null ? sLoader : ctx.getClassLoader();
            // LauncherComponentProvider.get(ctx).getIconPool().obtain()
            Class<?> provider = XposedHelpers.findClass(L3 + "dagger.LauncherComponentProvider", cl);
            Object component = provider.getMethod("get", Context.class).invoke(null, ctx);
            Object pool = component.getClass().getMethod("getIconPool").invoke(component);
            icons = pool.getClass().getMethod("obtain").invoke(pool);
            if (icons == null) return fallback;

            Class<?> optionsClass = XposedHelpers.findClass(
                    L3 + "icons.BaseIconFactory$IconOptions", cl);
            Object options = optionsClass.newInstance();
            XposedHelpers.callMethod(options, "setBitmapGenerationMode", 0);
            XposedHelpers.setObjectField(options, "drawFullBleed", Boolean.FALSE);

            // BaseIconFactory.createBadgedIconBitmap(Drawable, IconOptions) -> BitmapInfo
            Method create = null;
            for (Method m : icons.getClass().getMethods()) {
                if ("createBadgedIconBitmap".equals(m.getName()) && m.getParameterCount() == 2
                        && m.getParameterTypes()[0] == Drawable.class
                        && m.getParameterTypes()[1] == optionsClass) {
                    create = m;
                    break;
                }
            }
            if (create == null) return fallback;
            Object bitmapInfo = create.invoke(icons, fallback, options);
            if (bitmapInfo == null) return fallback;

            // Icon bitmap size: the launcher's own IconShape is "sized" to this bitmap, so the
            // built circle must use the same size.
            int size = iconSize(bitmapInfo, ctx);
            if (followShape) {
                // Desktop shape on: the launcher renders the icon with the desktop IconShape.
                Object shape = DockIconShape.desktopIconShape(ctx);
                return newIcon(bitmapInfo, ctx, shape, fallback);
            }
            // Follow-shape off: the launcher's default is a circle. On this Android version the
            // system icon mask is the user's desktop shape, so a plain render keeps it; compose
            // the icon into a circle-clipped bitmap instead (both adaptive and legacy icons).
            Drawable circleDrawable = circleMasked(ctx, fallback, size);
            return circleDrawable != null ? circleDrawable : fallback;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "SHAPED_ICON_FAILED " + t);
            return fallback;
        } finally {
            if (icons != null) {
                try {
                    icons.getClass().getMethod("recycle").invoke(icons);
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
