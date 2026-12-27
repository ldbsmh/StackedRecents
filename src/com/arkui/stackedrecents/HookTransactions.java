/*
 * Stacked Recents for Pixel Launcher
 * SPDX-License-Identifier: Apache-2.0
 *
 * Tracks Xposed hook handles so a partially installed hook group can be rolled back.
 */
package com.arkui.stackedrecents;

import java.util.ArrayList;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

final class HookTransactions {
    private static final ThreadLocal<Transaction> CURRENT = new ThreadLocal<>();
    private static final ArrayList<XC_MethodHook.Unhook> COMMITTED = new ArrayList<>();

    private HookTransactions() {}

    static Transaction begin(String name) {
        if (CURRENT.get() != null) {
            throw new IllegalStateException("Nested hook transaction: " + name);
        }
        Transaction transaction = new Transaction(name);
        CURRENT.set(transaction);
        return transaction;
    }

    /** Hook an already-resolved method inside the current transaction. */
    static XC_MethodHook.Unhook hookMethod(java.lang.reflect.Member method,
            XC_MethodHook callback) {
        // Same validate-before-register rule as findAndHookMethod: never orphan a live hook.
        Transaction transaction = requireTransaction(String.valueOf(method));
        XC_MethodHook.Unhook unhook = XposedBridge.hookMethod(method, callback);
        try {
            track(transaction, unhook);
        } catch (Throwable t) {
            unhookQuietly(unhook);
            throw t;
        }
        return unhook;
    }

    static XC_MethodHook.Unhook findAndHookMethod(Class<?> clazz, String method,
            Object... parameterTypesAndCallback) {
        // Validate the transaction BEFORE registering. Registering first and tracking second
        // left an orphan hook behind whenever track() threw (no transaction on this thread):
        // the hook was live, nobody held its Unhook handle, rollback could not remove it, and
        // a retry stacked a duplicate on top.
        Transaction transaction = requireTransaction(clazz.getName() + "#" + method);
        XC_MethodHook.Unhook unhook = XposedHelpers.findAndHookMethod(
                clazz, method, parameterTypesAndCallback);
        try {
            track(transaction, unhook);
        } catch (Throwable t) {
            // Tracking failed after the hook went live: remove it again rather than orphan it.
            unhookQuietly(unhook);
            throw t;
        }
        return unhook;
    }

    static Set<XC_MethodHook.Unhook> hookAllMethods(Class<?> clazz, String method,
            XC_MethodHook callback) {
        Transaction transaction = requireTransaction(clazz.getName() + "#" + method);
        Set<XC_MethodHook.Unhook> hooks = XposedBridge.hookAllMethods(clazz, method, callback);
        if (hooks == null || hooks.isEmpty()) {
            /*
             * XposedBridge.hookAllMethods returns an empty set - it does not throw - when no
             * method matches. Without this check a renamed or missing signature would install
             * nothing, report HOOK_GROUP_OK hooks=0 and commit an empty transaction, so the group
             * would silently do nothing while the install still looked successful.
             */
            throw new IllegalStateException("hookAllMethods found no match: "
                    + clazz.getName() + "#" + method);
        }
        try {
            for (XC_MethodHook.Unhook hook : hooks) track(transaction, hook);
        } catch (Throwable t) {
            // Partial success then failure: roll back every handle this call registered,
            // including any already tracked, so none of them is orphaned.
            transaction.hooks.removeAll(hooks);
            for (XC_MethodHook.Unhook hook : hooks) unhookQuietly(hook);
            throw t;
        }
        return hooks;
    }

    /**
     * Hook every declared constructor of a class inside the current transaction.
     * For targets whose constructor signature varies between builds (no no-arg
     * constructor to find exactly), this discovers instances regardless of which
     * constructor a subclass chains to.
     */
    static Set<XC_MethodHook.Unhook> hookAllConstructors(Class<?> clazz,
            XC_MethodHook callback) {
        Transaction transaction = requireTransaction(clazz.getName() + "#<init>");
        Set<XC_MethodHook.Unhook> hooks = XposedBridge.hookAllConstructors(clazz, callback);
        if (hooks == null || hooks.isEmpty()) {
            // Same empty-set trap as hookAllMethods: report it instead of committing
            // a transaction that installed nothing.
            throw new IllegalStateException("hookAllConstructors found no match: "
                    + clazz.getName());
        }
        try {
            for (XC_MethodHook.Unhook hook : hooks) track(transaction, hook);
        } catch (Throwable t) {
            transaction.hooks.removeAll(hooks);
            for (XC_MethodHook.Unhook hook : hooks) unhookQuietly(hook);
            throw t;
        }
        return hooks;
    }

    static void unhookAllCommitted() {
        synchronized (COMMITTED) {
            for (int i = COMMITTED.size() - 1; i >= 0; i--) {
                unhookQuietly(COMMITTED.get(i));
            }
            COMMITTED.clear();
        }
        // RecentsExtras registers its initOverlay hooks at runtime, from a constructor
        // callback, where no install transaction exists; they live in its own registry.
        // Release them (and clear its hooked-class markers) with everything else.
        RecentsExtras.releaseOverlayHooks();
    }

    /** The current thread's transaction, or throw before anything is registered. */
    private static Transaction requireTransaction(String what) {
        Transaction transaction = CURRENT.get();
        if (transaction == null) {
            throw new IllegalStateException("Hook registered outside transaction: " + what);
        }
        return transaction;
    }

    private static void track(Transaction transaction, XC_MethodHook.Unhook hook) {
        if (transaction.finished || CURRENT.get() != transaction) {
            throw new IllegalStateException(
                    "Hook registered outside transaction: " + transaction.name);
        }
        transaction.hooks.add(hook);
    }

    private static void unhookQuietly(XC_MethodHook.Unhook hook) {
        try {
            hook.unhook();
        } catch (Throwable t) {
        }
    }

    static final class Transaction {
        private final String name;
        private final ArrayList<XC_MethodHook.Unhook> hooks = new ArrayList<>();
        private boolean finished;

        private Transaction(String name) { this.name = name; }

        int hookCount() { return hooks.size(); }

        void commit() {
            ensureActive();
            synchronized (COMMITTED) { COMMITTED.addAll(hooks); }
            finished = true;
            CURRENT.remove();
        }

        void rollback() {
            if (finished) return;
            for (int i = hooks.size() - 1; i >= 0; i--) {
                unhookQuietly(hooks.get(i));
            }
            finished = true;
            CURRENT.remove();
        }

        private void ensureActive() {
            if (finished || CURRENT.get() != this) {
                throw new IllegalStateException("Inactive hook transaction: " + name);
            }
        }
    }
}
