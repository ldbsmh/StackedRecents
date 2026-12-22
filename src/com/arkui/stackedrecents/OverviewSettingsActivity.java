/*
 * Stacked Recents for Pixel Launcher - module settings screen.
 * SPDX-License-Identifier: Apache-2.0
 *
 * The launcher icon opens this activity (the module has no launcher icon of its own; it is the
 * module's main entry point). All values are written to ModuleSettings (a file in the module's
 * private storage) and served to the launcher hooks through OverviewContentProvider, so no
 * WRITE_SETTINGS permission is needed. Settings.System keys remain as a read fallback for the
 * old adb path.
 *
 * Layout is built from plain android widgets (no AndroidX) using the Material 3 Expressive
 * palette of PixelLauncherTools: rounded card groups, toggle rows, sliders, and an app picker
 * for the dock.
 */
package com.arkui.stackedrecents;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public class OverviewSettingsActivity extends Activity {
    /** Default dock apps, same set RecentsDock uses when the list is empty. */
    private static final String[] DEFAULT_DOCK_APPS = {
            "com.google.android.dialer",
            "com.google.android.apps.messaging",
            "com.android.camera",
            "com.google.android.deskclock",
            "com.android.chrome",
    };

    private LinearLayout mContent;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);

        mContent = (LinearLayout) findViewById(R.id.settings_content);
        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Rebuild so values changed from the dock picker dialog (or externally) show up.
        if (mContent != null) {
            mContent.removeAllViews();
            buildUi();
        }
    }

    // ------------------------------------------------------------------ UI construction

    private void buildUi() {
        Context ctx = this;

        // Header
        TextView title = new TextView(ctx);
        title.setText(R.string.settings_title);
        title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 22f);
        title.setTextColor(SettingsUi.text(ctx));
        title.setPadding(SettingsUi.dp(ctx, 8), SettingsUi.dp(ctx, 16),
                SettingsUi.dp(ctx, 8), SettingsUi.dp(ctx, 2));
        mContent.addView(title);

        TextView summary = SettingsUi.note(ctx, getString(R.string.settings_summary));
        mContent.addView(summary);

        buildStackSection();
        buildCardSection();
        buildPopupSection();
        buildDockSection();

        View reset = SettingsUi.actionRow(ctx, getString(R.string.overview_reset_label), null,
                null, new View.OnClickListener() {
                    @Override public void onClick(View v) { resetAll(); }
                });
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = SettingsUi.dp(ctx, 24);
        reset.setLayoutParams(rlp);
        reset.setBackground(SettingsUi.rounded(ctx, SettingsUi.surface(ctx), 20f));
        mContent.addView(reset);
    }

    // ------------------------------------------------------------------ stack section

    private void buildStackSection() {
        final Context ctx = this;
        mContent.addView(SettingsUi.groupTitle(ctx, getString(R.string.section_stack)));

        LinearLayout group = SettingsUi.group(ctx);

        group.addView(SettingsUi.toggleRow(ctx,
                getString(R.string.stack_enable_title), getString(R.string.stack_enable_sub),
                ModuleSettings.stackEnabled(ctx),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(CompoundButton b, boolean checked) {
                        ModuleSettings.setStackEnabled(ctx, checked);
                        LauncherSettings.invalidate();
                    }
                }));
        group.addView(SettingsUi.divider(ctx));

        SettingsUi.SliderRow spacing = SettingsUi.sliderRow(ctx,
                getString(R.string.stack_spacing_title),
                ModuleSettings.stackSpacing(ctx),
                ModuleSettings.MIN_STACK_SPACING, ModuleSettings.MAX_STACK_SPACING,
                ModuleSettings.stackSpacing(ctx) + "%", null);
        spacing.onValueChanged = new SettingsUi.SliderRow.ValueCallback() {
            @Override public void onValue(int value) {
                spacing.setText(value + "%");
                ModuleSettings.setStackSpacing(ctx, value);
                LauncherSettings.invalidate();
            }
        };
        group.addView(spacing.view);
        group.addView(SettingsUi.divider(ctx));

        SettingsUi.SliderRow scaleStep = SettingsUi.sliderRow(ctx,
                getString(R.string.stack_scale_step_title),
                ModuleSettings.stackScaleStep(ctx),
                ModuleSettings.MIN_STACK_SCALE_STEP, ModuleSettings.MAX_STACK_SCALE_STEP,
                (ModuleSettings.stackScaleStep(ctx) / 10f) + "%", null);
        scaleStep.onValueChanged = new SettingsUi.SliderRow.ValueCallback() {
            @Override public void onValue(int value) {
                scaleStep.setText((value / 10f) + "%");
                ModuleSettings.setStackScaleStep(ctx, value);
                LauncherSettings.invalidate();
            }
        };
        group.addView(scaleStep.view);
        group.addView(SettingsUi.divider(ctx));

        group.addView(SettingsUi.toggleRow(ctx,
                getString(R.string.stack_haptic_title), getString(R.string.stack_haptic_sub),
                ModuleSettings.hapticFeedback(ctx),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(CompoundButton b, boolean checked) {
                        ModuleSettings.setHapticFeedback(ctx, checked);
                        LauncherSettings.invalidate();
                    }
                }));

        mContent.addView(group);
    }

    // ------------------------------------------------------------------ card section

    private void buildCardSection() {
        final Context ctx = this;
        mContent.addView(SettingsUi.groupTitle(ctx, getString(R.string.section_overview)));
        LinearLayout group = SettingsUi.group(ctx);

        SettingsUi.SliderRow scale = SettingsUi.sliderRow(ctx,
                getString(R.string.overview_card_scale_label),
                ModuleSettings.cardScale(ctx),
                ModuleSettings.MIN_CARD_SCALE, ModuleSettings.MAX_CARD_SCALE,
                getString(R.string.overview_scale_value, ModuleSettings.cardScale(ctx)), null);
        scale.onValueChanged = new SettingsUi.SliderRow.ValueCallback() {
            @Override public void onValue(int value) {
                scale.setText(getString(R.string.overview_scale_value, value));
                ModuleSettings.setCardScale(ctx, value);
                LauncherSettings.invalidate();
            }
        };
        group.addView(scale.view);
        group.addView(SettingsUi.divider(ctx));

        SettingsUi.SliderRow shift = SettingsUi.sliderRow(ctx,
                getString(R.string.overview_card_shift_label),
                ModuleSettings.cardShift(ctx),
                ModuleSettings.MIN_CARD_SHIFT, ModuleSettings.MAX_CARD_SHIFT,
                getString(R.string.overview_shift_value, ModuleSettings.cardShift(ctx)), null);
        shift.onValueChanged = new SettingsUi.SliderRow.ValueCallback() {
            @Override public void onValue(int value) {
                shift.setText(getString(R.string.overview_shift_value, value));
                ModuleSettings.setCardShift(ctx, value);
                LauncherSettings.invalidate();
            }
        };
        group.addView(shift.view);

        mContent.addView(group);
    }

    // ------------------------------------------------------------------ popup actions section

    private void buildPopupSection() {
        final Context ctx = this;
        mContent.addView(SettingsUi.groupTitle(ctx, getString(R.string.section_popup)));
        LinearLayout group = SettingsUi.group(ctx);

        group.addView(SettingsUi.toggleRow(ctx,
                getString(R.string.hide_screenshot_title), getString(R.string.hide_screenshot_sub),
                ModuleSettings.hideScreenshot(ctx),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(CompoundButton b, boolean checked) {
                        ModuleSettings.setHideScreenshot(ctx, checked);
                        LauncherSettings.invalidate();
                    }
                }));
        group.addView(SettingsUi.divider(ctx));

        group.addView(SettingsUi.toggleRow(ctx,
                getString(R.string.disable_selection_title), getString(R.string.disable_selection_sub),
                ModuleSettings.disableSelection(ctx),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(CompoundButton b, boolean checked) {
                        ModuleSettings.setDisableSelection(ctx, checked);
                        LauncherSettings.invalidate();
                    }
                }));
        group.addView(SettingsUi.divider(ctx));

        group.addView(SettingsUi.toggleRow(ctx,
                getString(R.string.hide_clear_all_title), getString(R.string.hide_clear_all_sub),
                ModuleSettings.hideClearAll(ctx),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(CompoundButton b, boolean checked) {
                        ModuleSettings.setHideClearAll(ctx, checked);
                        LauncherSettings.invalidate();
                    }
                }));

        mContent.addView(group);
    }

    // ------------------------------------------------------------------ dock section

    private void buildDockSection() {
        final Context ctx = this;
        mContent.addView(SettingsUi.groupTitle(ctx, getString(R.string.section_dock)));
        LinearLayout group = SettingsUi.group(ctx);

        group.addView(SettingsUi.toggleRow(ctx,
                getString(R.string.dock_enable_title), getString(R.string.dock_enable_sub),
                ModuleSettings.dockEnabled(ctx),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(CompoundButton b, boolean checked) {
                        ModuleSettings.setDockEnabled(ctx, checked);
                        LauncherSettings.invalidate();
                    }
                }));
        group.addView(SettingsUi.divider(ctx));

        List<String> apps = ModuleSettings.dockApps(ctx);
        String sub = apps.isEmpty()
                ? getString(R.string.dock_apps_empty)
                : getString(R.string.dock_apps_sub, apps.size());
        group.addView(SettingsUi.actionRow(ctx, getString(R.string.dock_apps_title), sub,
                ">", new View.OnClickListener() {
                    @Override public void onClick(View v) { showDockAppPicker(); }
                }));

        mContent.addView(group);
    }

    /** App picker dialog: every launchable app with a checkbox; OK writes the chosen list. */
    private void showDockAppPicker() {
        final Context ctx = this;
        final PackageManager pm = getPackageManager();
        final List<AppEntry> entries = loadLaunchableApps(pm);
        final Set<String> chosen = new LinkedHashSet<>(ModuleSettings.dockApps(ctx));
        // When nothing is stored the default set is what the dock shows; start the checkboxes
        // from that so the dialog reflects the real dock.
        if (chosen.isEmpty()) {
            for (String pkg : DEFAULT_DOCK_APPS) {
                if (isInstalled(pm, pkg)) chosen.add(pkg);
            }
        }

        // Selected apps are pinned to the top of the list, in the order they were chosen.
        final List<String> chosenOrder = new ArrayList<>(chosen);
        final List<String> allNames = new ArrayList<>();
        for (AppEntry e : entries) allNames.add(e.packageName);
        final List<String> ordered = ModuleSettings.orderWithSelectedFirst(allNames, chosenOrder);

        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);

        final TextView hint = new TextView(ctx);
        hint.setTextColor(SettingsUi.textSecondary(ctx));
        hint.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f);
        hint.setPadding(SettingsUi.dp(ctx, 6), SettingsUi.dp(ctx, 2),
                SettingsUi.dp(ctx, 6), SettingsUi.dp(ctx, 6));
        hint.setText(getString(R.string.dock_picker_limit, chosen.size(),
                ModuleSettings.MAX_DOCK_APPS));
        list.addView(hint);

        for (int oi = 0; oi < ordered.size(); oi++) {
            final AppEntry entry = entryFor(entries, ordered.get(oi));
            if (entry == null) continue;
            final CheckBox box = new CheckBox(ctx);
            box.setChecked(chosen.contains(entry.packageName));
            box.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override public void onCheckedChanged(CompoundButton b, boolean checked) {
                    if (checked) {
                        if (chosen.contains(entry.packageName)) return;
                        if (chosen.size() >= ModuleSettings.MAX_DOCK_APPS) {
                            // Cap reached: undo the tick and tell the user why.
                            b.setChecked(false);
                            Toast.makeText(ctx, getString(R.string.dock_picker_limit,
                                    chosen.size(), ModuleSettings.MAX_DOCK_APPS),
                                    Toast.LENGTH_SHORT).show();
                            return;
                        }
                        chosen.add(entry.packageName);
                    } else {
                        chosen.remove(entry.packageName);
                    }
                    hint.setText(getString(R.string.dock_picker_limit, chosen.size(),
                            ModuleSettings.MAX_DOCK_APPS));
                }
            });
            list.addView(SettingsUi.appRow(ctx, entry.icon, entry.label,
                    entry.packageName, box));
        }

        ScrollView scroll = new ScrollView(ctx);
        scroll.addView(list);
        scroll.setBackgroundColor(SettingsUi.background(ctx));
        scroll.setPadding(SettingsUi.dp(ctx, 4), SettingsUi.dp(ctx, 4),
                SettingsUi.dp(ctx, 4), SettingsUi.dp(ctx, 4));
        // AlertDialog shrinks a view to a few rows; give the list most of the screen height.
        int screenHeight = ctx.getResources().getDisplayMetrics().heightPixels;
        scroll.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Math.round(screenHeight * 0.6f)));

        new AlertDialog.Builder(ctx)
                .setTitle(R.string.dock_picker_title)
                .setView(scroll)
                .setPositiveButton(R.string.dock_picker_confirm,
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(android.content.DialogInterface d, int which) {
                                ModuleSettings.setDockApps(ctx, new ArrayList<String>(chosen));
                                LauncherSettings.invalidate();
                                rebuild();
                            }
                        })
                .setNegativeButton(R.string.dock_picker_cancel, null)
                .setNeutralButton(R.string.dock_picker_reset,
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(android.content.DialogInterface d, int which) {
                                ModuleSettings.setDockApps(ctx, new ArrayList<String>());
                                LauncherSettings.invalidate();
                                rebuild();
                            }
                        })
                .show();
    }

    private static AppEntry entryFor(List<AppEntry> entries, String packageName) {
        for (AppEntry e : entries) {
            if (e.packageName.equals(packageName)) return e;
        }
        return null;
    }

    private static final class AppEntry {
        final String packageName;
        final String label;
        final android.graphics.drawable.Drawable icon;

        AppEntry(String packageName, String label, android.graphics.drawable.Drawable icon) {
            this.packageName = packageName;
            this.label = label;
            this.icon = icon;
        }
    }

    private List<AppEntry> loadLaunchableApps(PackageManager pm) {
        List<AppEntry> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        try {
            Intent intent = new Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> activities = pm.queryIntentActivities(intent, 0);
            for (ResolveInfo info : activities) {
                if (info.activityInfo == null) continue;
                String pkg = info.activityInfo.packageName;
                if (!seen.add(pkg)) continue;
                CharSequence label = info.loadLabel(pm);
                out.add(new AppEntry(pkg, label == null ? pkg : label.toString(),
                        info.loadIcon(pm)));
            }
        } catch (Throwable ignored) {
        }
        if (out.isEmpty()) {
            // Fallback: installed apps without launcher activities (rare on Pixel).
            try {
                for (ApplicationInfo info : pm.getInstalledApplications(0)) {
                    if (!seen.add(info.packageName)) continue;
                    CharSequence label = pm.getApplicationLabel(info);
                    out.add(new AppEntry(info.packageName, label == null ? info.packageName : label.toString(),
                            pm.getApplicationIcon(info)));
                }
            } catch (Throwable ignored) {
            }
        }
        Collections.sort(out, new java.util.Comparator<AppEntry>() {
            @Override public int compare(AppEntry a, AppEntry b) {
                return a.label.compareToIgnoreCase(b.label);
            }
        });
        return out;
    }

    private static boolean isInstalled(PackageManager pm, String pkg) {
        try {
            pm.getApplicationInfo(pkg, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private void rebuild() {
        if (mContent == null) return;
        mContent.removeAllViews();
        buildUi();
    }

    // ------------------------------------------------------------------ reset

    private void resetAll() {
        ModuleSettings.setStackEnabled(this, ModuleSettings.DEFAULT_STACK_ENABLED);
        ModuleSettings.setStackSpacing(this, ModuleSettings.DEFAULT_STACK_SPACING);
        ModuleSettings.setStackScaleStep(this, ModuleSettings.DEFAULT_STACK_SCALE_STEP);
        ModuleSettings.setHapticFeedback(this, ModuleSettings.DEFAULT_HAPTIC);
        ModuleSettings.setHideScreenshot(this, ModuleSettings.DEFAULT_HIDE_SCREENSHOT);
        ModuleSettings.setDisableSelection(this, ModuleSettings.DEFAULT_DISABLE_SELECTION);
        ModuleSettings.setHideClearAll(this, ModuleSettings.DEFAULT_HIDE_CLEAR_ALL);
        ModuleSettings.setDockEnabled(this, ModuleSettings.DEFAULT_DOCK_ENABLED);
        ModuleSettings.setDockApps(this, new ArrayList<String>());
        ModuleSettings.setCardScale(this, ModuleSettings.DEFAULT_CARD_SCALE);
        ModuleSettings.setCardShift(this, ModuleSettings.DEFAULT_CARD_SHIFT);
        LauncherSettings.invalidate();
        rebuild();
    }

    // ------------------------------------------------------------------ helper
}
