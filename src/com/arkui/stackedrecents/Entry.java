/*
 * Stacked Recents for Pixel Launcher - LSPosed entry point.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.arkui.stackedrecents;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public final class Entry implements IXposedHookLoadPackage {
    private static final String TAG = "[StackedRecents] ";
    private static final String TARGET = "com.google.android.apps.nexuslauncher";

    private static final int INSTALL_NOT_STARTED = 0;
    private static final int INSTALLING = 1;
    private static final int INSTALL_SUCCEEDED = 2;
    private static final int INSTALL_FAILED = 3;
    private static volatile int installState = INSTALL_NOT_STARTED;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) {
        if (!TARGET.equals(lp.packageName)) return;

        /*
         * Install immediately, not on the first Launcher.onCreate.
         *
         * Waiting for onCreate used to leave a hole on a cold system boot: the launcher process
         * can build and attach its RecentsView before that callback runs here, so the
         * onAttachedToWindow hook was already in the past for that instance and the custom
         * drawing order was never enabled. The stack then rendered in plain child order, which
         * looks inverted, and only came right after the launcher itself was restarted.
         *
         * The quickstep classes are resolvable as soon as the package is loaded, so there is
         * nothing to wait for. StackGeometry re-asserts the drawing-order flag on every layout as
         * a second line of defence.
         */
        synchronized (Entry.class) {
            if (installState != INSTALL_NOT_STARTED) {
                return;
            }
            installState = INSTALLING;
        }

        try {
            StackGeometry.install(lp.classLoader);
            synchronized (Entry.class) {
                installState = INSTALL_SUCCEEDED;
            }
        } catch (Throwable t) {
            synchronized (Entry.class) {
                installState = INSTALL_FAILED;
            }
            // INSTALL_FAILED is terminal (no retry, partial hooks possible), so leave a trace:
            // without this the module silently does nothing and there is no clue why.
            XposedBridge.log(TAG + "install failed, state="
                    + installStateName(INSTALL_FAILED));
            XposedBridge.log(t);
        }
    }

    private static String installStateName(int state) {
        switch (state) {
            case INSTALL_NOT_STARTED: return "NOT_STARTED";
            case INSTALLING: return "INSTALLING";
            case INSTALL_SUCCEEDED: return "SUCCESS";
            case INSTALL_FAILED: return "FAILED_NO_RETRY_PARTIAL_HOOKS_POSSIBLE";
            default: return "UNKNOWN";
        }
    }
}
