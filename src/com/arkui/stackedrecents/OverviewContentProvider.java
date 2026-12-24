/*
 * Stacked Recents for Pixel Launcher - read-only share of the overview card settings.
 * SPDX-License-Identifier: Apache-2.0
 *
 * The settings activity runs in the module package (uid A) and the hook runs in the Pixel
 * launcher process (uid B). Files written by one uid are not readable by the other on modern
 * Android, so the module exposes the file through a small exported ContentProvider and the
 * hook reads it with ContentResolver.call(uri, "read", null, null).
 *
 * The provider only answers "read"; reads are allowed from the module itself and from the
 * Pixel launcher package (com.google.android.apps.nexuslauncher) - nothing else. Values are
 * plain integers, no user data leaves the device.
 */
package com.arkui.stackedrecents;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

public final class OverviewContentProvider extends ContentProvider {
    public static final String AUTHORITY = "com.arkui.stackedrecents.overview";
    public static final Uri URI = Uri.parse("content://" + AUTHORITY);
    public static final String METHOD_READ = "read";
    public static final String KEY_SCALE = "scale";
    public static final String KEY_SHIFT = "shift";

    @Override public boolean onCreate() { return true; }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        android.content.Context ctx = getContext();
        if (ctx == null) return null;
        if (!METHOD_READ.equals(method)) throw new IllegalArgumentException("method");
        if (!isAllowedCaller(ctx)) throw new SecurityException("not allowed");
        // One snapshot of the pair, so a concurrent settings write cannot tear scale/shift.
        int[] settings = OverviewSettings.getCardSettings(ctx);
        Bundle result = new Bundle();
        result.putInt(KEY_SCALE, settings[0]);
        result.putInt(KEY_SHIFT, settings[1]);
        return result;
    }

    private static boolean isAllowedCaller(android.content.Context ctx) {
        int uid = android.os.Binder.getCallingUid();
        if (uid == android.os.Process.myUid()) return true;
        try {
            int launcherUid = ctx.getPackageManager().getApplicationInfo(
                    "com.google.android.apps.nexuslauncher", 0).uid;
            return uid == launcherUid;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Also answer query(), the shape ContentResolver.call() may route through on some builds. */
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) {
        android.content.Context ctx = getContext();
        if (ctx == null || !isAllowedCaller(ctx)) return null;
        int[] settings = OverviewSettings.getCardSettings(ctx);
        android.database.MatrixCursor c = new android.database.MatrixCursor(
                new String[] { "card_scale_percent", "card_shift_dp" });
        c.addRow(new Object[] { settings[0], settings[1] });
        return c;
    }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
