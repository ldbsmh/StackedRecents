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
        XC_MethodHook.Unhook unhook = XposedBridge.hookMethod(method, callback);
        track(unhook);
        return unhook;
    }

    static XC_MethodHook.Unhook findAndHookMethod(Class<?> clazz, String method,
            Object... parameterTypesAndCallback) {
        XC_MethodHook.Unhook unhook = XposedHelpers.findAndHookMethod(
                clazz, method, parameterTypesAndCallback);
        track(unhook);
        return unhook;
    }

    static Set<XC_MethodHook.Unhook> hookAllMethods(Class<?> clazz, String method,
            XC_MethodHook callback) {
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
        for (XC_MethodHook.Unhook hook : hooks) track(hook);
        return hooks;
    }

    static void unhookAllCommitted() {
        synchronized (COMMITTED) {
            for (int i = COMMITTED.size() - 1; i >= 0; i--) {
                try {
                    COMMITTED.get(i).unhook();
                } catch (Throwable t) {
                }
            }
            COMMITTED.clear();
        }
    }

    private static void track(XC_MethodHook.Unhook hook) {
        Transaction transaction = CURRENT.get();
        if (transaction == null) {
            throw new IllegalStateException("Hook registered outside transaction");
        }
        transaction.hooks.add(hook);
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
                try {
                    hooks.get(i).unhook();
                } catch (Throwable t) {
                }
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
