/*
 * Stacked Recents for Pixel Launcher - file-backed settings for the overview card tweaks.
 * SPDX-License-Identifier: Apache-2.0
 *
 * Written by the settings UI, read by OverviewSettings (in the module process) and served to
 * the Pixel launcher process through OverviewContentProvider. Plain "key=value" lines keep the
 * file readable with adb shell run-as as well.
 */
package com.arkui.stackedrecents;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;

final class OverviewSettingsStore {
    private static final String FILE_NAME = "overview_card.conf";
    private static final String KEY_SCALE = "card_scale_percent";
    private static final String KEY_SHIFT = "card_shift_dp";

    private OverviewSettingsStore() {}

    static int readScalePercent(Context ctx, int fallback) {
        int v = read(ctx, KEY_SCALE, Integer.MIN_VALUE);
        return v == Integer.MIN_VALUE ? fallback : v;
    }

    static int readShiftDp(Context ctx, int fallback) {
        int v = read(ctx, KEY_SHIFT, Integer.MIN_VALUE);
        return v == Integer.MIN_VALUE ? fallback : v;
    }

    static void write(Context ctx, int scalePercent, int shiftDp) {
        synchronized (OverviewSettingsStore.class) {
            try {
                File dir = ctx.getFilesDir();
                if (dir == null) return;
                if (!dir.exists()) dir.mkdirs();
                File f = new File(dir, FILE_NAME);
                FileOutputStream out = new FileOutputStream(f, false);
                try {
                    OutputStreamWriter w = new OutputStreamWriter(out, StandardCharsets.UTF_8);
                    w.write(KEY_SCALE + "=" + scalePercent + "\n");
                    w.write(KEY_SHIFT + "=" + shiftDp + "\n");
                    w.flush();
                } finally {
                    out.close();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static int read(Context ctx, String key, int fallback) {
        try {
            File dir = ctx.getFilesDir();
            if (dir == null) return fallback;
            File f = new File(dir, FILE_NAME);
            if (!f.exists()) return fallback;
            BufferedReader r = new BufferedReader(new InputStreamReader(
                    new FileInputStream(f), StandardCharsets.UTF_8));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    int eq = line.indexOf('=');
                    if (eq <= 0) continue;
                    if (key.equals(line.substring(0, eq).trim())) {
                        return Integer.parseInt(line.substring(eq + 1).trim());
                    }
                }
            } finally {
                r.close();
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }
}
