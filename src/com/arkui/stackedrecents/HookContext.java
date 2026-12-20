/*
 * Stacked Recents for Pixel Launcher - shared application context for runtime preferences.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.arkui.stackedrecents;

import android.app.Application;
import android.content.Context;

final class HookContext {
    private static volatile Context sApp;

    private HookContext() {}

    static void attach(Application app) {
        if (app == null) return;
        Context ctx = app.getApplicationContext();
        sApp = ctx != null ? ctx : app;
    }

    static Context app() {
        return sApp;
    }
}
