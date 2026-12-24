/*
 * Stacked Recents for Pixel Launcher
 * SPDX-License-Identifier: Apache-2.0
 *
 * Multi-task (overview) app dock: a translucent pill shown at the bottom of the overview screen
 * with a fixed set of app icons. It is hosted by NexusOverviewActionsView - the same container
 * the stock "最近任务 / 截屏 / 选择" row lives in - so it is part of the overview window and
 * disappears with it when the user goes home. It is NOT shown on the home screen.
 *
 * Geometry follows the host view's own vertical margin: when the stock action row is on screen
 * the dock sits just above it; when that row is hidden the dock is bottom anchored above the
 * navigation inset. Both cases are re-checked every pre-draw pass with a margin hysteresis so
 * scrolling the task stack cannot make the whole overview flicker.
 *
 * Settings.System keys (readable without permission):
 *   launcher_stack_dock         master switch, default 1
 *   launcher_stack_dock_apps    comma separated package list; empty = built-in default set
 */
package com.arkui.stackedrecents;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

final class RecentsDock {
    private static final String TAG = "[StackedRecents][RecentsDock] ";
    private static final String FIELD_DOCK = "srRecentsDockView";
    private static final String FIELD_DETACH_LISTENER = "srRecentsDockDetachListener";
    private static final String FIELD_ALPHA_LISTENER = "srRecentsDockAlphaListener";
    private static final String FIELD_POSITION_PENDING = "srRecentsDockPositionPending";
    private static final String ACTIONS_ID = "overview_actions_view";

    private static final WeakHashMap<View, WeakReference<View>> ACTIONS_BY_RECENTS =
            new WeakHashMap<>();
    /** Reverse of ACTIONS_BY_RECENTS: actions view -> the RecentsView that drives it. */
    private static final WeakHashMap<View, WeakReference<View>> RECENTS_BY_ACTIONS =
            new WeakHashMap<>();
    private static final WeakHashMap<View, Long> LAST_COUNT_CHECK = new WeakHashMap<>();
    /**
     * Last bottom margin applied per dock. The pre-draw hook reads the launcher's margin every
     * frame; only a change larger than this threshold is applied during a pre-draw pass.
     */
    private static final WeakHashMap<View, Integer> APPLIED_MARGIN = new WeakHashMap<>();
    private static final int MARGIN_HYSTERESIS_PX = 4;
    private static final WeakHashMap<View, Boolean> APPLIED_ROW_VISIBLE = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> PENDING_ROW_VISIBLE = new WeakHashMap<>();
    private static final long COUNT_CHECK_INTERVAL_MS = 150L;
    private static final long PREF_READ_INTERVAL_MS = 250L;
    /** PackageManager icon/label/launch-intent resolution runs here, never on the main thread. */
    private static final java.util.concurrent.Executor ICON_EXECUTOR =
            StaleCache.newDaemonExecutor("stacked-recents-dock-icons");
    private static volatile Method sGetTaskViewCount;
    private static volatile int sActionsViewId;
    private static volatile boolean sActionsViewIdResolved;
    private static final WeakHashMap<Class<?>, Boolean> LOGGED_ATTACH_FAILURES = new WeakHashMap<>();

    private static final String SETTING_DOCK = "launcher_stack_dock";
    private static final String SETTING_APPS = "launcher_stack_dock_apps";
    /** Default dock row: phone, messages, camera, clock, chrome, in that order. */
    private static final String[] DEFAULT_PACKAGES = {
            "com.google.android.dialer",
            "com.google.android.apps.messaging",
            "com.google.android.GoogleCamera",
            "com.android.camera",
            "com.google.android.deskclock",
            "com.android.chrome",
    };
    /**
     * The native phone-taskbar capsule look, which is what PixelLauncherTools shows when its
     * taskbar background is on (TaskbarBackgroundRenderer): a translucent Material surface with
     * fully rounded ends, no outline, and the app icons sitting directly on it. Colors follow the
     * launcher's surface tokens so light and dark wallpapers both read correctly.
     */
    private static final class Style {
        final int surface;
        final float radiusDp;

        Style(boolean dark) {
            // 70% white glass over the dimmed task cards in light mode; dark frosted glass in dark.
            surface = dark ? 0xB326262B : 0xB8FFFFFF;
            radiusDp = 28f;                    // == half of the 56dp pill height -> capsule
        }
    }

    private static final float PRESS_SCALE = 0.88f;
    private static final int SIDE_MARGIN_DP = 12;
    private static final int BOTTOM_GAP_DP = 10;

    private static final java.util.Set<DockView> DOCK_VIEWS =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<DockView, Boolean>());
    private static volatile boolean sDockEnabled = true;
    private static volatile boolean sFollowIconShape = true;
    private static volatile String sAppsRaw = "";
    private static long sLastPrefRead;

    private RecentsDock() {}

    /** Called independently from RecentsExtras so Dock failures cannot affect other extras. */
    static void install(ClassLoader cl) {
        try {
            Class<?> recents = XposedHelpers.findClass(
                    "com.android.quickstep.views.RecentsView", cl);
            try {
                sGetTaskViewCount = recents.getMethod("getTaskViewCount");
            } catch (Throwable ignored) {
                sGetTaskViewCount = null;
            }
            hookActionsPositionAndInsets(cl);
            hookRecentsVisibility(recents);
            try {
                DockIcons.install(cl);
                DockIconShape.install(cl);
                DockIconShape.setOnChange(new Runnable() {
                    @Override public void run() { invalidateIconShape(); }
                });
            } catch (Throwable ignored) {
            }
            XposedBridge.log(TAG + "INSTALL_OK taskCountMethod="
                    + (sGetTaskViewCount != null));
        } catch (Throwable t) {
            XposedBridge.log(TAG + "INSTALL_DEGRADED " + t);
        }
    }

    private static void hookActionsPositionAndInsets(ClassLoader cl) {
        try {
            Class<?> nexus = XposedHelpers.findClass(
                    "com.google.android.apps.nexuslauncher.overview.NexusOverviewActionsView", cl);
            HookTransactions.Transaction transaction =
                    HookTransactions.begin("RECENTS_DOCK_POSITION");
            try {
                boolean hooked = false;
                for (Method method : nexus.getDeclaredMethods()) {
                    if (!"updateVerticalMargin".equals(method.getName())) continue;
                    if (hooked) continue;
                    HookTransactions.hookMethod(method, new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam p) {
                            updateDockPosition((View) p.thisObject);
                        }
                    });
                    hooked = true;
                }
                if (!hooked) throw new NoSuchMethodException("updateVerticalMargin");
            } catch (Throwable t) {
                XposedBridge.log(TAG + "POSITION_HOOK_UNAVAILABLE " + t.getClass().getSimpleName());
            }
            try {
                HookTransactions.findAndHookMethod(nexus, "setInsets", Rect.class,
                        new XC_MethodHook() {
                            @Override protected void afterHookedMethod(MethodHookParam p) {
                                updateDockPosition((View) p.thisObject);
                            }
                        });
            } catch (Throwable t) {
                XposedBridge.log(TAG + "INSETS_HOOK_UNAVAILABLE " + t.getClass().getSimpleName());
            }
            transaction.commit();
        } catch (Throwable t) {
            XposedBridge.log(TAG + "NEXUS_ACTIONS_CLASS_UNAVAILABLE " + t);
        }
    }

    private static void hookRecentsVisibility(Class<?> recentsClass) {
        try {
            HookTransactions.Transaction transaction =
                    HookTransactions.begin("RECENTS_DOCK_VISIBILITY");
            HookTransactions.findAndHookMethod(recentsClass, "setVisibility", int.class,
                    new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam p) {
                            try {
                                applyRecentsVisibility((View) p.thisObject);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            transaction.commit();
        } catch (Throwable t) {
            XposedBridge.log(TAG + "VISIBILITY_HOOK_UNAVAILABLE " + t.getClass().getSimpleName());
        }
    }

    /** Show the dock only while the launcher is settled on the overview (not mid-gesture). */
    private static void applyRecentsVisibility(View recents) {
        if (recents == null) return;
        View actions = findActionsView(recents);
        if (actions == null) return;
        View dock = getDock(actions);
        if (dock == null) return;
        int target = overviewSettled(recents) ? View.VISIBLE : View.GONE;
        if (dock.getVisibility() != target) dock.setVisibility(target);
    }

    /**
     * True when the launcher has already moved into the overview state - including while the
     * transition animation is still running. Requiring a *stable* state made the dock show up
     * after the task cards were already fully visible (half a beat late); the state manager
     * switches mState to OVERVIEW at the moment the transition starts, which is the same frame
     * the cards begin to appear, so the dock now lands with them.
     *
     * RecentsView being merely attached/visible is still not enough: during a swipe-up from
     * home the pager is visible at alpha ~0 while the gesture is still running. mState is only
     * OVERVIEW once the launcher has actually committed to showing recents.
     */
    private static boolean overviewSettled(View recents) {
        if (!recentsVisible(recents)) return false;
        try {
            Object launcher = launcherFrom(recents);
            if (launcher == null) return false;
            Object manager = XposedHelpers.getObjectField(launcher, "mStateManager");
            ClassLoader cl = launcher.getClass().getClassLoader();
            Object overview = XposedHelpers.getStaticObjectField(
                    XposedHelpers.findClass("com.android.launcher3.LauncherState", cl), "OVERVIEW");
            Object state = XposedHelpers.getObjectField(manager, "mState");
            return state == overview;
        } catch (Throwable t) {
            return false;
        }
    }

    /** The launcher activity behind a RecentsView (its view context, or its container). */
    private static Object launcherFrom(View recents) {
        Object ctx = recents.getContext();
        if (ctx instanceof android.app.Activity) return ctx;
        try {
            Object container = XposedHelpers.callMethod(recents, "getContainer");
            return container instanceof android.app.Activity ? container : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Keep alpha observation scoped to the actions container's own pre-draw pass.
     */
    private static void installAlphaObserver(final View actionsRoot, final View dock) {
        try {
            Object existing = XposedHelpers.getAdditionalInstanceField(actionsRoot, FIELD_ALPHA_LISTENER);
            if (existing instanceof ViewTreeObserver.OnPreDrawListener) return;
            ViewTreeObserver.OnPreDrawListener listener = new ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    updateDockAlpha(actionsRoot, dock);
                    updateDockPosition(actionsRoot, true);
                    return true;
                }
            };
            ViewTreeObserver observer = actionsRoot.getViewTreeObserver();
            if (!observer.isAlive()) observer = dock.getViewTreeObserver();
            if (!observer.isAlive()) {
                dock.post(new Runnable() {
                    @Override public void run() {
                        installAlphaObserver(actionsRoot, dock);
                    }
                });
                return;
            }
            observer.addOnPreDrawListener(listener);
            XposedHelpers.setAdditionalInstanceField(actionsRoot, FIELD_ALPHA_LISTENER, listener);
        } catch (Throwable t) {
            logAttachFailure(actionsRoot.getClass(), "ALPHA_OBSERVER_FAILED " + t.getClass().getSimpleName());
        }
    }

    private static void removeAlphaObserver(View actionsRoot) {
        try {
            Object value = XposedHelpers.getAdditionalInstanceField(actionsRoot, FIELD_ALPHA_LISTENER);
            if (value instanceof ViewTreeObserver.OnPreDrawListener) {
                ViewTreeObserver observer = actionsRoot.getViewTreeObserver();
                if (observer.isAlive()) {
                    observer.removeOnPreDrawListener((ViewTreeObserver.OnPreDrawListener) value);
                }
            }
            XposedHelpers.setAdditionalInstanceField(actionsRoot, FIELD_ALPHA_LISTENER, null);
        } catch (Throwable ignored) {}
    }

    private static Object getField(Object target, String name) {
        try { return XposedHelpers.getObjectField(target, name); }
        catch (Throwable ignored) { return null; }
    }

    private static View getDock(View parent) {
        Object value = XposedHelpers.getAdditionalInstanceField(parent, FIELD_DOCK);
        return value instanceof View ? (View) value : null;
    }

    private static void updateDockAlpha(View actionsRoot, View dock) {
        Object nativeButtons = getField(actionsRoot, "mActionButtons");
        boolean rowBranch = nativeButtons instanceof View && hasVisibleChild((View) nativeButtons);
        if (rowBranch) {
            float alpha = ((View) nativeButtons).getAlpha();
            if (Math.abs(dock.getAlpha() - alpha) > 0.001f) dock.setAlpha(alpha);
            return;
        }
        float progress = channelOf(actionsRoot, 0);
        if (Math.abs(dock.getAlpha() - progress) > 0.001f) dock.setAlpha(progress);
        if (Math.abs(dock.getTranslationX()) > 0.5f) dock.setTranslationX(0f);
    }

    private static float channelOf(View actionsRoot, int index) {
        try {
            Object props = XposedHelpers.getObjectField(actionsRoot, "mAlphaProperties");
            if (props instanceof Object[]) {
                Object[] array = (Object[]) props;
                if (index >= 0 && index < array.length && array[index] != null) {
                    Object value = XposedHelpers.getObjectField(array[index], "value");
                    if (value instanceof Number) {
                        float v = ((Number) value).floatValue();
                        if (v < 0f) return 0f;
                        if (v > 1f) return 1f;
                        return v;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return 1f;
    }

    private static void updateDockPosition(View actionsRoot) {
        updateDockPosition(actionsRoot, false);
    }

    private static void updateDockPosition(View actionsRoot, boolean preDraw) {
        View dock = getDock(actionsRoot);
        if (dock == null || !(dock.getLayoutParams() instanceof FrameLayout.LayoutParams)) return;
        try {
            int bottom = bottomMargin(actionsRoot);
            Object nativeButtons = getField(actionsRoot, "mActionButtons");
            boolean rowVisible = nativeButtons instanceof View && hasVisibleChild((View) nativeButtons);
            int nativeHeight = nativeButtons instanceof View ? ((View) nativeButtons).getHeight() : 0;

            Boolean appliedRow = APPLIED_ROW_VISIBLE.get(dock);
            if (appliedRow == null && rowVisible) {
                Boolean pending = PENDING_ROW_VISIBLE.get(dock);
                if (pending == null || !pending.booleanValue()) {
                    PENDING_ROW_VISIBLE.put(dock, Boolean.TRUE);
                    return;
                }
            }
            if (appliedRow != null && appliedRow.booleanValue() != rowVisible) {
                Boolean pending = PENDING_ROW_VISIBLE.get(dock);
                if (pending == null || pending.booleanValue() != rowVisible) {
                    PENDING_ROW_VISIBLE.put(dock, rowVisible);
                    return;
                }
                PENDING_ROW_VISIBLE.remove(dock);
            } else {
                PENDING_ROW_VISIBLE.remove(dock);
            }

            int desired;
            if (rowVisible) {
                if (nativeHeight <= 0) {
                    nativeHeight = nativeRowHeight(actionsRoot);
                    schedulePositionRefresh(actionsRoot, dock);
                }
                desired = bottom + nativeHeight + dp(actionsRoot.getContext(), 8);
            } else {
                desired = navigationInset(actionsRoot) + dp(actionsRoot.getContext(), 16);
            }
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) dock.getLayoutParams();
            if (lp.bottomMargin != desired) {
                Integer applied = APPLIED_MARGIN.get(dock);
                boolean forced = !preDraw;
                if (applied != null && !forced
                        && Math.abs(lp.bottomMargin - desired) <= MARGIN_HYSTERESIS_PX) {
                    return;
                }
                lp.bottomMargin = desired;
                APPLIED_MARGIN.put(dock, desired);
                dock.setLayoutParams(lp);
                APPLIED_ROW_VISIBLE.put(dock, rowVisible);
            }
        } catch (Throwable t) {
            logAttachFailure(actionsRoot.getClass(), "POSITION_FAILED " + t.getClass().getSimpleName());
        }
    }

    private static int bottomMargin(View actionsRoot) {
        int bottom = 0;
        try {
            Method getter = findNoArgMethod(actionsRoot.getClass(), "getBottomMargin");
            if (getter != null) {
                getter.setAccessible(true);
                Object value = getter.invoke(actionsRoot);
                if (value instanceof Number) bottom = Math.max(0, ((Number) value).intValue());
            }
        } catch (Throwable ignored) {
        }
        Object insets = getField(actionsRoot, "mInsets");
        if (insets instanceof Rect) bottom = Math.max(bottom, ((Rect) insets).bottom);
        return bottom;
    }

    private static int navigationInset(View actionsRoot) {
        Object insets = getField(actionsRoot, "mInsets");
        if (insets instanceof Rect) return Math.max(0, ((Rect) insets).bottom);
        return 0;
    }

    private static boolean hasVisibleChild(View row) {
        if (!(row instanceof ViewGroup)) return false;
        ViewGroup group = (ViewGroup) row;
        if (group.getVisibility() != View.VISIBLE) return false;
        if (group.getAlpha() < 0.01f) return false;
        for (int i = 0; i < group.getChildCount(); i++) {
            if (group.getChildAt(i).getVisibility() == View.VISIBLE) return true;
        }
        return false;
    }

    private static int nativeRowHeight(View actionsRoot) {
        try {
            android.content.res.Resources res = actionsRoot.getContext().getResources();
            String[] packages = new String[] {"com.android.launcher3",
                    actionsRoot.getContext().getPackageName()};
            for (String pkg : packages) {
                if (pkg == null || pkg.length() == 0) continue;
                int id = res.getIdentifier("overview_actions_height", "dimen", pkg);
                if (id != 0) return res.getDimensionPixelSize(id);
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static void schedulePositionRefresh(final View actionsRoot, final View dock) {
        Object pending = XposedHelpers.getAdditionalInstanceField(dock, FIELD_POSITION_PENDING);
        if (Boolean.TRUE.equals(pending)) return;
        XposedHelpers.setAdditionalInstanceField(dock, FIELD_POSITION_PENDING, Boolean.TRUE);
        dock.post(new Runnable() {
            @Override public void run() {
                XposedHelpers.setAdditionalInstanceField(dock, FIELD_POSITION_PENDING, null);
                updateDockPosition(actionsRoot);
            }
        });
    }

    private static Method findNoArgMethod(Class<?> type, String name) {
        Class<?> current = type;
        while (current != null) {
            try {
                Method method = current.getDeclaredMethod(name);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) {
                current = current.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static void logAttachFailure(Class<?> type, String message) {
        synchronized (LOGGED_ATTACH_FAILURES) {
            if (LOGGED_ATTACH_FAILURES.containsKey(type)) return;
            LOGGED_ATTACH_FAILURES.put(type, Boolean.TRUE);
        }
        XposedBridge.log(TAG + message + " class=" + type.getName());
    }

    /** Attach the dock to the actions container (the overview screen). */
    static void attach(View actionsRoot) {
        if (!(actionsRoot instanceof FrameLayout)) {
            logAttachFailure(actionsRoot.getClass(), "ATTACH_SKIPPED unexpectedParent");
            return;
        }
        final FrameLayout parent = (FrameLayout) actionsRoot;
        try {
            Object existing = XposedHelpers.getAdditionalInstanceField(parent, FIELD_DOCK);
            if (existing instanceof View && ((View) existing).getParent() == parent) return;

            readPrefs(parent.getContext());
            DockView dock = createDock(parent.getContext());
            dock.setTag("sr_overview_dock");
            dock.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            dock.setFocusable(false);
            dock.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            lp.leftMargin = dp(parent.getContext(), SIDE_MARGIN_DP);
            lp.rightMargin = dp(parent.getContext(), SIDE_MARGIN_DP);
            parent.addView(dock, lp);
            XposedHelpers.setAdditionalInstanceField(parent, FIELD_DOCK, dock);
            updateDockPosition(parent);
            updateDockAlpha(parent, dock);
            installAlphaObserver(parent, dock);

            View.OnAttachStateChangeListener detachListener = new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View v) {}
                @Override public void onViewDetachedFromWindow(View v) {
                    try {
                        XposedHelpers.setAdditionalInstanceField(parent, FIELD_DOCK, null);
                        XposedHelpers.setAdditionalInstanceField(parent, FIELD_DETACH_LISTENER, null);
                        removeAlphaObserver(parent);
                        if (v.getParent() == parent) parent.removeView(v);
                    } catch (Throwable ignored) {}
                }
            };
            dock.addOnAttachStateChangeListener(detachListener);
            XposedHelpers.setAdditionalInstanceField(parent, FIELD_DETACH_LISTENER, detachListener);
        } catch (Throwable t) {
            logAttachFailure(actionsRoot.getClass(), "ATTACH_FAILED " + t.getClass().getSimpleName());
        }
    }

    /** Called from the RecentsView update path. Does not rebuild the dock on each frame. */
    static void onRecentsUpdated(View recents, boolean enabled) {
        if (recents == null) return;
        try {
            View actions = findActionsView(recents);
            if (actions == null) return;
            if (!enabled || !overviewSettled(recents)) {
                View existing = getDock(actions);
                if (existing != null && existing.getVisibility() != View.GONE) {
                    existing.setVisibility(View.GONE);
                }
                return;
            }
            long now = SystemClock.uptimeMillis();
            synchronized (LAST_COUNT_CHECK) {
                Long previous = LAST_COUNT_CHECK.get(recents);
                if (previous != null && now - previous < COUNT_CHECK_INTERVAL_MS) {
                    return;
                }
                LAST_COUNT_CHECK.put(recents, now);
            }
            attach(actions);
            View dock = getDock(actions);
            if (dock == null) return;
            if (!sDockEnabled) {
                if (dock.getVisibility() != View.GONE) dock.setVisibility(View.GONE);
                return;
            }
            readPrefs(actions.getContext());
            if (dock instanceof DockView) ((DockView) dock).reloadIfChanged(sAppsRaw);
            if (dock.getVisibility() != View.VISIBLE) dock.setVisibility(View.VISIBLE);
            updateDockPosition(actions);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "UPDATE_FAILED " + t);
        }
    }

    // ------------------------------------------------------------------ preferences

    private static void readPrefs(Context ctx) {
        long now = SystemClock.uptimeMillis();
        if (now - sLastPrefRead < PREF_READ_INTERVAL_MS) return;
        sLastPrefRead = now;
        try {
            LauncherSettings s = LauncherSettings.get(ctx);
            sDockEnabled = s.dockEnabled;
            sFollowIconShape = s.dockFollowShape;
            sAppsRaw = s.dockApps == null ? "" : s.dockApps.trim();
        } catch (Throwable ignored) {
        }
    }

    private static boolean recentsVisible(View recents) {
        if (recents == null) return false;
        if (recents.getVisibility() != View.VISIBLE) return false;
        return recents.isShown();
    }

    private static View findActionsView(View recents) {
        synchronized (ACTIONS_BY_RECENTS) {
            WeakReference<View> ref = ACTIONS_BY_RECENTS.get(recents);
            View cached = ref != null ? ref.get() : null;
            if (cached != null && cached.isAttachedToWindow()) {
                RECENTS_BY_ACTIONS.put(cached, new WeakReference<>(recents));
                return cached;
            }
        }
        View current = recents;
        while (current.getParent() instanceof View) current = (View) current.getParent();
        View root = current;
        try {
            int id = sActionsViewId;
            if (!sActionsViewIdResolved) {
                android.content.res.Resources resources = root.getContext().getResources();
                String[] packages = new String[] {"com.android.launcher3", root.getContext().getPackageName()};
                for (String pkg : packages) {
                    if (pkg == null || pkg.length() == 0) continue;
                    id = resources.getIdentifier(ACTIONS_ID, "id", pkg);
                    if (id != 0) break;
                }
                if (id != 0) {
                    sActionsViewId = id;
                    sActionsViewIdResolved = true;
                }
            }
            if (id == 0) return null;
            View found = root.findViewById(id);
            if (found != null) {
                synchronized (ACTIONS_BY_RECENTS) {
                    ACTIONS_BY_RECENTS.put(recents, new WeakReference<>(found));
                }
                return found;
            }
        } catch (Throwable t) {
            logAttachFailure(root.getClass(), "FIND_ACTIONS_FAILED " + t.getClass().getSimpleName());
        }
        return null;
    }

    private static DockView createDock(Context context) {
        return new DockView(context);
    }

    /** Called when the desktop icon shape changed: rebuild the dock icon row. */
    private static void invalidateIconShape() {
        for (DockView dock : DOCK_VIEWS) {
            if (dock == null) continue;
            try {
                dock.reloadIconsForShape();
            } catch (Throwable ignored) {
            }
        }
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    // ------------------------------------------------------------------ dock view

    /**
     * The dock pill itself: fixed app icons in a translucent row. Touch handling is on the
     * container so a horizontal swipe that starts on the dock still pages the task stack; only
     * a tap (down and up within touch slop) opens an app.
     */
    static final class DockView extends FrameLayout {
        /** Native taskbar metrics: 48dp icons, generous 20dp gaps, 24dp side padding. */
        private static final int ICON_DP = 48;
        private static final int GAP_DP = 20;
        private static final int PADDING_DP = 24;
        private static final int VERTICAL_PADDING_DP = 12;

        private final FrameLayout pill;
        private final LinearLayout row;
        private final int iconSize;
        private final int gap;
        private final int padding;
        private final int verticalPadding;
        private final int touchSlop;
        private final List<Icon> icons = new ArrayList<>();
        private String loadedApps = "\u0000";
        private int iconLoadGeneration;
        private boolean loadedFollowShape = true;
        private View pressed;
        private int activeIndex = -1;
        private float downX, downY;

        private static final class Icon {
            final String pkg;
            final Drawable drawable;
            final CharSequence label;
            /** Resolved with the icon on the background thread; tap handling does no IPC. */
            final Intent launchIntent;
            View view;

            Icon(String pkg, Drawable drawable, CharSequence label, Intent launchIntent) {
                this.pkg = pkg;
                this.drawable = drawable;
                this.label = label;
                this.launchIntent = launchIntent;
            }
        }

        DockView(Context context) {
            super(context);
            DOCK_VIEWS.add(this);
            float density = context.getResources().getDisplayMetrics().density;
            iconSize = Math.round(ICON_DP * density);
            gap = Math.round(GAP_DP * density);
            padding = Math.round(PADDING_DP * density);
            verticalPadding = Math.round(VERTICAL_PADDING_DP * density);
            touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
            final Style style = new Style(isDark(context));

            setClipChildren(false);
            setClipToPadding(false);
            // Not clickable: a clickable container consumes ACTION_DOWN, which made horizontal
            // swipes that start on the dock stop paging the task stack. We observe touches in
            // onTouchEvent and return false, so the pager still gets the whole gesture.
            setClickable(false);
            setFocusable(false);
            setBackground(null);

            pill = new FrameLayout(context) {
                private float cachedRadius;

                @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
                    super.onSizeChanged(w, h, oldw, oldh);
                    float radius = Math.min(w, h) / 2f;
                    if (radius == cachedRadius) return;
                    cachedRadius = radius;
                    setOutlineProvider(new ViewOutlineProvider() {
                        @Override public void getOutline(View view, Outline outline) {
                            outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
                        }
                    });
                    invalidateOutline();
                }
            };
            pill.setClipToOutline(true);
            // No elevation: the platform shadow is drawn around the pill's outline and shows
            // up as a dark block behind the rounded corners. The native taskbar capsule has no
            // shadow either - it is a flat translucent surface.
            // The native taskbar capsule: a translucent Material surface (wallpaper-adaptive)
            // with fully rounded ends. This is what PixelLauncherTools keeps when it enables
            // the phone taskbar background - it does not style the capsule itself, it shows
            // the launcher's own TaskbarBackgroundRenderer output. We replicate that look:
            // white glass at ~70% over the dim backdrop, no outline, no card border.
            GradientDrawable background = new GradientDrawable();
            background.setShape(GradientDrawable.RECTANGLE);
            background.setColor(style.surface);
            background.setCornerRadius(style.radiusDp * density);
            pill.setBackground(background);
            addView(pill, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER));

            row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setClipChildren(false);
            row.setClipToPadding(false);
            row.setPadding(padding, verticalPadding, padding, verticalPadding);
            pill.addView(row);
        }

        private static boolean isDark(Context context) {
            try {
                int mode = context.getResources().getConfiguration().uiMode
                        & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
                return mode == android.content.res.Configuration.UI_MODE_NIGHT_YES;
            } catch (Throwable t) {
                return false;
            }
        }

        /** Rebuild the icon row when the desktop icon shape changed (same apps). */
        void reloadIconsForShape() {
            String current = loadedApps;
            loadedApps = "\u0000";
            if (current != null) reloadIfChanged(current);
        }

        /**
         * Rebuild the icon row when the setting changed (or on first fill). PackageManager
         * resolution (Binder IPC + resource loading) runs on ICON_EXECUTOR; only the view
         * rebuild is posted back to the main thread, and a superseded load is dropped.
         */
        void reloadIfChanged(String appsRaw) {
            boolean followShape = sFollowIconShape;
            if (loadedApps.equals(appsRaw) && loadedFollowShape == followShape) return;
            loadedApps = appsRaw;
            loadedFollowShape = followShape;
            final int generation = ++iconLoadGeneration;
            Context app = getContext().getApplicationContext();
            final Context ctx = app != null ? app : getContext();
            final String wanted = appsRaw;
            ICON_EXECUTOR.execute(new Runnable() {
                @Override public void run() {
                    final List<Icon> loaded = loadIcons(ctx, wanted);
                    post(new Runnable() {
                        @Override public void run() {
                            if (generation != iconLoadGeneration) return;
                            row.removeAllViews();
                            icons.clear();
                            icons.addAll(loaded);
                            for (int i = 0; i < icons.size(); i++) {
                                View icon = makeIcon(icons.get(i));
                                icons.get(i).view = icon;
                                row.addView(icon,
                                        new LinearLayout.LayoutParams(iconSize, iconSize));
                                if (i < icons.size() - 1) {
                                    View spacer = new View(getContext());
                                    row.addView(spacer, new LinearLayout.LayoutParams(gap, 1));
                                }
                            }
                            requestLayout();
                        }
                    });
                }
            });
        }

        /** Background thread only: every PackageManager call below is Binder IPC. */
        private static List<Icon> loadIcons(Context ctx, String appsRaw) {
            List<Icon> icons = new ArrayList<>();
            PackageManager pm = ctx.getPackageManager();
            List<String> wanted = new ArrayList<>();
            if (appsRaw != null && appsRaw.length() > 0) {
                for (String part : appsRaw.split(",")) {
                    String pkg = part.trim();
                    if (pkg.length() > 0 && !wanted.contains(pkg)) wanted.add(pkg);
                }
            }
            if (wanted.isEmpty()) wanted.addAll(Arrays.asList(DEFAULT_PACKAGES));
            // The pill fits exactly five icons; the settings UI caps the picker to the same
            // number, this is the second line of defence so a hand-edited settings file cannot
            // push the dock off screen.
            if (wanted.size() > ModuleSettings.MAX_DOCK_APPS) {
                wanted = new ArrayList<>(wanted.subList(0, ModuleSettings.MAX_DOCK_APPS));
            }
            for (String pkg : wanted) {
                try {
                    ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
                    icons.add(new Icon(pkg, pm.getApplicationIcon(info),
                            pm.getApplicationLabel(info), pm.getLaunchIntentForPackage(pkg)));
                } catch (PackageManager.NameNotFoundException ignored) {
                } catch (RuntimeException t) {
                    XposedBridge.log(TAG + "ICON_FAILED " + t);
                }
            }
            if (icons.isEmpty()) {
                try {
                    Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                    String self = ctx.getPackageName();
                    for (ResolveInfo info : pm.queryIntentActivities(intent, 0)) {
                        if (info.activityInfo == null) continue;
                        String pkg = info.activityInfo.packageName;
                        if (pkg.equals(self) || containsPackage(icons, pkg)) continue;
                        icons.add(new Icon(pkg, info.loadIcon(pm), info.loadLabel(pm),
                                pm.getLaunchIntentForPackage(pkg)));
                        if (icons.size() == ModuleSettings.MAX_DOCK_APPS) break;
                    }
                } catch (RuntimeException t) {
                    XposedBridge.log(TAG + "FALLBACK_FAILED " + t);
                }
            }
            return icons;
        }

        private static boolean containsPackage(List<Icon> icons, String pkg) {
            for (Icon icon : icons) if (icon.pkg.equals(pkg)) return true;
            return false;
        }

        /**
         * One icon: a Material 3 Expressive "icon container" - a rounded-square tonal tile
         * (container-highest) with the app artwork centred inside, so the dock reads as a row
         * of tactile buttons rather than floating bitmaps.
         */
        /**
         * One app icon: rendered by the launcher's own icon pipeline with the desktop icon shape
         * (DockIcons.shaped), so it matches the workspace icon on any shape setting.
         */
        private ImageView makeIcon(final Icon entry) {
            ImageView icon = new ImageView(getContext());
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            // DockIcons renders the icon through the launcher pipeline: with followShape on it
            // uses the desktop IconShape (desktop shape), with it off it composes a circle - the
            // launcher's default shape.
            Drawable iconDrawable = DockIcons.render(getContext(), entry.drawable, sFollowIconShape);
            icon.setImageDrawable(iconDrawable);
            icon.setContentDescription(entry.label);
            icon.setClickable(false);
            icon.setFocusable(false);
            return icon;
        }

        /**
         * Tap an icon to launch it; horizontal drags still page the task stack.
         *
         * The gesture is claimed here (ACTION_DOWN returns true) so the dock is guaranteed to
         * see its own UP - previously the parent took the stream when DOWN was not consumed and
         * a tap never launched anything. Once the finger moves past touch slop sideways, the
         * parent is allowed to take over again so the RecentsView pager keeps paging.
         */
        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            final int action = event.getActionMasked();
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getX();
                    downY = event.getY();
                    activeIndex = hitIndex(downX, downY);
                    press(activeIndex);
                    if (activeIndex >= 0 && getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (activeIndex >= 0 && (Math.abs(event.getX() - downX) > touchSlop
                            || Math.abs(event.getY() - downY) > touchSlop)) {
                        cancelPress();
                        activeIndex = -1;
                        if (getParent() != null) {
                            getParent().requestDisallowInterceptTouchEvent(false);
                        }
                    }
                    break;
                case MotionEvent.ACTION_UP:
                    int index = activeIndex;
                    cancelPress();
                    activeIndex = -1;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                    if (index >= 0 && index < icons.size()) {
                        launch(icons.get(index));
                        return true;
                    }
                    break;
                case MotionEvent.ACTION_CANCEL:
                    cancelPress();
                    activeIndex = -1;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                    break;
            }
            // A gesture that started on an icon is consumed here so the parent does not
            // steal it mid-way (that is what used to cancel the UP and swallow the tap).
            // A gesture that did not start on the dock is passed straight through, so the
            // task stack keeps paging normally.
            super.dispatchTouchEvent(event);
            return activeIndex >= 0;
        }

        private int hitIndex(float x, float y) {
            if (icons.isEmpty()) return -1;
            int[] pillPos = new int[2];
            pill.getLocationInWindow(pillPos);
            int[] selfPos = new int[2];
            getLocationInWindow(selfPos);
            float localX = x - (pillPos[0] - selfPos[0]);
            float localY = y - (pillPos[1] - selfPos[1]);
            if (localX < 0 || localY < 0 || localX > pill.getWidth() || localY > pill.getHeight()) {
                return -1;
            }
            float innerX = localX - padding;
            float pitch = iconSize + gap;
            for (int i = 0; i < icons.size(); i++) {
                float left = i * pitch;
                if (innerX >= left - gap / 2f && innerX < left + iconSize + gap / 2f) return i;
            }
            return -1;
        }

        private void press(int index) {
            if (index < 0 || index >= icons.size()) return;
            pressed = icons.get(index).view;
            pressed.animate().cancel();
            pressed.animate().scaleX(PRESS_SCALE).scaleY(PRESS_SCALE).setDuration(80).start();
        }

        private void cancelPress() {
            if (pressed == null) return;
            View v = pressed;
            pressed = null;
            v.animate().cancel();
            v.animate().scaleX(1f).scaleY(1f).setDuration(180).start();
        }

        private void launch(Icon entry) {
            try {
                Intent intent = entry.launchIntent != null
                        ? new Intent(entry.launchIntent) : null;
                if (intent == null) {
                    intent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                            .setPackage(entry.pkg);
                }
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                getContext().startActivity(intent);
            } catch (RuntimeException t) {
                XposedBridge.log(TAG + "LAUNCH_FAILED " + t);
            }
        }

        @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            // The pill is narrower than the container; let it wrap its icon row.
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }
    }

}
