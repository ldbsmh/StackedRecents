/*
 * Stacked Recents for Pixel Launcher
 * SPDX-License-Identifier: Apache-2.0
 *
 * Builds a dock icon the same way the launcher builds a workspace icon: the app drawable goes
 * through BaseIconFactory.createBadgedIconBitmap() (normalises legacy / non-adaptive icons,
 * adds shadows, sizes the bitmap) and then BitmapInfo.newIcon(ctx, flags, desktopIconShape)
 * renders it with the desktop icon shape. Anything that cannot run the launcher pipeline
 * (class not found, factory failure) falls back to the plain drawable.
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

    /**
     * The dock icon for an app: the launcher's own badged bitmap renderer with the current
     * desktop icon shape. Returns {@code fallback} when the launcher pipeline is unavailable.
     */
    static Drawable shaped(Context ctx, Drawable fallback) {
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

            Object shape = DockIconShape.desktopIconShape(ctx);
            // BitmapInfo.newIcon(Context, int flags, IconShape shape) -> FastBitmapDrawable.
            // Passing the desktop IconShape is exactly what makes a workspace-style icon.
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
