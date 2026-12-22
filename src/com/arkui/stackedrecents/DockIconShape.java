/*
 * Stacked Recents for Pixel Launcher
 * SPDX-License-Identifier: Apache-2.0
 *
 * Desktop icon shape for the overview dock.
 *
 * The launcher resolves the user's "icon shape" in ThemeManager.parseIconState(): IconState
 * carries iconMask (the SVG path of the chosen shape - from ShapesProvider for the presets, or
 * config_icon_mask) and iconShape (a ShapeDelegate built from that path). ThemeManager keeps
 * the built (icons.IconShape) used by every workspace icon in iconShapeData.value.
 *
 * The dock reuses the launcher's own icon pipeline: LauncherIcons.createBadgedIconBitmap()
 * turns an app drawable into a BitmapInfo (normalising legacy / non-adaptive icons the same
 * way the workspace does), then BitmapInfo.newIcon(ctx, flags, desktopIconShape) renders it
 * with the desktop shape. So a shape change is visible in the dock as well - and icons that
 * are not adaptive (like QQ's legacy PNG) are handled by the launcher, not re-implemented here.
 *
 * This class only observes parseIconState (never calls the launcher from inside its hook) and
 * hands out the current desktop IconShape.
 */
package com.arkui.stackedrecents;

import android.content.Context;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

final class DockIconShape {
    private static final String TAG = "[StackedRecents][DockIconShape] ";
    private static final String L3 = "com.android.launcher3.";

    /** Notified (on the main thread) when the desktop shape changed. */
    private static volatile Runnable sOnChange;

    /** ThemeManager instance captured from the parseIconState hook. */
    private static volatile Object sThemeManager;

    /** Launcher classloader captured at install. */
    private static volatile ClassLoader sLoader;

    private DockIconShape() {}

    static void install(ClassLoader cl) {
        sLoader = cl;
        try {
            Class<?> themeManager = XposedHelpers.findClass(L3 + "graphics.ThemeManager", cl);
            Class<?> iconState = XposedHelpers.findClass(
                    L3 + "graphics.ThemeManager$IconState", cl);
            Method parse = null;
            for (Method m : themeManager.getDeclaredMethods()) {
                if (!"parseIconState".equals(m.getName()) || m.getParameterCount() != 1) continue;
                if (!m.getParameterTypes()[0].isAssignableFrom(iconState)) continue;
                parse = m;
                break;
            }
            if (parse == null) {
                XposedBridge.log(TAG + "INSTALL_NO_METHOD");
                return;
            }
            parse.setAccessible(true);
            XposedBridge.hookMethod(parse, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        sThemeManager = param.thisObject;
                        Runnable onChange = sOnChange;
                        if (onChange != null) {
                            android.os.Handler main = new android.os.Handler(
                                    android.os.Looper.getMainLooper());
                            main.post(onChange);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            XposedBridge.log(TAG + "INSTALL_OK");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "INSTALL_FAILED " + t);
        }
    }

    static void setOnChange(Runnable listener) {
        sOnChange = listener;
    }

    /**
     * A circular IconShape (the launcher's default shape, ShapeDelegate$Circle), built for an
     * icon bitmap of {@code size} px via GraphicsUtils.generateIconShape(size, path) - the same
     * call the launcher uses for every icon shape. Used when "follow desktop shape" is off.
     */
    static Object defaultCircleShape(Context ctx, int size) {
        if (size <= 0) return null;
        try {
            ClassLoader cl = sLoader != null ? sLoader : ctx.getClassLoader();
            Class<?> circleClass = XposedHelpers.findClass(
                    L3 + "graphics.ShapeDelegate$Circle", cl);
            Object circle = circleClass.getConstructor().newInstance();
            java.lang.reflect.Method addToPath = null;
            for (java.lang.reflect.Method m : circleClass.getDeclaredMethods()) {
                if ("addToPath".equals(m.getName()) && m.getParameterCount() == 4
                        && m.getParameterTypes()[3] == android.graphics.Path.class) {
                    addToPath = m;
                    addToPath.setAccessible(true);
                    break;
                }
            }
            if (addToPath == null) {
                return null;
            }
            android.graphics.Path outline = new android.graphics.Path();
            addToPath.invoke(circle, 0f, 0f, size / 2f, outline);
            Class<?> utils = XposedHelpers.findClass(L3 + "icons.GraphicsUtils", cl);
            for (java.lang.reflect.Method m : utils.getDeclaredMethods()) {
                if ("generateIconShape".equals(m.getName()) && m.getParameterCount() == 2
                        && m.getParameterTypes()[0] == int.class) {
                    m.setAccessible(true);
                    return m.invoke(null, size, outline);
                }
            }
            return null;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "defaultCircleShape FAILED " + t);
            return null;
        }
    }

    /**
     * The IconShape the workspace icons use right now (ThemeManager.iconShapeData.value), or
     * null when it cannot be read - callers then fall back to the system default shape.
     */
    static Object desktopIconShape(Context ctx) {
        try {
            Object tm = sThemeManager;
            if (tm == null && ctx != null) {
                Class<?> tc = XposedHelpers.findClass(L3 + "graphics.ThemeManager",
                        DockIconShape.class.getClassLoader());
                Field instance = tc.getField("INSTANCE");
                Object dagger = instance.get(null);
                Method get = dagger.getClass().getMethod("get", Context.class);
                tm = get.invoke(dagger, ctx);
                sThemeManager = tm;
            }
            if (tm == null) return null;
            Field data = tm.getClass().getDeclaredField("iconShapeData");
            data.setAccessible(true);
            Object ref = data.get(tm);
            if (ref == null) return null;
            Field value = ref.getClass().getDeclaredField("value");
            value.setAccessible(true);
            return value.get(ref);
        } catch (Throwable t) {
            return null;
        }
    }
}
