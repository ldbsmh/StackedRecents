/*
 * Stacked Recents for Pixel Launcher
 * SPDX-License-Identifier: Apache-2.0
 *
 * Launch-origin alignment.
 *
 * The stacked layout moves the TaskView, but a launch animates a *real window* whose pose comes
 * from TaskViewSimulator, not from the view. Without this hook the window starts from the
 * unstacked card position and visibly jumps at the beginning of the animation.
 *
 * The simulator rebuilds mMatrix from scratch on every apply() and hands it to the surface in
 * onBuildTargetParams(). Hooking that method's before-pass lets us post-multiply the card's stack
 * pose onto the matrix that is about to be submitted. Because apply() resets mMatrix each frame,
 * the transform is applied exactly once per frame and never accumulates.
 */
package com.arkui.stackedrecents;

import android.graphics.Matrix;
import android.graphics.Rect;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

final class LaunchAlign {
    private static final String TAG = "[StackedRecents] ";

    /**
     * TaskView pose, published by StackGeometry so the simulator can read it.
     *
     * A ConcurrentHashMap, not a WeakHashMap: the keys are Integer task ids, and a weak
     * reference to a boxed Integer is collected immediately (nothing else holds it), which
     * would silently drop every entry. Entries are removed explicitly when a card stops being
     * stacked. Concurrent because publish/clear/retainAll run on the update() path while
     * applyPose() runs in the simulator's callback, and those are not guaranteed to be the
     * same thread; a plain HashMap could corrupt or spin under concurrent access.
     *
     * Null semantics: ConcurrentHashMap rejects null keys and values. That is safe here -
     * keys are boxed primitive task ids and values are freshly allocated pose arrays, so
     * neither is ever null, and get() returning null still means "no pose published".
     */
    private static final Map<Integer, float[]> BY_TASK_ID = new ConcurrentHashMap<>();

    private static Class<?> sSimulatorClass;
    private static Field fMatrix;
    private static Field fTaskRect;
    private static Field fCarouselTaskSize;
    private static Field sTargetTaskIdField;

    private LaunchAlign() {}

    /** Called by StackGeometry for every task that currently carries a stack pose. */
    static void publish(int taskId, float scale, float primaryTranslation, int axis) {
        BY_TASK_ID.put(taskId, new float[] {scale, primaryTranslation, axis});
    }

    static void clear(int taskId) {
        BY_TASK_ID.remove(taskId);
    }

    /**
     * Drop entries whose task no longer has a card.
     *
     * clearPose() covers the normal path (a card leaving the stack), but a task can also vanish
     * with its TaskView recycled, which never reaches that call. This sweep keeps the map bounded.
     */
    static void retainAll(java.util.Set<Integer> liveTaskIds) {
        BY_TASK_ID.keySet().retainAll(liveTaskIds);
    }

    static void install(ClassLoader cl) throws Throwable {
        sSimulatorClass = XposedHelpers.findClass(
                "com.android.quickstep.util.TaskViewSimulator", cl);

        fMatrix = XposedHelpers.findField(sSimulatorClass, "mMatrix");
        fTaskRect = XposedHelpers.findField(sSimulatorClass, "mTaskRect");
        fCarouselTaskSize = XposedHelpers.findFieldIfExists(sSimulatorClass, "mCarouselTaskSize");

        // RemoteAnimationTarget is a hidden framework class, so resolve it by name instead of
        // referencing it at compile time.
        Class<?> targetClass = XposedHelpers.findClass(
                "android.view.RemoteAnimationTarget", cl);
        sTargetTaskIdField = XposedHelpers.findField(targetClass, "taskId");

        HookTransactions.findAndHookMethod(sSimulatorClass, "onBuildTargetParams",
                XposedHelpers.findClass(
                        "com.android.quickstep.util.SurfaceTransaction$SurfaceProperties", cl),
                targetClass,
                XposedHelpers.findClass("com.android.quickstep.util.TransformParams", cl),
                new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        try {
                            applyPose(p);
                        } catch (Throwable t) {
                        }
                    }
                });

    }

    private static void applyPose(XC_MethodHook.MethodHookParam p) throws Throwable {
        Object target = p.args[1];
        if (target == null) return;

        int taskId = sTargetTaskIdField.getInt(target);
        float[] pose = BY_TASK_ID.get(taskId);
        if (pose == null) return;

        float scale = pose[0];
        float primaryTranslation = pose[1];
        int axis = (int) pose[2];
        // Nothing to do for an unstacked card.
        if (scale == 1f && primaryTranslation == 0f) return;

        Matrix matrix = (Matrix) fMatrix.get(p.thisObject);
        if (matrix == null) return;

        // Scale about the card's own centre, matching how TaskView applies its transform.
        Rect bounds = pickBounds(p.thisObject);
        if (bounds == null || bounds.width() <= 0 || bounds.height() <= 0) return;

        matrix.postScale(scale, scale, bounds.exactCenterX(), bounds.exactCenterY());
        if (axis == StackOrientation.AXIS_X) {
            matrix.postTranslate(primaryTranslation, 0f);
        } else if (axis == StackOrientation.AXIS_Y) {
            matrix.postTranslate(0f, primaryTranslation);
        }
    }

    /** The simulator scales around mCarouselTaskSize when it is populated, else mTaskRect. */
    private static Rect pickBounds(Object simulator) throws Throwable {
        if (fCarouselTaskSize != null) {
            Object v = fCarouselTaskSize.get(simulator);
            if (v instanceof Rect) {
                Rect r = (Rect) v;
                if (!r.isEmpty()) return r;
            }
        }
        Object v = fTaskRect.get(simulator);
        return v instanceof Rect ? (Rect) v : null;
    }
}
