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
    private static final String TMP_FILE_NAME = FILE_NAME + ".tmp";
    private static final String KEY_SCALE = "card_scale_percent";
    private static final String KEY_SHIFT = "card_shift_dp";
    /** Sentinel for "no usable value in the file" in a readPair() result. */
    static final int MISSING = Integer.MIN_VALUE;

    private OverviewSettingsStore() {}

    /**
     * Read both values from one open of the file, so the pair always comes from the same
     * snapshot. Returns {scalePercent, shiftDp}, each MISSING when absent or unparseable.
     */
    static int[] readPair(Context ctx) {
        int[] pair = {MISSING, MISSING};
        try {
            File dir = ctx.getFilesDir();
            if (dir == null) return pair;
            File f = new File(dir, FILE_NAME);
            if (!f.exists()) return pair;
            BufferedReader r = new BufferedReader(new InputStreamReader(
                    new FileInputStream(f), StandardCharsets.UTF_8));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    int eq = line.indexOf('=');
                    if (eq <= 0) continue;
                    String key = line.substring(0, eq).trim();
                    int slot = KEY_SCALE.equals(key) ? 0 : (KEY_SHIFT.equals(key) ? 1 : -1);
                    if (slot < 0 || pair[slot] != MISSING) continue;
                    try {
                        pair[slot] = Integer.parseInt(line.substring(eq + 1).trim());
                    } catch (NumberFormatException ignored) {
                        // Leave this dimension MISSING; the other one may still be usable.
                    }
                }
            } finally {
                r.close();
            }
        } catch (Throwable ignored) {
        }
        return pair;
    }

    /**
     * Replace the settings file atomically: write the complete pair to a temp file in the same
     * directory, flush it to storage, then rename over the real file. A cross-process reader
     * (OverviewContentProvider serving the launcher) therefore sees either the whole old pair
     * or the whole new pair, never a truncated or half-written file, and a process death
     * mid-write leaves the previous settings intact instead of destroying them.
     */
    static void write(Context ctx, int scalePercent, int shiftDp) {
        synchronized (OverviewSettingsStore.class) {
            File tmp = null;
            try {
                File dir = ctx.getFilesDir();
                if (dir == null) return;
                if (!dir.exists()) dir.mkdirs();
                File f = new File(dir, FILE_NAME);
                tmp = new File(dir, TMP_FILE_NAME);
                FileOutputStream out = new FileOutputStream(tmp, false);
                try {
                    OutputStreamWriter w = new OutputStreamWriter(out, StandardCharsets.UTF_8);
                    w.write(KEY_SCALE + "=" + scalePercent + "\n");
                    w.write(KEY_SHIFT + "=" + shiftDp + "\n");
                    w.flush();
                    out.getFD().sync();
                } finally {
                    out.close();
                }
                // Same-directory rename is atomic on Android/Linux and replaces the target.
                if (!tmp.renameTo(f)) {
                    // Leave the old file untouched rather than truncating it as a fallback.
                    tmp.delete();
                }
            } catch (Throwable ignored) {
                if (tmp != null) {
                    try { tmp.delete(); } catch (Throwable ignoredToo) {}
                }
            }
        }
    }
}
