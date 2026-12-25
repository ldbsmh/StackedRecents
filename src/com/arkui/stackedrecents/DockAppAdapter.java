/* SPDX-License-Identifier: Apache-2.0 */
package com.arkui.stackedrecents;

import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.CompoundButton;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One picker session. Only the worker queries packages, labels and icons. */
final class DockAppAdapter extends BaseAdapter implements CompoundButton.OnCheckedChangeListener {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, Drawable> icons = new LruCache<>(40);
    private final Set<String> chosen = new LinkedHashSet<>();
    private final List<AppEntry> matches = new ArrayList<>();
    private List<AppEntry> apps = Collections.emptyList();
    private String query = "";
    private final PackageManager pm;
    private final ListView list;
    private final TextView hint;
    private final TextView empty;

    DockAppAdapter(View picker) {
        pm = picker.getContext().getPackageManager();
        hint = picker.findViewById(R.id.dock_picker_count);
        empty = picker.findViewById(R.id.dock_picker_empty);
        empty.setTextColor(SettingsUi.textSecondary(picker.getContext()));
        list = picker.findViewById(R.id.dock_picker_list);
        list.setEmptyView(empty);
        list.setAdapter(this);
    }

    void load(final AlertDialog dialog, final String[] defaults) {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        final Context app = dialog.getContext().getApplicationContext();
        worker.execute(new Runnable() {
            @Override public void run() {
                final List<String> saved = ModuleSettings.dockApps(app);
                if (saved.isEmpty()) Collections.addAll(saved, defaults);
                final List<AppEntry> loaded = loadLaunchableApps(saved);
                main.post(new Runnable() {
                    @Override public void run() {
                        if (worker.isShutdown() || !dialog.isShowing()) return;
                        if (loaded.isEmpty()) {
                            empty.setText(R.string.dock_picker_failed);
                            return;
                        }
                        apps = loaded;
                        chosen.addAll(saved);
                        updateCount();
                        empty.setText(R.string.dock_picker_no_results);
                        filter(query); // The user may already have typed while loading.
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                    }
                });
            }
        });
    }

    void close() {
        worker.shutdownNow();
        main.removeCallbacksAndMessages(null);
    }

    List<String> selection() { return new ArrayList<>(chosen); }

    void filter(String text) {
        query = text.trim().toLowerCase(Locale.ROOT);
        matches.clear();
        for (AppEntry app : apps) {
            if (app.searchText.contains(query)) matches.add(app);
        }
        notifyDataSetChanged();
        list.setSelection(0);
    }

    @Override public int getCount() { return matches.size(); }
    @Override public AppEntry getItem(int position) { return matches.get(position); }
    @Override public long getItemId(int position) { return position; }

    @Override public View getView(int position, View recycled, ViewGroup parent) {
        AppEntry app = getItem(position);
        SettingsUi.AppRow row = recycled == null ? new SettingsUi.AppRow(parent.getContext())
                : (SettingsUi.AppRow) recycled;
        if (!app.pkg.equals(row.boundPackage)) {
            row.boundPackage = app.pkg;
            row.label.setText(app.label);
            row.packageName.setText(app.pkg);
            bindIcon(row, app);
        }
        row.box.setOnCheckedChangeListener(null);
        row.box.setChecked(chosen.contains(app.pkg));
        row.box.setTag(app.pkg);
        row.box.setOnCheckedChangeListener(this);
        return row;
    }

    private void updateCount() {
        hint.setText(hint.getContext().getString(R.string.dock_picker_limit,
                chosen.size(), ModuleSettings.MAX_DOCK_APPS));
    }

    @Override public void onCheckedChanged(CompoundButton box, boolean checked) {
        String pkg = (String) box.getTag();
        if (!checked) {
            chosen.remove(pkg);
        } else if (chosen.size() >= ModuleSettings.MAX_DOCK_APPS) {
            box.setChecked(false);
            Toast.makeText(box.getContext(), hint.getText(), Toast.LENGTH_SHORT).show();
            return;
        } else {
            chosen.add(pkg);
        }
        updateCount();
    }

    private void bindIcon(final SettingsUi.AppRow row, final AppEntry app) {
        Drawable cached = icons.get(app.pkg);
        row.icon.setImageDrawable(cached);
        if (cached != null || worker.isShutdown()) return;
        worker.execute(new Runnable() {
            @Override public void run() {
                if (!app.pkg.equals(row.boundPackage)) return;
                Drawable icon = icons.get(app.pkg);
                if (icon == null) {
                    try {
                        icon = app.activity != null ? app.activity.loadIcon(pm)
                                : pm.getApplicationIcon(app.application);
                    } catch (RuntimeException ignored) {
                        // The package may have disappeared since the query.
                    }
                    if (icon == null) icon = pm.getDefaultActivityIcon();
                    if (icon == null) return;
                    icons.put(app.pkg, icon);
                }
                final Drawable result = icon;
                main.post(new Runnable() {
                    @Override public void run() {
                        if (!worker.isShutdown() && app.pkg.equals(row.boundPackage)) {
                            row.icon.setImageDrawable(result);
                        }
                    }
                });
            }
        });
    }

    private static final class AppEntry {
        final String pkg, label, searchText;
        final ResolveInfo activity;
        final ApplicationInfo application;

        AppEntry(PackageManager pm, ResolveInfo activity, ApplicationInfo application) {
            this.activity = activity;
            this.application = application;
            pkg = activity != null ? activity.activityInfo.packageName : application.packageName;
            CharSequence name = null;
            try {
                name = activity != null ? activity.loadLabel(pm) : pm.getApplicationLabel(application);
            } catch (RuntimeException ignored) {
                // A broken label must not drop the rest of the selection.
            }
            label = name == null ? pkg : name.toString();
            searchText = (label + "\n" + pkg).toLowerCase(Locale.ROOT);
        }
    }

    private List<AppEntry> loadLaunchableApps(final List<String> saved) {
        List<AppEntry> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        try {
            for (ResolveInfo info : pm.queryIntentActivities(OverviewSettingsActivity.launcherIntent(), 0)) {
                if (worker.isShutdown()) return Collections.emptyList();
                if (info.activityInfo == null || !seen.add(info.activityInfo.packageName)) continue;
                out.add(new AppEntry(pm, info, null));
            }
            if (out.isEmpty()) {
                for (ApplicationInfo info : pm.getInstalledApplications(0)) {
                    if (worker.isShutdown()) return Collections.emptyList();
                    if (seen.add(info.packageName)) out.add(new AppEntry(pm, null, info));
                }
            }
        } catch (RuntimeException ignored) {
            // Never enable saving a partial list after a package-manager failure.
            return Collections.emptyList();
        }
        saved.retainAll(seen);
        Collections.sort(out, new Comparator<AppEntry>() {
            @Override public int compare(AppEntry a, AppEntry b) {
                int ai = saved.indexOf(a.pkg), bi = saved.indexOf(b.pkg);
                if (ai < 0 && bi < 0) return a.label.compareToIgnoreCase(b.label);
                if (ai < 0) return 1;
                if (bi < 0) return -1;
                return Integer.compare(ai, bi);
            }
        });
        return out;
    }
}
