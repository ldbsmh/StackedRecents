/*
 * Recents Extras for Pixel Launcher — ported from PixelLauncherEnhanced (GPL-3.0)
 *
 * Two optional tweaks for Pixel Launcher's Recents overview:
 *
 *   1. "Remove screenshot button"  (launcher_stack_popup_remove_screenshot)
 *        Hides the screenshot button (id `action_screenshot`) in the overview actions row.
 *
 *   2. "Disable selection"         (launcher_stack_popup_disable_selection)
 *        Hides the select button (id `action_select`) AND turns off image/text selection on the
 *        task previews (TaskOverlay.initOverlay(..., isAllowed=true) is pre-empted to `false`).
 *
 * Both switches live in Settings.System (readable without any permission), same as the stack
 * parameters, so they can be toggled without a settings UI:
 *   adb shell settings put system launcher_stack_popup_remove_screenshot 1
 *   adb shell settings put system launcher_stack_popup_disable_selection 1
 *
 * All hooks are optional: a missing method here must not take the core stack down, so every hook
 * is installed in its own transaction and failures are swallowed (see install()).
 */
package com.arkui.stackedrecents;

import android.content.res.Resources;
import android.view.View;
import android.view.ViewTreeObserver;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

final class RecentsExtras {
    /** Settings.System keys (same naming scheme as the stack settings). */
    static final String KEY_REMOVE_SCREENSHOT = "launcher_stack_popup_remove_screenshot";
    static final String KEY_DISABLE_SELECTION = "launcher_stack_popup_disable_selection";

    /** How we tag a hidden button so we can restore it when the switch is turned off. */
    private static final String FIELD_FORCE_HIDDEN = "srForceHidden";
    private static final String FIELD_STOCK_VISIBILITY = "srStockVisibility";
    private static final String FIELD_HIDE_LISTENER = "srHideListener";
    private static final String FIELD_ATTACH_LISTENER = "srAttachListener";

    private static volatile boolean sRemoveScreenshot;
    private static volatile boolean sDisableSelection;

    /** The view we installed the hide-listener on. Weak so a recycled view cannot leak. */
    private static WeakReference<View> sHiddenScreenshot = new WeakReference<>(null);
    private static WeakReference<View> sHiddenSelect = new WeakReference<>(null);

    /**
     * Overlay classes already hooked, to avoid stacking duplicate hooks. A class is added
     * only after at least one of its initOverlay methods was hooked successfully; if every
     * attempt failed the class stays unmarked so the next constructed instance retries.
     * Also the lock guarding sOverlayHooks.
     */
    private static final Set<Class<?>> sHookedOverlayClasses = new HashSet<>();

    /**
     * Unhook handles for the runtime-registered initOverlay hooks, per overlay class.
     * These are registered from a constructor callback, where no install transaction
     * exists, so they cannot join HookTransactions; this registry owns them instead and
     * releaseOverlayHooks() (called from HookTransactions.unhookAllCommitted()) removes
     * them and clears the markers above.
     */
    private static final Map<Class<?>, List<XC_MethodHook.Unhook>> sOverlayHooks = new HashMap<>();

    /** Log an initOverlay hook failure once, not on every overlay construction. */
    private static boolean sOverlayHookFailureLogged;

    private RecentsExtras() {}

    // ------------------------------------------------------------------ setup

    /**
     * Installs the two optional tweaks. Never throws: each opens its own transaction, so a
     * failure in one rolls back only that tweak, is logged, and leaves the other (and the
     * core stack) untouched.
     *
     * Must be called outside any HookTransactions transaction (transactions do not nest);
     * StackGeometry.install() calls it that way.
     */
    static void install(ClassLoader cl) {
        installTweak("RECENTS_EXTRAS_DISABLE_SELECTION", cl, TWEAK_DISABLE_SELECTION);
        installTweak("RECENTS_EXTRAS_OVERVIEW_ACTIONS_INFLATE", cl, TWEAK_ACTIONS_INFLATE);
        // There is deliberately no onAttachedToWindow hook tweak. OverviewActionsView
        // does not override it on the target build (it is inherited from View), and
        // findAndHookMethod resolves declared methods only, so that hook threw
        // NoSuchMethodError on every launcher start (2026-12-27 device log). Hooking
        // View.onAttachedToWindow instead would fire for every view in the launcher
        // process. Re-attach handling now lives in bindOverviewActions(): the first
        // bind (inflate hook or lazy discovery) registers an
        // OnAttachStateChangeListener on the actions view itself, which rebinds and
        // re-applies visibility on every later attach, scoped to that one view.
        // Dock setup is independent and has no required native hook signatures.
        try {
            RecentsDock.install(cl);
        } catch (Throwable t) {
            XposedBridge.log("[StackedRecents][RecentsDock] INSTALL_FAILED " + t);
        }
    }

    private static final int TWEAK_DISABLE_SELECTION = 0;
    private static final int TWEAK_ACTIONS_INFLATE = 1;

    private static void installTweak(String name, ClassLoader cl, int tweak) {
        HookTransactions.Transaction transaction = HookTransactions.begin(name);
        try {
            if (tweak == TWEAK_DISABLE_SELECTION) hookDisableSelection(cl);
            else hookOverviewActions(cl);
            transaction.commit();
        } catch (Throwable t) {
            transaction.rollback();
            if (isExpectedMissingTarget(t)) {
                // The target class/method simply is not in this launcher build. That
                // is an expected variant, not a failure worth a stack trace in the
                // module log on every start; one warning line names what was absent.
                XposedBridge.log("[StackedRecents] " + name
                        + " target absent in this launcher build, tweak skipped: " + t);
            } else {
                XposedBridge.log("[StackedRecents] " + name + " install failed, tweak skipped");
                XposedBridge.log(t);
            }
        }
    }

    /**
     * True when the failure is just "this launcher build does not have that
     * class/method/field" — an expected variant for optional tweaks. Anything else
     * (transaction misuse, hook registration blowing up, ...) keeps its stack trace.
     */
    static boolean isExpectedMissingTarget(Throwable t) {
        for (Throwable cur = t; cur != null; cur = cur.getCause()) {
            if (cur instanceof NoSuchMethodError
                    || cur instanceof NoSuchFieldError
                    || cur instanceof NoClassDefFoundError
                    || cur instanceof ClassNotFoundException
                    || cur instanceof XposedHelpers.ClassNotFoundError) {
                return true;
            }
            if (cur.getCause() == cur) break;
        }
        return false;
    }

    /**
     * Remove every runtime-registered initOverlay hook and clear the hooked-class markers,
     * so a later install starts from a clean slate. Called from
     * HookTransactions.unhookAllCommitted() alongside the committed install hooks.
     */
    static void releaseOverlayHooks() {
        synchronized (sHookedOverlayClasses) {
            for (List<XC_MethodHook.Unhook> hooks : sOverlayHooks.values()) {
                for (XC_MethodHook.Unhook hook : hooks) {
                    try {
                        hook.unhook();
                    } catch (Throwable t) {
                    }
                }
            }
            sOverlayHooks.clear();
            sHookedOverlayClasses.clear();
        }
    }

    /** Read the two switches. Called on every update() (same cadence as stack prefs). */
    static void readPrefs(android.content.Context ctx) {
        readPrefs(ctx, null);
    }

    /**
     * As above, plus lazy button discovery from the RecentsView hierarchy. The inflate
     * hook binds the buttons when the actions row is created, but an actions view that
     * was already inflated before this module installed (cold boot) never re-fires it.
     * Searching from the recents root (same id lookup the Dock uses) binds them on the
     * first overview update instead; that first bind also registers the attach-state
     * listener that covers later re-attaches (see bindOverviewActions).
     */
    static void readPrefs(android.content.Context ctx, View recents) {
        try {
            LauncherSettings s = LauncherSettings.get(ctx);
            sRemoveScreenshot = s.hideScreenshot;
            sDisableSelection = s.disableSelection;
        } catch (Throwable ignored) {
            sRemoveScreenshot = false;
            sDisableSelection = false;
        }
        if (recents != null && (sRemoveScreenshot || sDisableSelection)
                && (sHiddenScreenshot.get() == null || sHiddenSelect.get() == null)) {
            bindFromRecents(recents);
        }
        applyVisibility();
    }

    /** Find overview_actions_view from the recents root and bind its buttons. */
    private static void bindFromRecents(View recents) {
        try {
            View root = recents;
            while (root.getParent() instanceof View) root = (View) root.getParent();
            View actions = findViewById(root, "overview_actions_view");
            if (actions != null) bindOverviewActions(actions);
        } catch (Throwable ignored) {}
    }

    // --------------------------------------------------------- 1. disable selection (hook)

    /**
     * Pixel's per-task overlay is created by TaskOverlayFactory$TaskOverlay subclasses. Each
     * subclass has a private `initOverlay(..., boolean isAllowed)` — the last boolean is the
     * "selection allowed" flag. PLE flips that last boolean to `true`; here we flip it to
     * `false` so the preview cannot enter text/image selection.
     *
     * We cannot reference the class directly (it is an inner class of a different package and
     * may vary between builds), so the hook discovers subclasses as they are constructed and
     * hooks their `initOverlay` once, the first time we see them.
     */
    private static void hookDisableSelection(ClassLoader cl) throws Throwable {
        final Class<?> taskOverlayClass = XposedHelpers.findClass(
                "com.android.quickstep.TaskOverlayFactory$TaskOverlay", cl);

        // Hook every declared constructor, not the no-arg one: TaskOverlay has no
        // no-arg constructor on the target build, so findAndHookMethod("<init>")
        // threw NoSuchMethodError and the whole tweak was skipped (2026-12-27
        // device log). Subclasses chain to whichever constructor exists; the
        // callback only needs the instance's class, and the marked-class set
        // below keeps repeat constructions from stacking duplicate hooks.
        HookTransactions.hookAllConstructors(taskOverlayClass, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                final Object self = p.thisObject;
                final Class<?> cls = self.getClass();
                if (cls == taskOverlayClass) return;
                // Check, hook and mark under one lock: two instances constructed on
                // different threads must not both register hooks for the same class.
                synchronized (sHookedOverlayClasses) {
                    if (sHookedOverlayClasses.contains(cls)) return;
                    List<XC_MethodHook.Unhook> hooks = new ArrayList<>();
                    for (Method m : cls.getDeclaredMethods()) {
                        if (!"initOverlay".equals(m.getName())) continue;
                        Class<?>[] params = m.getParameterTypes();
                        if (params.length == 0) continue;
                        if (params[params.length - 1] != boolean.class) continue;
                        try {
                            hooks.add(XposedBridge.hookMethod(m, new XC_MethodHook() {
                                @Override protected void beforeHookedMethod(MethodHookParam p2) {
                                    if (!sDisableSelection) return;
                                    // AOSP: TaskOverlay.initOverlay(..., boolean isAllowed).
                                    // PLE sets this to `true` to FORCE the overlay (and its
                                    // selection) on. "Disable selection" wants the opposite: the
                                    // overlay/selection stays off, so we pass `false`.
                                    p2.args[p2.args.length - 1] = Boolean.FALSE;
                                }
                            }));
                        } catch (Throwable t) {
                            if (!sOverlayHookFailureLogged) {
                                sOverlayHookFailureLogged = true;
                                XposedBridge.log("[StackedRecents] initOverlay hook failed for "
                                        + cls.getName() + ": " + t);
                                if (!isExpectedMissingTarget(t)) XposedBridge.log(t);
                            }
                        }
                    }
                    // Mark only on success. If every initOverlay attempt failed (or none
                    // matched), leave the class unmarked so the next instance retries
                    // instead of the tweak being silently dead for the process lifetime.
                    if (!hooks.isEmpty()) {
                        sHookedOverlayClasses.add(cls);
                        sOverlayHooks.put(cls, hooks);
                    }
                }
            }
        });
    }

    // ----------------------------------------------------- 2. screenshot / select button hide

    /**
     * OverviewActionsView is the row of buttons under the task cards (Screenshot, Select,
     * Clear all). We hook its onFinishInflate(): the row is already inflated with the button
     * views, so we just find `action_screenshot` / `action_select` by resource id and hide them.
     *
     * The Launcher re-shows its own buttons every time the overview opens (it writes
     * visibility in `updateVisibilities`), hence the OnPreDrawListener that re-applies GONE
     * before every frame while the switch is on. Same approach as PLE.
     */
    private static void hookOverviewActions(ClassLoader cl) throws Throwable {
        final Class<?> actionsViewClass = XposedHelpers.findClass(
                "com.android.quickstep.views.OverviewActionsView", cl);

        HookTransactions.findAndHookMethod(actionsViewClass, "onFinishInflate",
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        final View self = (View) p.thisObject;
                        bindOverviewActions(self);
                    }
                });
    }

    /** Find the action buttons in the just-inflated row and remember them for hide/restore. */
    private static void bindOverviewActions(View root) {
        try {
            View screenshot = findViewById(root, "action_screenshot");
            View select = findViewById(root, "action_select");
            if (screenshot != null) sHiddenScreenshot = new WeakReference<>(screenshot);
            if (select != null) sHiddenSelect = new WeakReference<>(select);
            ensureAttachListener(root);
            applyVisibility();
        } catch (Throwable ignored) {}
    }

    /**
     * The actions view is reused across overview sessions; when it attaches again the
     * buttons may have been re-shown, so rebind and re-apply on every attach. This
     * replaces the old onAttachedToWindow hook, which could not install at all:
     * OverviewActionsView does not override that method on the target build and
     * findAndHookMethod only resolves declared methods. An attach-state listener on
     * the actions view itself is narrower than hooking the declaring class (View,
     * which would fire for every view in the launcher process) and needs no hook.
     * Registered once per actions-view instance, from whichever bind path runs first
     * (inflate hook or lazy discovery).
     */
    private static void ensureAttachListener(final View actionsView) {
        try {
            Object existing = XposedHelpers.getAdditionalInstanceField(
                    actionsView, FIELD_ATTACH_LISTENER);
            if (existing instanceof View.OnAttachStateChangeListener) return;
            View.OnAttachStateChangeListener listener =
                    new View.OnAttachStateChangeListener() {
                        @Override public void onViewAttachedToWindow(View v) {
                            bindOverviewActions(v);
                        }

                        @Override public void onViewDetachedFromWindow(View v) {
                        }
                    };
            actionsView.addOnAttachStateChangeListener(listener);
            XposedHelpers.setAdditionalInstanceField(
                    actionsView, FIELD_ATTACH_LISTENER, listener);
        } catch (Throwable ignored) {}
    }

    private static View findViewById(View root, String idName) {
        try {
            Resources res = root.getContext().getResources();
            // Ids are declared by launcher3 but the running package is nexuslauncher;
            // try both (same order as RecentsDock's actions-view lookup).
            String[] packages = new String[] {
                    "com.android.launcher3", root.getContext().getPackageName()};
            int id = 0;
            for (String pkg : packages) {
                if (pkg == null || pkg.length() == 0) continue;
                id = res.getIdentifier(idName, "id", pkg);
                if (id != 0) break;
            }
            if (id == 0) return null;
            return root.findViewById(id);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Apply the current switch state to the two known buttons. */
    private static void applyVisibility() {
        applyHidden(sHiddenScreenshot.get(), sRemoveScreenshot);
        applyHidden(sHiddenSelect.get(), sDisableSelection);
    }

    private static void applyHidden(View view, boolean hidden) {
        if (view == null) return;
        try {
            boolean already = Boolean.TRUE.equals(
                    XposedHelpers.getAdditionalInstanceField(view, FIELD_FORCE_HIDDEN));
            if (hidden) {
                if (!already) {
                    XposedHelpers.setAdditionalInstanceField(view, FIELD_FORCE_HIDDEN, Boolean.TRUE);
                    XposedHelpers.setAdditionalInstanceField(view, FIELD_STOCK_VISIBILITY,
                            Integer.valueOf(view.getVisibility()));
                    attachHideListener(view);
                }
                forceGone(view);
            } else if (already) {
                XposedHelpers.setAdditionalInstanceField(view, FIELD_FORCE_HIDDEN, Boolean.FALSE);
                detachHideListener(view);
                Object stock = XposedHelpers.getAdditionalInstanceField(view, FIELD_STOCK_VISIBILITY);
                view.setVisibility(stock instanceof Integer ? (Integer) stock : View.VISIBLE);
            }
        } catch (Throwable ignored) {}
    }

    private static void forceGone(View view) {
        if (view.getVisibility() != View.GONE) view.setVisibility(View.GONE);
    }

    /**
     * Re-apply GONE before each frame. Without this the Launcher's own code (which sets the
     * button visible when the overview opens) would bring it back right after we hide it.
     * The listener removes itself when the switch is turned off.
     */
    private static void attachHideListener(final View view) {
        try {
            Object existing = XposedHelpers.getAdditionalInstanceField(view, FIELD_HIDE_LISTENER);
            if (existing instanceof ViewTreeObserver.OnPreDrawListener) return;
            final ViewTreeObserver.OnPreDrawListener listener =
                    new ViewTreeObserver.OnPreDrawListener() {
                        @Override public boolean onPreDraw() {
                            try {
                                boolean hidden = Boolean.TRUE.equals(
                                        XposedHelpers.getAdditionalInstanceField(
                                                view, FIELD_FORCE_HIDDEN));
                                if (!hidden) return true;
                                forceGone(view);
                                return true;
                            } catch (Throwable t) {
                                return true;
                            }
                        }
                    };
            view.getViewTreeObserver().addOnPreDrawListener(listener);
            XposedHelpers.setAdditionalInstanceField(view, FIELD_HIDE_LISTENER, listener);
        } catch (Throwable ignored) {}
    }

    private static void detachHideListener(View view) {
        try {
            Object lis = XposedHelpers.getAdditionalInstanceField(view, FIELD_HIDE_LISTENER);
            if (lis instanceof ViewTreeObserver.OnPreDrawListener) {
                view.getViewTreeObserver().removeOnPreDrawListener(
                        (ViewTreeObserver.OnPreDrawListener) lis);
            }
            XposedHelpers.setAdditionalInstanceField(view, FIELD_HIDE_LISTENER, null);
        } catch (Throwable ignored) {}
    }

}
