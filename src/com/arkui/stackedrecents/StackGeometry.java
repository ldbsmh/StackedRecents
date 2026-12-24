/*
 * Stacked Recents for Pixel Launcher
 * SPDX-License-Identifier: Apache-2.0
 *
 * Port of the ArkUI Launcher3 stacked-recents layout to AOSP / Pixel Launcher via LSPosed.
 *
 * The ArkUI patch edits RecentsView.java and TaskView.kt directly. This module cannot add fields
 * to compiled classes, so it composes the same geometry from outside:
 *
 *   ArkUI                                        here
 *   -------------------------------------------  ------------------------------------------
 *   RecentsView.updateStackedTaskTransforms()    update()          (after updateCurveProperties)
 *   RecentsView.updateStackedTaskTransform()     StackPose.compute()
 *   TaskView.setStackTransform(s, tx, a)         POSE map keyed by TaskView
 *   applyScale(): ... * stackScale               after applyScale():   scaleX *= pose.scale
 *   applyTranslationX/Y(): ... + stackTranslation  after the primary-axis apply method
 *   Alpha.Stack channel in MultiValueAlpha       after MultiValueAlpha.apply(): alpha *= pose.alpha
 *   getChildDrawingOrder() override              ViewGroup.getChildDrawingOrder() hook
 *
 * The pose geometry itself (StackPose) follows the screen-distance model of
 * AOSPStackingRecent; the composition machinery above is unchanged from the ArkUI port.
 */
package com.arkui.stackedrecents;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.PointF;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

public final class StackGeometry {
    /** Settings.System keys, readable without any permission. */
    public static final String KEY_ENABLED = "launcher_stack_recents";
    public static final String KEY_SPACING = "launcher_stack_spacing";       // percent
    public static final String KEY_SCALE_STEP = "launcher_stack_scale_step"; // permille
    /**
     * Master switch for the haptic feedback (vibration) the Launcher plays while the recents
     * cards are swiped / paged. Default 0 = suppressed (the module turns the swipe tick off).
     * 1 = enabled (the Launcher's stock behaviour).
     */
    public static final String KEY_HAPTIC_FEEDBACK = "launcher_stack_swipe_vibration";
    /** Default for KEY_HAPTIC_FEEDBACK: off. */
    public static final int HAPTIC_FEEDBACK_DEFAULT = 0;
    /** Per-TaskView pose: {scale, primaryTranslation, alpha, axisCode}. */
    private static final Map<View, float[]> POSE = new WeakHashMap<>();
    /** Pose last pushed into the view, so an unchanged frame skips the reflective re-apply. */
    private static final Map<View, float[]> APPLIED = new WeakHashMap<>();
    /** Per-TaskView alpha composition state; see StackPose.newAlphaState(). */
    private static final Map<View, float[]> ALPHA_STATE = new WeakHashMap<>();
    /** Per-card jump absorber; see CardSettle for why it is needed. */
    private static final Map<View, CardSettle> SETTLE = new WeakHashMap<>();
    /**
     * Reflow window: after the task list changed (a task was dismissed, or a TaskView is being
     * removed/recycled) the pager re-lays out everything and the settle absorber must stay out
     * of the way, otherwise the re-layout jump gets absorbed and decays back - the "page bounces
     * right and then recovers" look after dismissing a card. Stores the uptime the window ends.
     */
    private static final Map<View, Long> REFLOW_UNTIL = new WeakHashMap<>();
    /** Task count last seen per RecentsView; a change opens a reflow window. */
    private static final Map<View, Integer> LAST_TASK_COUNT = new WeakHashMap<>();
    /** Task count is changing for this long (ms) after the first change was noticed. */
    private static final long REFLOW_WINDOW_MS = 350L;
    /** One pending animation callback per RecentsView while a card residual is decaying. */
    private static final Map<View, Runnable> SETTLE_FRAMES = new WeakHashMap<>();
    /** Drawing map rebuilt from update/layout, not allocated for every drawing slot. */
    private static final Map<ViewGroup, int[]> DRAW_ORDER_CACHE = new WeakHashMap<>();
    private static final Map<ViewGroup, Long> DRAW_ORDER_CHILD_SIGNATURES = new WeakHashMap<>();

    private static float sSpacing = 0.28f;
    private static float sScaleStep = 0.025f;
    /** Whether haptic feedback inside RecentsView is allowed (default false = suppressed). */
    private static boolean sHapticFeedback;
    private static boolean sEnabled = true;
    private static long sLastPrefRead;

    private static Class<?> sRecentsViewClass;
    private static Class<?> sTaskViewClass;
    private static Method mGetPageSpacing;
    private static Method mIsPageScrollsInitialized;
    private static Method mGetPagedOrientationHandler;
    private static Method mShowAsGrid;
    private static Method mIsSplitSelectionActive;
    private static Method mGetNextPage;
    private static Field fFullscreenProgress;
    private static Field fGridProgress;
    private static Field fTaskModalness;
    private static Field fIsRtl;
    private static Method mIsRunningTask;
    /**
     * Pose of the running task, for live-tile synchronisation:
     * {scale, primaryTranslation, alpha, centrePrimary, centreSecondary, axis}.
     * The running card's content is the app's live surface, positioned by
     * TaskViewSimulator's matrix, which never sees the pose composed onto the
     * TaskView; hookLiveTile() folds this pose into the simulator for each apply().
     */
    private static volatile float[] sLivePose;
    private static volatile View sLivePoseTask;
    /**
     * Post-entry heal (see StackPose.healDecision): once per overview session, after
     * the entry animation settles, run the same live-tile -> screenshot switch a
     * system screenshot triggers, so the running card becomes an ordinary snapshot
     * that follows the posed outline. HEALED is reset when the stack goes inactive
     * (leaving overview), so the next entry heals again.
     */
    private static final Map<View, Runnable> HEAL_FRAMES = new WeakHashMap<>();
    private static final Map<View, Boolean> HEALED = new WeakHashMap<>();
    private static final Map<View, Integer> HEAL_ATTEMPTS = new WeakHashMap<>();
    private static final long HEAL_DELAY_MS = 600L;
    private static final long HEAL_RETRY_MS = 300L;
    private static final int HEAL_MAX_ATTEMPTS = 10;

    private StackGeometry() {}

    // ------------------------------------------------------------------ setup

    static void install(ClassLoader cl) throws Throwable {
        sRecentsViewClass = XposedHelpers.findClass(
                "com.android.quickstep.views.RecentsView", cl);
        sTaskViewClass = XposedHelpers.findClass("com.android.quickstep.views.TaskView", cl);

        Class<?> pagedView = XposedHelpers.findClass("com.android.launcher3.PagedView", cl);
        mGetPageSpacing = pagedView.getMethod("getPageSpacing");
        mIsPageScrollsInitialized = pagedView.getMethod("isPageScrollsInitialized");
        fIsRtl = XposedHelpers.findFieldIfExists(pagedView, "mIsRtl");

        mGetPagedOrientationHandler = sRecentsViewClass.getMethod("getPagedOrientationHandler");
        mShowAsGrid = sRecentsViewClass.getMethod("showAsGrid");
        mIsSplitSelectionActive = sRecentsViewClass.getMethod("isSplitSelectionActive");
        mGetNextPage = sRecentsViewClass.getMethod("getNextPage");

        fFullscreenProgress = XposedHelpers.findField(sRecentsViewClass, "mFullscreenProgress");
        fGridProgress = XposedHelpers.findField(sRecentsViewClass, "mGridProgress");
        fTaskModalness = XposedHelpers.findField(sRecentsViewClass, "mTaskModalness");


        // Launch alignment is an enhancement, not a prerequisite for the stack itself. A
        // framework/Launcher signature change here must not disable the core recents hooks.
        installOptional("LAUNCH_ALIGN", new HookInstaller() {
            public void install() throws Throwable { LaunchAlign.install(cl); }
        });
        Throwable firstCoreFailure = null;
        firstCoreFailure = installHookGroup("RECENTS_VIEW", firstCoreFailure,
                new HookInstaller() { public void install() throws Throwable { hookRecentsView(); } });
        firstCoreFailure = installHookGroup("TASK_VIEW", firstCoreFailure,
                new HookInstaller() { public void install() throws Throwable { hookTaskView(); } });
        firstCoreFailure = installHookGroup("MULTI_VALUE_ALPHA", firstCoreFailure,
                new HookInstaller() { public void install() throws Throwable { hookMultiValueAlpha(cl); } });
        firstCoreFailure = installHookGroup("TASK_VISIBILITY", firstCoreFailure,
                new HookInstaller() { public void install() throws Throwable { hookTaskVisibility(); } });
        firstCoreFailure = installHookGroup("DRAW_ORDER", firstCoreFailure,
                new HookInstaller() { public void install() throws Throwable { hookDrawingOrder(); } });
        firstCoreFailure = installHookGroup("HAPTIC", firstCoreFailure,
                new HookInstaller() { public void install() throws Throwable { hookHapticFeedback(); } });
        // Optional: keep the running task's live surface aligned with its posed outline.
        // A Launcher without TaskViewSimulator.apply(TransformParams, SurfaceTransaction)
        // simply keeps the pre-fix behaviour on that one card.
        installOptional("LIVE_TILE_SYNC", new HookInstaller() {
            public void install() throws Throwable { hookLiveTile(cl); }
        });
        // Optional: hide the "Clear all" button in recents (launcher_stack_hide_clear_all).
        // Every optional group gets its own transaction: HookTransactions refuses to register
        // outside one, and a group that fails part-way must roll back instead of leaving
        // orphan hooks behind.
        installOptional("CLEAR_ALL_HIDER", new HookInstaller() {
            public void install() throws Throwable { ClearAllHider.install(cl); }
        });
        // Capture the Launcher application context for runtime prefs (Settings.System reads).
        installOptional("APP_CONTEXT", new HookInstaller() {
            public void install() throws Throwable {
                HookTransactions.findAndHookMethod(android.app.Application.class, "attach",
                        android.content.Context.class, new XC_MethodHook() {
                            @Override protected void afterHookedMethod(MethodHookParam p) {
                                try {
                                    Object self = p.thisObject;
                                    if (self instanceof android.app.Application)
                                        HookContext.attach((android.app.Application) self);
                                } catch (Throwable ignored) {
                                }
                            }
                        });
            }
        });

        // Optional tweaks ported from PixelLauncherEnhanced (hide screenshot button / disable
        // selection). They are best-effort: a failure here must not disable the stack.
        // RecentsExtras opens a separate transaction per tweak internally, so it must be
        // called outside any transaction (transactions do not nest) - unlike the groups
        // above, do not wrap this call in installOptional().
        try {
            RecentsExtras.install(cl);
        } catch (Throwable t) {
            XposedBridge.log("[StackedRecents] RECENTS_EXTRAS install failed, tweaks skipped");
            XposedBridge.log(t);
        }

        if (firstCoreFailure != null) {
            HookTransactions.unhookAllCommitted();
            throw firstCoreFailure;
        }
    }

    private interface HookInstaller { void install() throws Throwable; }

    /**
     * Install an optional hook group in its own transaction. A failure rolls the group back,
     * is logged, and never affects the core stack or the other optional groups.
     */
    private static void installOptional(String name, HookInstaller installer) {
        HookTransactions.Transaction transaction = HookTransactions.begin(name);
        try {
            installer.install();
            transaction.commit();
        } catch (Throwable t) {
            transaction.rollback();
            XposedBridge.log("[StackedRecents] " + name + " install failed, group skipped");
            XposedBridge.log(t);
        }
    }

    /** Try every independent hook group so one missing optional signature is diagnosable. */
    private static Throwable installHookGroup(String name, Throwable firstFailure,
            HookInstaller installer) {
        HookTransactions.Transaction transaction = HookTransactions.begin(name);
        try {
            installer.install();
            transaction.commit();
        } catch (Throwable t) {
            transaction.rollback();
            if (firstFailure == null) firstFailure = t;
        }
        return firstFailure;
    }

    // ------------------------------------------------------- RecentsView hooks

    private static void hookRecentsView() throws Throwable {
        // updateCurveProperties() is the per-scroll / per-frame entry point here, the same place
        // the ArkUI patch calls updateStackedTaskTransforms() from.
        HookTransactions.findAndHookMethod(sRecentsViewClass, "updateCurveProperties",
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        update((View) p.thisObject);
                    }
                });

        for (String name : new String[] {"setFullscreenProgress", "setGridProgress",
                "setTaskModalness"}) {
            HookTransactions.findAndHookMethod(sRecentsViewClass, name, float.class,
                    new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam p) {
                            update((View) p.thisObject);
                        }
                    });
        }

        HookTransactions.findAndHookMethod(sRecentsViewClass, "onAttachedToWindow",
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        View v = (View) p.thisObject;
                        ensureDrawingOrderEnabled(v);
                        readPrefs(v, true);
                        update(v);
                    }
                });

        HookTransactions.findAndHookMethod(sRecentsViewClass, "onLayout", boolean.class, int.class,
                int.class, int.class, int.class, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        View v = (View) p.thisObject;
                        // A cold system boot can attach RecentsView before this module is
                        // injected, in which case onAttachedToWindow already ran and its hook
                        // never fires for that instance. Re-assert the flag on every layout: it is
                        // a cheap, idempotent group-flag write, and without it the framework draws
                        // children in plain index order and the stack looks inverted.
                        ensureDrawingOrderEnabled(v);
                        update(v);
                    }
                });

        // Dismissing a card removes its TaskView and reflows the rest in place
        // (RecentsDismissUtils: removeViewInLayout -> updateScrollSynchronously -> setCurrentPage).
        // That is a real layout change, not jitter, so the settle absorber has to stay out of its
        // way; open a reflow window when a TaskView is removed and let onLayout end it.
        try {
            HookTransactions.findAndHookMethod(sRecentsViewClass, "onViewRemoved",
                    View.class, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            try {
                                if (isTaskView((View) p.args[0])) openReflow((View) p.thisObject);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
        } catch (Throwable t) {
            // Optional: without it the window is still opened by the task-count change in update().
            XposedBridge.log("[StackedRecents] onViewRemoved hook skipped: " + t);
        }
    }

    // ---------------------------------------------------------- TaskView hooks

    private static void hookTaskView() throws Throwable {
        // Compose on top of whatever TaskView computed instead of replacing it, so dismissal,
        // grid, fullscreen and split transforms keep working.
        HookTransactions.findAndHookMethod(sTaskViewClass, "applyScale", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                View v = (View) p.thisObject;
                float nativeX = v.getScaleX();
                float nativeY = v.getScaleY();
                float[] pose = POSE.get(v);
                /*
                 * Drop a pose whose view has left the RecentsView.
                 *
                 * update() walks the pager's children, so a TaskView that was detached before it
                 * could be visited keeps its last pose forever: indexOfChild() returns -1 and no
                 * later update clears it. The value is then reapplied the moment the Launcher
                 * recycles the view, which is how a card ended up at scale 0.40 while its native
                 * scale was 1.0. Detach the pose here instead.
                 */
                if (pose != null && !isInRecents(v)) {
                    clearLivePose(v);
                    POSE.remove(v);
                    APPLIED.remove(v);
                    SETTLE.remove(v);
                    restoreNativeAlpha(v);
                    pose = null;
                }
                if (pose != null) {
                    // applyScale() assigns scaleX/Y absolutely, so compose exactly once.
                    v.setScaleX(nativeX * pose[0]);
                    v.setScaleY(nativeY * pose[0]);
                    if (pose[0] != 1f) syncSnapshotRadius(v);
                }
            }
        });

        hookPrimaryTranslation("applyTranslationX", StackOrientation.AXIS_X);
        hookPrimaryTranslation("applyTranslationY", StackOrientation.AXIS_Y);

        HookTransactions.findAndHookMethod(sTaskViewClass, "dispatchTouchEvent", MotionEvent.class,
                new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        float[] pose = POSE.get(p.thisObject);
                        if (pose != null && pose[2] <= 0f) p.setResult(false);
                    }
                });
    }

    private static void hookPrimaryTranslation(String methodName, int axis) throws Throwable {
        HookTransactions.findAndHookMethod(sTaskViewClass, methodName, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                View v = (View) p.thisObject;
                float[] pose = POSE.get(v);
                float nativeX = v.getTranslationX();
                float nativeY = v.getTranslationY();
                boolean composed = pose != null && (int) pose[3] == axis;
                if (composed) {
                    if (axis == StackOrientation.AXIS_X) {
                        v.setTranslationX(nativeX + pose[1]);
                    } else {
                        v.setTranslationY(nativeY + pose[1]);
                    }
                }
            }
        });
    }

    // ------------------------------------------------------- alpha composition

    /**
     * TaskView.applyScale() ends in updateSnapshotRadius(), which derives the snapshot
     * corner radius from getScaleX() - at that point still the native scale, because the
     * pose factor is multiplied in afterwards by the applyScale hook. The snapshot then
     * draws its rounded corners with a radius that is off by the pose factor (a few px
     * at the corners for the pull-in grow / stack shrink), while the card outline keeps
     * whatever radius was cached when it was last invalidated: content and outline
     * disagree by a few px until an unrelated state change (e.g. taking a screenshot,
     * which re-runs setFullscreenProgress with the composed scale on the view) happens
     * to recompute both. Re-run the radius update after composing the pose scale so it
     * reads the composed scale, and invalidate the outline so it picks the same radius.
     */
    private static boolean sSnapshotRadiusSyncFailed;

    private static void syncSnapshotRadius(View task) {
        if (sSnapshotRadiusSyncFailed) return;
        try {
            XposedHelpers.callMethod(task, "updateSnapshotRadius");
            task.invalidateOutline();
        } catch (Throwable t) {
            // Launcher variant without this method: the radius stays native-derived,
            // which is the pre-fix behaviour; do not retry (and re-throw) every frame.
            sSnapshotRadiusSyncFailed = true;
            logThrottled("[StackedRecents] updateSnapshotRadius unavailable; "
                    + "snapshot radius sync skipped", t);
        }
    }

    // ------------------------------------------------- live tile synchronisation

    /**
     * The running task's card content is the app's live surface, not a snapshot. Its
     * matrix is built by TaskViewSimulator.apply() from simulator fields (task rect,
     * taskPrimary/SecondaryTranslation, carouselScale about a fixed pivot, scroll,
     * recentsViewScale); the Launcher copies specific native translations into those
     * fields (grid/modal/dismiss), but the pose composed onto the TaskView - scale
     * about the card centre plus primary translation - never reaches them. Outline
     * and content therefore disagree by the pose amount, only on the running card.
     *
     * Fold the recorded running-task pose into the simulator fields for the duration
     * of each apply() and restore them afterwards, so native animations that own
     * those fields (entry, dismiss, grid) are untouched between applies. The math
     * (pivot compensation) is StackPose.liveTileSync(). redrawLiveTile() runs from
     * RecentsView.dispatchDraw(), so every drawn frame re-syncs; the one-arg apply()
     * delegates to the two-arg one, hence the args-length guard against double-folding.
     */
    private static void hookLiveTile(ClassLoader cl) throws Throwable {
        Class<?> simulator = XposedHelpers.findClass(
                "com.android.quickstep.util.TaskViewSimulator", cl);
        HookTransactions.hookAllMethods(simulator, "apply", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (p.args == null || p.args.length < 2) return;
                float[] live = sLivePose;
                if (live == null) return;
                if (live[0] == 1f && live[1] == 0f && live[2] == 1f) return;
                try {
                    Object sim = p.thisObject;
                    Object carousel = XposedHelpers.getObjectField(sim, "carouselScale");
                    Object recentsScale = XposedHelpers.getObjectField(sim, "recentsViewScale");
                    Object primary = XposedHelpers.getObjectField(sim, "taskPrimaryTranslation");
                    Object secondary = XposedHelpers.getObjectField(
                            sim, "taskSecondaryTranslation");
                    PointF pivot = (PointF) XposedHelpers.getObjectField(sim, "mPivot");
                    float carouselValue = XposedHelpers.getFloatField(carousel, "value");
                    float recentsValue = XposedHelpers.getFloatField(recentsScale, "value");
                    float primaryValue = XposedHelpers.getFloatField(primary, "value");
                    float secondaryValue = XposedHelpers.getFloatField(secondary, "value");
                    boolean axisX = (int) live[5] == StackOrientation.AXIS_X;
                    float[] sync = StackPose.liveTileSync(live[0], live[1], live[2],
                            live[3], live[4],
                            axisX ? pivot.x : pivot.y, axisX ? pivot.y : pivot.x,
                            carouselValue, recentsValue);
                    Object params = p.args[0];
                    float targetAlpha = ((Float) XposedHelpers.callMethod(
                            params, "getTargetAlpha")).floatValue();
                    // Stash natives for exact restore in afterHookedMethod.
                    p.setObjectExtra("sr_live_orig", new float[] {
                            carouselValue, primaryValue, secondaryValue, targetAlpha});
                    XposedHelpers.setFloatField(carousel, "value", sync[0]);
                    XposedHelpers.setFloatField(primary, "value", primaryValue + sync[1]);
                    XposedHelpers.setFloatField(secondary, "value", secondaryValue + sync[2]);
                    if (sync[3] != 1f) {
                        XposedHelpers.callMethod(params, "setTargetAlpha",
                                targetAlpha * sync[3]);
                    }
                } catch (Throwable t) {
                    // Variant without these fields: leave the surface native (pre-fix
                    // behaviour on the running card) instead of breaking the frame.
                    p.setObjectExtra("sr_live_orig", null);
                    logThrottled("[StackedRecents] live tile sync skipped", t);
                }
            }

            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object extra = p.getObjectExtra("sr_live_orig");
                if (!(extra instanceof float[])) return;
                float[] orig = (float[]) extra;
                try {
                    Object sim = p.thisObject;
                    XposedHelpers.setFloatField(
                            XposedHelpers.getObjectField(sim, "carouselScale"), "value", orig[0]);
                    XposedHelpers.setFloatField(
                            XposedHelpers.getObjectField(sim, "taskPrimaryTranslation"),
                            "value", orig[1]);
                    XposedHelpers.setFloatField(
                            XposedHelpers.getObjectField(sim, "taskSecondaryTranslation"),
                            "value", orig[2]);
                    if (p.args != null && p.args.length >= 1 && p.args[0] != null) {
                        XposedHelpers.callMethod(p.args[0], "setTargetAlpha", orig[3]);
                    }
                } catch (Throwable t) {
                    logThrottled("[StackedRecents] live tile sync restore failed", t);
                }
            }
        });
    }

    /** True for the running task's card; false when the Launcher has no such query. */
    private static boolean isRunningTask(View task) {
        try {
            if (mIsRunningTask == null) {
                mIsRunningTask = sTaskViewClass.getMethod("isRunningTask");
            }
            return Boolean.TRUE.equals(mIsRunningTask.invoke(task));
        } catch (Throwable t) {
            return false;
        }
    }

    /** Drop the recorded live pose if it belongs to {@code task}. */
    private static void clearLivePose(View task) {
        if (sLivePoseTask == task) {
            sLivePose = null;
            sLivePoseTask = null;
        }
    }

    // ------------------------------------------------------ post-entry heal

    /**
     * Schedule the one-shot heal for this overview session. Called from every
     * update(); the decision function gates it to "entry settled + running card
     * present + not healed yet", and leaving overview (stack inactive) resets the
     * session so the next entry heals again. The delay keeps it clear of the entry
     * animation and of a swipe-up-and-hold scrub: if the amount has dropped again
     * when the runnable fires, it retries within a bounded budget instead of
     * switching mid-gesture.
     */
    private static void maybeScheduleHeal(final View recents, ViewGroup group,
            boolean active, float amount) {
        if (!active || amount < 0.5f) {
            // Leaving overview, or a new entry still animating in (fullscreenProgress
            // high): either way the next settled entry is a new session. Without the
            // amount reset, HEALED would survive into the next entry whenever no
            // inactive update() happens to run on the way out.
            HEALED.remove(recents);
            HEAL_ATTEMPTS.remove(recents);
            Runnable pending = HEAL_FRAMES.remove(recents);
            if (pending != null) recents.removeCallbacks(pending);
            return;
        }
        if (HEAL_FRAMES.containsKey(recents)) return;
        int decision = StackPose.healDecision(true, amount, runningTaskView(group) != null,
                HEALED.containsKey(recents), 0, HEAL_MAX_ATTEMPTS);
        if (decision != StackPose.HEAL_NOW) return;
        Runnable heal = new Runnable() {
            @Override public void run() {
                HEAL_FRAMES.remove(recents);
                runHeal(recents);
            }
        };
        HEAL_FRAMES.put(recents, heal);
        recents.postDelayed(heal, HEAL_DELAY_MS);
    }

    private static void runHeal(final View recents) {
        if (!(recents instanceof ViewGroup) || recents.getWindowToken() == null) return;
        ViewGroup group = (ViewGroup) recents;
        float amount;
        try {
            amount = sStackActive ? amount(recents) : 0f;
        } catch (Throwable t) {
            return;
        }
        Integer prevAttempts = HEAL_ATTEMPTS.get(recents);
        int attempts = prevAttempts == null ? 0 : prevAttempts.intValue();
        View running = runningTaskView(group);
        int decision = StackPose.healDecision(sStackActive, amount, running != null,
                HEALED.containsKey(recents), attempts, HEAL_MAX_ATTEMPTS);
        if (decision == StackPose.HEAL_RETRY) {
            HEAL_ATTEMPTS.put(recents, attempts + 1);
            Runnable retry = new Runnable() {
                @Override public void run() {
                    HEAL_FRAMES.remove(recents);
                    runHeal(recents);
                }
            };
            HEAL_FRAMES.put(recents, retry);
            recents.postDelayed(retry, HEAL_RETRY_MS);
            return;
        }
        if (decision != StackPose.HEAL_NOW) {
            // Give up for this session rather than rescheduling from every update().
            if (decision == StackPose.HEAL_GIVE_UP) HEALED.put(recents, Boolean.TRUE);
            return;
        }
        HEALED.put(recents, Boolean.TRUE);
        HEAL_ATTEMPTS.remove(recents);
        // First force every pose back onto its card (covers any native direct
        // setScale/setTranslation that bypassed the apply hooks), then end live-tile
        // mode exactly like a screenshot does: switchToScreenshot captures a fresh
        // bitmap into the thumbnail and only runs the callback after that frame is
        // drawn, then finishRecentsAnimation releases the app surface leash.
        forceReapplyPoses(recents, group);
        if (running != null && !showScreenshot(running)) {
            switchRunningTaskToScreenshot(recents, group);
        }
    }

    /** The running task's card, or null when overview was not entered from an app. */
    private static View runningTaskView(ViewGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (isTaskView(child) && isRunningTask(child)) return child;
        }
        return null;
    }

    /** True when the card already shows a snapshot instead of the live surface. */
    private static boolean showScreenshot(View task) {
        try {
            return Boolean.TRUE.equals(XposedHelpers.callMethod(task, "showScreenshot"));
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Re-compose every pose onto its card regardless of the APPLIED cache, re-sync
     * snapshot radii/outlines, and redraw. Cheap and one-shot; no IPC.
     */
    private static void forceReapplyPoses(View recents, ViewGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (isTaskView(child)) APPLIED.remove(child);
        }
        update(recents);
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (!isTaskView(child)) continue;
            float[] pose = POSE.get(child);
            if (pose != null && pose[0] != 1f) syncSnapshotRadius(child);
            child.invalidateOutline();
        }
        group.invalidate();
    }

    /**
     * RecentsView.switchToScreenshot(callback) + finishRecentsAnimation(true,
     * shouldPip=false, null), via reflection with signature fallbacks. This is the
     * native path startHome()/launchTask() use to end live-tile mode; afterwards
     * the first card is a snapshot inside the TaskView and launch goes through the
     * ordinary task-launch animation. screenshotTask() inside switchToScreenshot is
     * a single WM binder call on the main thread, the same call the native paths
     * make; it runs once per overview session, after entry has settled.
     */
    private static void switchRunningTaskToScreenshot(final View recents,
            final ViewGroup group) {
        final Runnable finish = new Runnable() {
            @Override public void run() {
                finishRecentsAnimation(recents);
                forceReapplyPoses(recents, group);
            }
        };
        try {
            Method switchMethod = null;
            for (Method m : recents.getClass().getMethods()) {
                if (!"switchToScreenshot".equals(m.getName())) continue;
                Class<?>[] params = m.getParameterTypes();
                if (params.length == 1 && params[0] == Runnable.class) {
                    switchMethod = m;
                    break;
                }
                if (params.length == 2 && params[1] == Runnable.class) switchMethod = m;
            }
            if (switchMethod == null) {
                logThrottled("[StackedRecents] switchToScreenshot unavailable; "
                        + "live tile left as-is");
                return;
            }
            if (switchMethod.getParameterTypes().length == 1) {
                switchMethod.invoke(recents, finish);
            } else {
                // (ThumbnailData, Runnable): null thumbnail = refresh existing.
                switchMethod.invoke(recents, null, finish);
            }
            XposedBridge.log("[StackedRecents] post-entry heal: switched running "
                    + "task to screenshot");
        } catch (Throwable t) {
            logThrottled("[StackedRecents] switchToScreenshot failed; "
                    + "live tile left as-is", t);
        }
    }

    private static void finishRecentsAnimation(View recents) {
        try {
            // shouldPip=false: staying in overview, no PiP user-leave hint.
            XposedHelpers.callMethod(recents, "finishRecentsAnimation",
                    true, false, null);
        } catch (Throwable t) {
            try {
                XposedHelpers.callMethod(recents, "finishRecentsAnimation",
                        true, null);
            } catch (Throwable t2) {
                logThrottled("[StackedRecents] finishRecentsAnimation failed", t2);
            }
        }
    }

    /** Restore the native alpha after the pose is gone; no-op if it was never observed. */
    private static void restoreNativeAlpha(View task) {
        float[] state = ALPHA_STATE.get(task);
        if (state == null) return;
        // Only restore if the view still carries our composed result; if the Launcher
        // has written alpha since, its value wins.
        if (task.getAlpha() != state[2]) return;
        float restored = StackPose.alphaOnClear(state);
        if (!Float.isNaN(restored)) task.setAlpha(restored);
    }

    /**
     * MultiValueAlpha.apply() ends in View.setAlpha(), which assigns absolutely. Multiplying after
     * that call lands the factor exactly once; pre-multiplying would be overwritten by the write.
     * The composition state also records the native alpha so applyPose() can push alpha
     * actively when only the pose alpha changes (see StackPose.newAlphaState()).
     */
    private static void hookMultiValueAlpha(ClassLoader cl) throws Throwable {
        Class<?> mva = XposedHelpers.findClass("com.android.launcher3.util.MultiValueAlpha", cl);
        HookTransactions.findAndHookMethod(mva, "apply", float.class, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object target = XposedHelpers.getObjectField(p.thisObject, "mTarget");
                if (!(target instanceof View)) return;
                View v = (View) target;
                // Only TaskViews carry a pose; leave every other alpha target untouched.
                if (!isTaskView(v)) return;
                float[] pose = POSE.get(target);
                float[] state = ALPHA_STATE.get(v);
                if (state == null) {
                    state = StackPose.newAlphaState();
                    ALPHA_STATE.put(v, state);
                }
                float composed = StackPose.alphaOnNativeApply(state, v.getAlpha(),
                        pose != null ? pose[2] : 1f);
                if (composed != v.getAlpha()) v.setAlpha(composed);
            }
        });
    }

    // ------------------------------------------------------ thumbnail loading

    /**
     * Pixel only treats the centre card and its immediate neighbours as visible, so
     * loadVisibleTaskData() would skip every card the stack reveals beyond that and they would
     * render empty. Widen the window to the whole list while the stack is active.
     */
    private static void hookTaskVisibility() throws Throwable {
        HookTransactions.findAndHookMethod(sRecentsViewClass, "isTaskViewVisible", sTaskViewClass,
                new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        try {
                            if (!sStackActive) return;
                            View rv = (View) p.thisObject;
                            View task = (View) p.args[0];
                            if (task.getParent() != rv) return;
                            // Everything at or after the centre card participates in the stack.
                            int distance = ((ViewGroup) rv).indexOfChild(task) - nextPage(rv);
                            p.setResult(distance >= -1);
                        } catch (Throwable ignored) {
                            // Fall through to the original implementation.
                        }
                    }
                });
    }

    private static int nextPage(View recents) {
        try {
            Object v = mGetNextPage.invoke(recents);
            return v instanceof Integer ? (Integer) v : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    // -------------------------------------------------- swipe haptic feedback

    /**
     * Swipe haptic feedback in the recents carousel.
     *
     * On the supported Launcher the swipe tick bypasses the View haptic API: PagedView's
     * onScrollChanged -> onScrollOverPageChanged -> RecentsView.vibrateForScroll() ->
     * VibratorWrapper.vibrate$1(VibrationEffect) -> system vibrator. So the switch has to cover
     * both that path (vibrateForScroll) and any haptic a view in the RecentsView subtree asks
     * for via View.performHapticFeedback.
     *
     * Default is OFF (HAPTIC_FEEDBACK_DEFAULT = 0): the module suppresses the swipe tick.
     * Setting launcher_stack_swipe_vibration = 1 restores the stock vibration.
     */
    private static void hookHapticFeedback() throws Throwable {
        XC_MethodHook suppress = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    if (sHapticFeedback) return;            // switch on: stock behaviour
                    View v = (View) p.thisObject;
                    if (inRecentsSubtree(v)) p.setResult(Boolean.FALSE);
                } catch (Throwable ignored) {
                }
            }
        };
        HookTransactions.hookAllMethods(View.class, "performHapticFeedback", suppress);

        // The recents scroll tick bypasses the View haptic API: hook the method that plays it.
        try {
            HookTransactions.findAndHookMethod(sRecentsViewClass, "vibrateForScroll",
                    new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            try {
                                if (!sHapticFeedback) p.setResult(null);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
        } catch (Throwable t) {
            // Keep the View hook working: a missing vibrateForScroll must not roll back the
            // whole group.
            XposedBridge.log("[StackedRecents] vibrateForScroll hook skipped: " + t);
        }
    }

    /** True when {@code v} is part of a RecentsView's view tree (the card carousel). */
    private static boolean inRecentsSubtree(View v) {
        View cur = v;
        for (int guard = 0; cur != null && guard < 64; guard++) {
            if (sRecentsViewClass != null && sRecentsViewClass.isInstance(cur)) return true;
            Object parent = cur.getParent();
            cur = (parent instanceof View) ? (View) parent : null;
        }
        return false;
    }

    // ------------------------------------------------ deterministic drawing order

    /**
     * Keep non-TaskView children in their original drawing slots, but draw TaskViews in
     * increasing child-index order. In Launcher RecentsView, increasing page-child index is the
     * page sequence used by nextPage()/isTaskViewVisible(); therefore a later page is submitted
     * later and is painted above an earlier page. Do not reverse the whole ViewGroup: that also
     * reverses controls/placeholders and makes the result dependent on insertion timing.
     */
    private static void hookDrawingOrder() throws Throwable {
        HookTransactions.hookAllMethods(ViewGroup.class, "getChildDrawingOrder",
                new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        final Class<?> rv = sRecentsViewClass;
                        if (rv == null || !rv.isInstance(p.thisObject) || !sStackActive) return;
                        try {
                            ViewGroup parent = (ViewGroup) p.thisObject;
                            int childCount = (Integer) p.args[0];
                            int drawingPosition = (Integer) p.args[1];
                            if (childCount <= 1 || drawingPosition < 0
                                    || drawingPosition >= childCount
                                    || childCount != parent.getChildCount()) return;

                            int[] order = DRAW_ORDER_CACHE.get(parent);
                            if (order == null || order.length != childCount) {
                                order = buildTaskDrawingOrder(parent, childCount);
                                DRAW_ORDER_CACHE.put(parent, order);
                                                    }
                            int mapped = order[drawingPosition];
                            if (mapped >= 0 && mapped < childCount) p.setResult(mapped);
                        } catch (Throwable t) {
                        }
                    }
                });
    }

    /**
     * Mapping is indexed by drawing position and contains the actual child index to draw.
     * Task slots are replaced by TaskView child indexes in ascending order. Non-task slots stay
     * untouched, so buttons and placeholders are not accidentally promoted/demoted as cards.
     */
    /**
     * Draw order that reverses the TaskViews while leaving every other child in place.
     *
     * The task slots are collected in child order and then filled back to front, so the last
     * TaskView is drawn first and the first TaskView is drawn last - i.e. the newer card covers
     * the older one, which is what the ArkUI tree gets from `childCount - drawingPosition - 1`.
     * ClearAllButton / AddDesktopButton keep their own slot so reversing the stack cannot move
     * Launcher chrome underneath or on top of the cards.
     */
    private static void refreshDrawingOrderCache(ViewGroup parent) {
        int count = parent.getChildCount();
        long signature = 0xcbf29ce484222325L;
        for (int i = 0; i < count; i++) {
            signature ^= System.identityHashCode(parent.getChildAt(i));
            signature *= 0x100000001b3L;
        }
        Long previous = DRAW_ORDER_CHILD_SIGNATURES.get(parent);
        if (previous != null && previous.longValue() == signature
                && DRAW_ORDER_CACHE.containsKey(parent)) return;
        int[] order = buildTaskDrawingOrder(parent, count);
        DRAW_ORDER_CACHE.put(parent, order);
        DRAW_ORDER_CHILD_SIGNATURES.put(parent, signature);
    }

    private static int[] buildTaskDrawingOrder(ViewGroup parent, int childCount) {
        boolean[] taskMask = new boolean[childCount];
        for (int i = 0; i < childCount; i++) {
            taskMask[i] = isTaskView(parent.getChildAt(i));
        }
        return TaskDrawingOrder.build(taskMask);
    }



    /** Enable custom child drawing order, idempotently and without re-allocating. */
    private static void ensureDrawingOrderEnabled(View recents) {
        if (!(recents instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) recents;
        try {
            if (sDrawingOrderEnabled == null) {
                sDrawingOrderEnabled = ViewGroup.class.getDeclaredMethod(
                        "isChildrenDrawingOrderEnabled");
                sDrawingOrderEnabled.setAccessible(true);
            }
            if (Boolean.TRUE.equals(sDrawingOrderEnabled.invoke(group))) return;
        } catch (Throwable ignored) {
            // Fall through and just call the setter.
        }
        try {
            XposedHelpers.callMethod(group, "setChildrenDrawingOrderEnabled", true);
        } catch (Throwable ignored) {
            // Nothing to fall back to: the stack still renders, just in plain child order.
        }
    }

    private static Method sDrawingOrderEnabled;



    // ------------------------------------------------------------- preference

    private static void readPrefs(View recents, boolean force) {
        Context ctx = recents.getContext();
        long now = System.currentTimeMillis();
        // LauncherSettings.get() is memory-only now (background refresh), so this gate
        // only throttles field copying; 250 ms keeps a settings change landing ~1 s.
        if (!force && now - sLastPrefRead < 250L) return;
        sLastPrefRead = now;
        try {
            LauncherSettings s = LauncherSettings.get(ctx);
            sEnabled = s.stackEnabled;
            sSpacing = bound(s.stackSpacingPercent / 100f, 0.05f, 0.80f);
            sScaleStep = bound(s.stackScaleStepPermille / 1000f, 0.001f, 0.10f);
            sHapticFeedback = s.hapticFeedback;
        } catch (Throwable t) {
            sEnabled = true;
        }
        // Optional PLE-derived tweaks (screenshot button / selection). Read on the same 1 s
        // cadence; cheap (two Settings reads, no view work unless a state change is needed).
        RecentsExtras.readPrefs(ctx, recents);
    }

    // ---------------------------------------------------------------- geometry

    /** Port of RecentsView.updateStackedTaskTransforms(). */
    private static void update(View recents) {
        if (!(recents instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) recents;

        // Until the pose loop has run, a failure means the cards may still carry poses from
        // an earlier frame; the catch below clears them instead of leaving stale stack
        // transforms on screen (fail closed).
        boolean posesRefreshed = false;
        try {
            readPrefs(recents, false);
            // Rebuild once in the update/layout path. getChildDrawingOrder() then performs only
            // an array lookup for each drawing slot.
            DRAW_ORDER_CACHE.put(group, buildTaskDrawingOrder(group, group.getChildCount()));

            boolean active = sEnabled && isEligible(recents);
            // Dock is only visible while this module's stacked overview is active. It is hosted
            // outside RecentsView, so this cannot affect TaskView drawing order or transforms.
            RecentsDock.onRecentsUpdated(recents, active);
            boolean wasActive = sStackActive;
            sStackActive = active;
            if (active != wasActive) {
            }

            final StackOrientation orientation = orientationFor(recents);
            if (orientation == null) {
                // Unknown/absent orientation handler (e.g. renamed in a new Launcher build):
                // fail closed. Clear every pose back to the native layout instead of
                // dereferencing null in primaryScroll() and leaving the old stack transforms
                // stuck on the cards forever.
                if (clearAllPoses(group)) {
                    logThrottled("[StackedRecents] unknown orientation handler; "
                            + "cleared stack poses");
                }
                return;
            }
            final int scroll = primaryScroll(recents, orientation);

            // The task list changed (a card was dismissed): open/refresh the reflow window so the
            // settle absorber does not treat the re-layout as jitter (see openReflow()).
            final int taskCount = trackTaskCount(recents, group);

            /*
             * Reject a scroll offset that cannot belong to this layout.
             *
             * When the axis changes, the pager keeps the old axis' offset for a frame or two:
             * leaving landscape leaves scrollX at the landscape scrollY value (measured: 23212
             * for a portrait list whose whole content is ~10563). Every card then reports a huge
             * negative offset and the stack explodes. Wait for the value to become plausible
             * instead of computing from it.
             */
            if (!scrollPlausible(group, orientation, scroll) && !inReflow(recents)) {
                return;
            }

            final float amount = active ? amount(recents) : 0f;
            boolean changed = false;
            boolean directionMiss = false;
            boolean needsSettleFrame = false;
            // During a reflow the layout jump is real motion: never let CardSettle hold it.
            final boolean flinging = isFlinging(recents) || inReflow(recents);
            java.util.Set<Integer> live = new java.util.HashSet<>();

            // Children are pages, so the child index is what getScrollForPage() expects.
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (!isTaskView(child)) continue;
                int[] ids = taskIds(child);
                if (ids != null) {
                    for (int id : ids) live.add(id);
                }
                int poseResult = 0;
                try {
                    poseResult = applyPose(child, i, scroll, amount, flinging, orientation);
                } catch (Throwable t) {
                    // Isolate the failure to this card: log it, drop its pose back to the
                    // native layout, and keep processing the remaining cards instead of
                    // aborting the frame with half the stack stale.
                    logThrottled("[StackedRecents] applyPose failed for one card; "
                            + "pose cleared", t);
                    try {
                        if (clearPose(child)) changed = true;
                    } catch (Throwable t2) {
                        logThrottled("[StackedRecents] clearPose failed after applyPose "
                                + "failure", t2);
                    }
                }
                if ((poseResult & POSE_CHANGED) != 0) changed = true;
                if ((poseResult & POSE_DIRECTION_MISS) != 0) directionMiss = true;
                CardSettle cardSettle = SETTLE.get(child);
                if (cardSettle != null && cardSettle.isSettling()) needsSettleFrame = true;
            }
            posesRefreshed = true;
            /*
             * Direction-miss accounting, once per update() frame for this RecentsView (not once
             * per card). applyPose() has already cleared the stale poses; with more than one
             * task the layout may still settle (rotation, a card mid-layout), so retry on the
             * next animation frame through the settle-frame mechanism. The retry is bounded:
             * after DIRECTION_MISS_LIMIT consecutive miss frames no further frame is scheduled
             * until a measurable frame resets the count, so this cannot loop forever. A single
             * task has no measurable direction by definition and its pose is already cleared,
             * so it never schedules a retry.
             */
            if (directionMiss && taskCount > 1) {
                Integer prevMisses = DIRECTION_MISSES.get(recents);
                int misses = (prevMisses == null ? 0 : prevMisses.intValue()) + 1;
                DIRECTION_MISSES.put(recents, misses);
                if (misses <= DIRECTION_MISS_LIMIT) needsSettleFrame = true;
            } else {
                DIRECTION_MISSES.remove(recents);
            }
            // A task can disappear with its TaskView recycled, which never reaches clearPose().
            LaunchAlign.retainAll(live);
            // A pose that changed without the frame being redrawn would only show up one frame
            // later (the card "jumps" then catches up) - invalidate whenever the loop saw a
            // change, and also while the reflow settles so the last absorbed value is painted.
            maybeScheduleHeal(recents, group, active, amount);
            if (changed || inReflow(recents)) group.invalidate();
            if (needsSettleFrame) scheduleSettleFrame(recents);
            else cancelSettleFrame(recents);
        } catch (Throwable t) {
            // A pre-loop step (readPrefs, isEligible, amount, ...) failed: the poses on the
            // cards are from an earlier frame and may no longer match reality. Clear them
            // rather than silently keeping a stale stack. Once the loop has run the poses
            // are fresh, so a late failure (invalidate/scheduling) leaves them alone.
            logThrottled("[StackedRecents] update failed", t);
            if (!posesRefreshed) clearAllPoses(group);
        }
    }

    /** Clear every TaskView pose in the group; returns true if any card actually changed. */
    private static boolean clearAllPoses(ViewGroup group) {
        boolean changed = false;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (!isTaskView(child)) continue;
            try {
                if (clearPose(child)) changed = true;
            } catch (Throwable t) {
                logThrottled("[StackedRecents] clearPose failed while clearing all poses", t);
            }
        }
        // clearPose() unpublishes per card, but a card whose task ids cannot be read would
        // keep its launch-alignment entry; drop them all.
        try {
            LaunchAlign.retainAll(java.util.Collections.<Integer>emptySet());
        } catch (Throwable t) {
            logThrottled("[StackedRecents] LaunchAlign.retainAll failed", t);
        }
        if (changed) group.invalidate();
        return changed;
    }

    /** Last update-failure log time; failures repeat every frame, so log at most this often. */
    private static long sLastFailureLogAt;
    private static final long FAILURE_LOG_INTERVAL_MS = 30000L;

    private static void logThrottled(String message) {
        logThrottled(message, null);
    }

    private static void logThrottled(String message, Throwable t) {
        long now = SystemClock.uptimeMillis();
        if (sLastFailureLogAt != 0 && now - sLastFailureLogAt < FAILURE_LOG_INTERVAL_MS) return;
        sLastFailureLogAt = now;
        XposedBridge.log(message);
        if (t != null) XposedBridge.log(t);
    }

    /** Open (or extend) the reflow window for a RecentsView. */
    private static void openReflow(View recents) {
        long until = SystemClock.uptimeMillis() + REFLOW_WINDOW_MS;
        Long prev = REFLOW_UNTIL.get(recents);
        if (prev == null || prev.longValue() < until) REFLOW_UNTIL.put(recents, until);
    }

    /** True while a RecentsView is re-laying out after a task list change. */
    private static boolean inReflow(View recents) {
        Long until = REFLOW_UNTIL.get(recents);
        if (until == null) return false;
        if (SystemClock.uptimeMillis() > until.longValue()) {
            REFLOW_UNTIL.remove(recents);
            return false;
        }
        return true;
    }

    /**
     * Watch the TaskView count. A change means a card was added or dismissed: open the reflow
     * window (onViewRemoved normally does it first; this covers the add / recycle paths too).
     */
    /** Returns the current TaskView count. */
    private static int trackTaskCount(View recents, ViewGroup group) {
        int count = 0;
        for (int i = 0; i < group.getChildCount(); i++) {
            if (isTaskView(group.getChildAt(i))) count++;
        }
        Integer prev = LAST_TASK_COUNT.get(recents);
        if (prev != null && prev.intValue() != count) openReflow(recents);
        LAST_TASK_COUNT.put(recents, count);
        return count;
    }

    private static void scheduleSettleFrame(final View recents) {
        if (SETTLE_FRAMES.containsKey(recents)) return;
        Runnable frame = new Runnable() {
            @Override public void run() {
                SETTLE_FRAMES.remove(recents);
                if (recents.getWindowToken() != null) update(recents);
            }
        };
        SETTLE_FRAMES.put(recents, frame);
        recents.postOnAnimation(frame);
    }

    private static void cancelSettleFrame(View recents) {
        if (recents instanceof ViewGroup) {
            DRAW_ORDER_CACHE.remove((ViewGroup) recents);
            DRAW_ORDER_CHILD_SIGNATURES.remove((ViewGroup) recents);
        }
        Runnable frame = SETTLE_FRAMES.remove(recents);
        if (frame != null) recents.removeCallbacks(frame);
    }

    private static boolean sStackActive;

    /**
     * True when {@code scroll} lies within the range the laid-out pages actually occupy.
     *
     * Tolerance is one page, because the pager legitimately over-scrolls by up to a page at the
     * ends. Anything further out is a stale offset from the other axis.
     */
    private static boolean scrollPlausible(ViewGroup group, StackOrientation orientation,
            int scroll) {
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        int pages = 0;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (!isTaskView(child) || child.getWidth() == 0) continue;
            int start = (int) orientation.primaryStart(child.getLeft(), child.getTop());
            min = Math.min(min, start);
            max = Math.max(max, start);
            pages++;
        }
        if (pages < 2) return true;                 // nothing to validate against

        // Spacing between consecutive pages, derived from the laid-out positions themselves so
        // this works for any primary size and does not depend on getPageSpacing().
        int page = Math.max(1, Math.abs(max - min) / Math.max(1, pages - 1));
        return scroll >= min - page && scroll <= max + page;
    }
    /**
     * Consecutive update() frames where the primary axis could not be measured, per
     * RecentsView; counted once per frame in update(), not once per card. See applyPose().
     */
    private static final Map<View, Integer> DIRECTION_MISSES = new WeakHashMap<>();
    /** Roughly two seconds of frames; enough for a rotation to settle, short enough to recover. */
    private static final int DIRECTION_MISS_LIMIT = 120;
    /** applyPose() result bits. */
    private static final int POSE_CHANGED = 1;
    private static final int POSE_DIRECTION_MISS = 2;
    /** Last orientation log line, so the state is reported once instead of every frame. */
    private static String sLastOrientationLog;


    /** Same gating as the ArkUI patch, with the DeviceProfile tablet check replaced. */
    private static boolean isEligible(View recents) throws Throwable {
        if ((boolean) mShowAsGrid.invoke(recents)) return false;
        if ((boolean) mIsSplitSelectionActive.invoke(recents)) return false;

        Configuration c = recents.getResources().getConfiguration();
        if (c.smallestScreenWidthDp >= 600) return false;   // tablet: preserve the original exclusion

        StackOrientation orientation = orientationFor(recents);
        if (orientation == null) return false;              // unknown handler: fail closed

        /*
         * Trust the handler; do not gate on Configuration.orientation.
         *
         * A native-landscape app rotates the display but the Launcher process keeps its portrait
         * Configuration, so `matchesConfiguration` is false for the whole session in landscape.
         * Gating on it left only the 500 ms grace window, which resets on every handler change -
         * that made the stack flicker off in landscape. The handler already names the axis the
         * pager is actually built on, so it is the only reliable signal here.
         */
        return true;
    }


    private static StackOrientation orientationFor(View recents) {
        try {
            Object handler = mGetPagedOrientationHandler.invoke(recents);
            return handler == null ? null
                    : StackOrientation.fromHandlerClassName(handler.getClass().getName());
        } catch (Throwable t) {
            return null;
        }
    }

    /** Port of getStackedTaskTransformAmount(): (1 - fullscreen) * (1 - grid) * (1 - modal). */
    private static float amount(View recents) throws Throwable {
        float fullscreen = (float) fFullscreenProgress.get(recents);
        float grid = (float) fGridProgress.get(recents);
        float modal = (float) fTaskModalness.get(recents);
        return (1f - bound(fullscreen, 0f, 1f)) * (1f - grid) * (1f - modal);
    }

    /**
     * Port of updateStackedTaskTransform(). Returns POSE_CHANGED when the pose changed, plus
     * POSE_DIRECTION_MISS when no page direction could be measured for this card.
     */
    private static int applyPose(View task, int index, int scroll, float amount,
            boolean flinging, StackOrientation orientation) throws Throwable {
        if (amount == 0f || orientation == null
                || orientation.primarySize(task.getWidth(), task.getHeight()) <= 0f
                || !(boolean) mIsPageScrollsInitialized.invoke(task.getParent())) {
            return clearPose(task) ? POSE_CHANGED : 0;
        }

        ViewGroup parent = (ViewGroup) task.getParent();
        int pageSpacing = (int) mGetPageSpacing.invoke(parent);
        // Use the actual page-scroll progression for this handler/layout. This handles RTL and
        // both landscape rotations without confusing dismiss-gesture direction with page order.
        float direction = pageDirection(parent, index, orientation);
        /*
         * direction == 0 means no ordering can be measured: a single card, or neighbours not
         * laid out yet (typically the frames right after a rotation). Computing a pose from
         * identical offsets is meaningless, and keeping the previous pose is worse - a card
         * left alone in the list would carry its stacked scale/translation forever. Clear the
         * pose back to the native layout and let update() schedule a bounded retry frame while
         * more than one task remains, so the stack returns as soon as layout settles.
         */
        if (direction == 0f) {
            return (clearPose(task) ? POSE_CHANGED : 0) | POSE_DIRECTION_MISS;
        }
        // Reflow is expressed in carousel pages; keeping the dismissal offset in the same space
        // stops cards from drifting by a whole page.
        float dismiss = dismissTranslation(task);

        // Offset on the same axis as the scroll value, taken from the laid-out child position.
        float natural = orientation.primaryStart(task.getLeft(), task.getTop()) + dismiss - scroll;
        float offset = natural;

        // Absorb layout jumps before they reach the geometry. Without this a card sitting on a
        // geometry boundary flips between two poses every frame while the carousel settles.
        CardSettle settle = SETTLE.get(task);
        if (settle == null) {
            settle = new CardSettle();
            SETTLE.put(task, settle);
        }
        float primarySize = orientation.primarySize(task.getWidth(), task.getHeight());
        if (flinging) {
            // Real motion (fling, or a reflow after a task was dismissed): drop anything that was
            // absorbed earlier and take the current layout as the new baseline, so the residual
            // cannot decay back and pull the card backwards.
            settle.snap(natural);
        } else {
            settle.update(natural, offset, primarySize + pageSpacing, false,
                    SystemClock.uptimeMillis());
        }
        // Do not add distanceResidual here: natural and offset are currently the same signal,
        // so the jump is carried by the single positionResidual below.
        //
        // The residual goes into the offset fed to the geometry, restoring the pre-jump offset
        // so scale and stacked position are computed as if the jump had not happened.
        // applyPositionResidual() then anchors the translation: the rendered position is
        // natural + translation, and natural has already jumped, so without the anchor the
        // card would still move by the full jump. (Adding the residual to a pose computed
        // from the raw offset instead would compensate the jump twice, because that pose's
        // translation already cancels most of it.)
        float residual = settle.positionResidual();
        // The reference geometry classifies cards by centre distance from the viewport
        // centre, so it needs the RecentsView's own extent along the pager axis.
        float viewportSize = orientation.primarySize(parent.getWidth(), parent.getHeight());
        float[] pose = StackPose.compute(primarySize, pageSpacing, offset + residual, direction,
                amount, sSpacing, sScaleStep, viewportSize);
        StackPose.applyPositionResidual(pose, residual);

        boolean axisSwitched = false;
        float[] current = POSE.get(task);
        if (current != null && (int) current[3] != orientation.axis()) {
            /*
             * Axis changed since the last pose. The offset the previous axis wrote is still on the
             * view: applyTranslationX() only rewrites translationX, so a landscape pose would
             * leave translationY behind and shift the card vertically in portrait. Clear both
             * axes from native values before applying the new pose.
             */
            POSE.remove(task);
            APPLIED.remove(task);
            XposedHelpers.callMethod(task, "applyTranslationX");
            XposedHelpers.callMethod(task, "applyTranslationY");
            current = null;
            axisSwitched = true;
        }
        if (current == null) {
            current = new float[] {1f, 0f, 1f, orientation.axis()};
            POSE.put(task, current);
        }
        float[] applied = APPLIED.get(task);
        boolean changed = axisSwitched || applied == null
                || applied[0] != pose[0] || applied[1] != pose[1] || applied[2] != pose[2]
                || applied[3] != orientation.axis();
        current[0] = pose[0];
        current[1] = pose[1];
        current[2] = pose[2];
        current[3] = orientation.axis();
        // TaskView instances are recycled. Refresh task-id publication even when the visual pose
        // is unchanged, otherwise a newly assigned task can inherit no launch-origin mapping.
        publishToLaunch(task, pose[0], pose[1], orientation.axis());
        // Record the running task's pose for live-tile sync (see hookLiveTile). The
        // centre is the native rendered centre: laid-out start - scroll + native
        // translation (view translation minus the previously applied pose part).
        if (isRunningTask(task)) {
            float prevPoseTranslation = applied != null
                    && (int) applied[3] == orientation.axis() ? applied[1] : 0f;
            float nativePrimaryTranslation = orientation.primaryStart(
                    task.getTranslationX(), task.getTranslationY()) - prevPoseTranslation;
            float centrePrimary = orientation.primaryStart(task.getLeft(), task.getTop())
                    - scroll + nativePrimaryTranslation + primarySize / 2f;
            boolean axisX = orientation.axis() == StackOrientation.AXIS_X;
            float centreSecondary = (axisX ? task.getTop() : task.getLeft())
                    + (axisX ? task.getTranslationY() : task.getTranslationX())
                    + (axisX ? task.getHeight() : task.getWidth()) / 2f;
            sLivePose = new float[] {pose[0], pose[1], pose[2],
                    centrePrimary, centreSecondary, orientation.axis()};
            sLivePoseTask = task;
        } else {
            clearLivePose(task);
        }
        // Push alpha actively when the pose alpha changed: the MultiValueAlpha hook only
        // runs when the Launcher recomputes its own alpha channels, so without this the
        // view keeps the alpha of wherever the card was when that last happened.
        if (applied == null || applied[2] != pose[2]) {
            float[] alphaState = ALPHA_STATE.get(task);
            if (alphaState != null) {
                float composed = StackPose.alphaOnPoseChange(alphaState, pose[2]);
                if (!Float.isNaN(composed) && composed != task.getAlpha()) {
                    task.setAlpha(composed);
                }
            }
        }
        if (!changed) return 0;

        APPLIED.put(task, new float[] {pose[0], pose[1], pose[2], orientation.axis()});

        // Re-run the matching native apply method so the pose lands in the current axis.
        XposedHelpers.callMethod(task, "applyScale");
        XposedHelpers.callMethod(task, orientation.axis() == StackOrientation.AXIS_X
                ? "applyTranslationX" : "applyTranslationY");
        return POSE_CHANGED;
    }

    private static boolean clearPose(View task) {
        clearLivePose(task);
        APPLIED.remove(task);
        CardSettle settle = SETTLE.remove(task);
        if (settle != null) settle.reset();
        unpublishFromLaunch(task);
        if (POSE.remove(task) == null) return false;
        // POSE is already removed, so these restore only native values. This also prevents
        // stale translation when a TaskView is reused after a rotation. Each restore is
        // attempted even if another throws: POSE is gone either way, so a later clearPose()
        // would return false above and never retry a skipped restore.
        applyNative(task, "applyScale");
        applyNative(task, "applyTranslationX");
        applyNative(task, "applyTranslationY");
        restoreNativeAlpha(task);
        task.invalidateOutline();
        return true;
    }

    private static void applyNative(View task, String method) {
        try {
            XposedHelpers.callMethod(task, method);
        } catch (Throwable t) {
            logThrottled("[StackedRecents] " + method + " failed while clearing pose", t);
        }
    }

    /** Hand the card's pose to the launch simulator, keyed by every task id it holds. */
    private static void publishToLaunch(View task, float scale, float primaryTranslation, int axis) {
        int[] ids = taskIds(task);
        if (ids == null) return;
        for (int id : ids) LaunchAlign.publish(id, scale, primaryTranslation, axis);
    }

    private static void unpublishFromLaunch(View task) {
        int[] ids = taskIds(task);
        if (ids == null) return;
        for (int id : ids) LaunchAlign.clear(id);
    }

    private static int[] taskIds(View task) {
        try {
            Object v = XposedHelpers.callMethod(task, "getTaskIds");
            return v instanceof int[] ? (int[]) v : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * True while the pager is still scrolling. Real motion must not be absorbed as a jump, so the
     * settle logic is disabled in that case.
     */
    private static boolean isFlinging(View recents) {
        try {
            Object scroller = XposedHelpers.getObjectField(recents, "mScroller");
            if (scroller == null) return false;
            Object finished = XposedHelpers.callMethod(scroller, "isFinished");
            return Boolean.FALSE.equals(finished);
        } catch (Throwable t) {
            return false;
        }
    }

    private static float dismissTranslation(View task) {
        try {
            Object prop = XposedHelpers.callMethod(task, "getPrimaryDismissTranslationProperty");
            Object value = XposedHelpers.callMethod(prop, "get", task);
            return value instanceof Float ? (Float) value : 0f;
        } catch (Throwable t) {
            return 0f;
        }
    }

    /**
     * Sign that turns a primary-axis offset into "how many pages behind the front card".
     *
     * The offset is already a real laid-out distance, so this only has to answer which way the
     * index grows on screen. It is read from the children themselves, never from RTL or the
     * handler: those describe intent, while getLeft()/getTop() describe what actually happened.
     *
     * A whole-page fallback would flip the stack the moment the children are not laid out yet
     * (all starts equal), which is exactly what made the layout look mirrored after a restart.
     * Instead the search widens to any pair of children that differ, and only when no pair differs
     * at all does it give up and leave the cards unstacked.
     */
    private static float pageDirection(ViewGroup parent, int index,
            StackOrientation orientation) {
        try {
            // A RecentsView child is not necessarily a TaskView: ClearAllButton and
            // AddDesktopButton sit in the same child list. Their getLeft() is 0, so comparing
            // against one produced a sign that happened to look right only while the special
            // child was at the far end. Compare TaskViews only.
            View self = parent.getChildAt(index);
            // A child that has not been laid out reports getLeft()/getTop() == 0, which is not
            // a position: comparing against it can flip the sign for a frame (a new card
            // joining mirrors the stack). Only laid-out cards with a real primary size count,
            // for self and for the neighbour alike; otherwise give up (0) and let the caller
            // clear the pose and retry once layout settles.
            if (!isTaskView(self) || !isLaidOutOnAxis(self, orientation)) return 0f;
            int here = primaryStartOf(parent, index, orientation);

            int count = parent.getChildCount();
            // Nearest TaskView neighbours first, then widen: a page added during a load may not
            // be laid out yet, and only laid-out cards carry a meaningful start.
            for (int step = 1; step < count; step++) {
                int ahead = index + step;
                if (ahead < count && isTaskView(parent.getChildAt(ahead))
                        && isLaidOutOnAxis(parent.getChildAt(ahead), orientation)) {
                    int other = primaryStartOf(parent, ahead, orientation);
                    if (other != here) return other > here ? 1f : -1f;
                }
                int behind = index - step;
                if (behind >= 0 && isTaskView(parent.getChildAt(behind))
                        && isLaidOutOnAxis(parent.getChildAt(behind), orientation)) {
                    int other = primaryStartOf(parent, behind, orientation);
                    if (other != here) return other > here ? -1f : 1f;
                }
            }
        } catch (Throwable ignored) {
            // Fall through: without a measurable pair the cards simply do not stack.
        }
        return 0f;
    }

    /** True when the card has been laid out with a non-zero extent on the primary axis. */
    private static boolean isLaidOutOnAxis(View child, StackOrientation orientation) {
        return child.isLaidOut()
                && orientation.primarySize(child.getWidth(), child.getHeight()) > 0f;
    }

    /** Laid-out start of the page at {@code index} on the handler's primary axis. */
    private static int primaryStartOf(ViewGroup parent, int index, StackOrientation orientation) {
        if (index < 0 || index >= parent.getChildCount()) return 0;
        View child = parent.getChildAt(index);
        return (int) orientation.primaryStart(child.getLeft(), child.getTop());
    }

    /**
     * Scroll offset on the axis the stack uses. Reads scrollX or scrollY according to the handler
     * family, so it always matches the axis that primaryStart() reports.
     */
    private static int primaryScroll(View recents, StackOrientation orientation) {
        return (int) orientation.primaryScroll(recents.getScrollX(), recents.getScrollY());
    }

    private static boolean isRtl(View recents) {
        try {
            return fIsRtl != null && (boolean) fIsRtl.get(recents);
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isTaskView(View v) {
        return sTaskViewClass != null && sTaskViewClass.isInstance(v);
    }

    /** True while the TaskView still belongs to a RecentsView child list. */
    private static boolean isInRecents(View task) {
        if (sRecentsViewClass == null) return false;
        Object parent = task.getParent();
        if (parent == null || !sRecentsViewClass.isInstance(parent)) return false;
        return ((ViewGroup) parent).indexOfChild(task) >= 0;
    }

    private static float bound(float v, float min, float max) {
        return v < min ? min : (v > max ? max : v);
    }
}
