package com.arkui.stackedrecents;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

/**
 * Material 3 Expressive styled settings widgets built from plain android widgets (the module
 * has no AndroidX dependency). The palette follows PixelLauncherTools' theme:
 *
 *   light: background #EFEEF6, card #FAF8FE, accent #405F91, text #1B1B1F
 *   dark:  background #141318, card #1D1C22, accent #B5C9ED, text #E4E1E6
 *
 * The activity is a plain Activity, so the helpers build views in code and the layout file only
 * supplies the root scroll container.
 */
final class SettingsUi {
    private SettingsUi() {}

    static boolean isDark(Context ctx) {
        int mode = ctx.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        return mode == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    static int background(Context ctx) {
        return isDark(ctx) ? 0xFF141318 : 0xFFEFEEF6;
    }

    static int surface(Context ctx) {
        return isDark(ctx) ? 0xFF1D1C22 : 0xFFFAF8FE;
    }

    static int surfaceHigh(Context ctx) {
        return isDark(ctx) ? 0xFF35343B : 0xFFE2E2EC;
    }

    static int accent(Context ctx) {
        return isDark(ctx) ? 0xFFB5C9ED : 0xFF405F91;
    }

    static int text(Context ctx) {
        return isDark(ctx) ? 0xFFE4E1E6 : 0xFF1B1B1F;
    }

    static int textSecondary(Context ctx) {
        return isDark(ctx) ? 0xFF9A9AA3 : 0xFF5A5A66;
    }

    static int dp(Context ctx, float v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable rounded(Context ctx, int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(color);
        d.setCornerRadius(dp(ctx, radiusDp));
        return d;
    }

    static GradientDrawable roundedWithStroke(Context ctx, int color, int stroke, float radiusDp) {
        GradientDrawable d = rounded(ctx, color, radiusDp);
        d.setStroke(Math.max(1, dp(ctx, 1)), stroke);
        return d;
    }

    /** Section heading text (accent colour, small caps feel of the reference GroupTitle). */
    static TextView groupTitle(Context ctx, String title) {
        TextView tv = new TextView(ctx);
        tv.setText(title);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setTextColor(accent(ctx));
        tv.setTypeface(null, android.graphics.Typeface.BOLD);
        tv.setPadding(dp(ctx, 8), dp(ctx, 26), dp(ctx, 8), dp(ctx, 10));
        return tv;
    }

    /** A rounded card group that rows are appended to. */
    static LinearLayout group(Context ctx) {
        LinearLayout group = new LinearLayout(ctx);
        group.setOrientation(LinearLayout.VERTICAL);
        group.setBackground(rounded(ctx, surface(ctx), 20f));
        group.setClipToOutline(false);
        group.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return group;
    }

    /** A toggle row: title, optional subtitle, switch on the right. */
    static View toggleRow(Context ctx, String title, String subtitle, boolean checked,
            CompoundButton.OnCheckedChangeListener listener) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(ctx, 18), dp(ctx, 14), dp(ctx, 14), dp(ctx, 14));

        LinearLayout textColumn = new LinearLayout(ctx);
        textColumn.setOrientation(LinearLayout.VERTICAL);
        textColumn.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView titleView = new TextView(ctx);
        titleView.setText(title);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        titleView.setTextColor(text(ctx));
        textColumn.addView(titleView);

        if (subtitle != null && subtitle.length() > 0) {
            TextView subView = new TextView(ctx);
            subView.setText(subtitle);
            subView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            subView.setTextColor(textSecondary(ctx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(ctx, 2);
            textColumn.addView(subView, lp);
        }
        row.addView(textColumn);

        Switch sw = new Switch(ctx);
        sw.setChecked(checked);
        sw.setShowText(false);
        sw.setOnCheckedChangeListener(listener);
        row.addView(sw, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Tapping the row toggles the switch, like a Compose toggleable row.
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { sw.setChecked(!sw.isChecked()); }
        });
        row.setBackgroundColor(Color.TRANSPARENT);
        row.setClickable(true);
        sw.setClickable(true);
        row.setFocusable(true);
        return row;
    }

    /** A slider row: title, value label on the right, SeekBar below. */
    static final class SliderRow {
        final View view;
        final SeekBar seekBar;
        final TextView valueView;
        final int min;
        final int max;
        ValueCallback onValueChanged;

        interface ValueCallback { void onValue(int value); }

        SliderRow(View view, SeekBar seekBar, TextView valueView, int min, int max) {
            this.view = view;
            this.seekBar = seekBar;
            this.valueView = valueView;
            this.min = min;
            this.max = max;
        }

        void setText(String text) { valueView.setText(text); }
    }

    static SliderRow sliderRow(Context ctx, String title, int value, int min, int max,
            String valueText, SeekBar.OnSeekBarChangeListener listener) {
        LinearLayout column = new LinearLayout(ctx);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(ctx, 18), dp(ctx, 12), dp(ctx, 18), dp(ctx, 8));

        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView titleView = new TextView(ctx);
        titleView.setText(title);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        titleView.setTextColor(text(ctx));
        titleView.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(titleView);

        TextView valueView = new TextView(ctx);
        valueView.setText(valueText);
        valueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        valueView.setTextColor(accent(ctx));
        top.addView(valueView);
        column.addView(top);

        SeekBar seek = new SeekBar(ctx);
        seek.setMax(max - min);
        seek.setProgress(Math.max(0, Math.min(max - min, value - min)));
        seek.setPadding(dp(ctx, 0), dp(ctx, 8), dp(ctx, 0), dp(ctx, 8));
        final SliderRow row = new SliderRow(column, seek, valueView, min, max);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (!fromUser) return;
                if (row.onValueChanged != null) row.onValueChanged.onValue(min + progress);
                if (listener != null) listener.onProgressChanged(sb, progress, true);
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {
                if (listener != null) listener.onStartTrackingTouch(sb);
            }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                if (listener != null) listener.onStopTrackingTouch(sb);
            }
        });
        column.addView(seek, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        return row;
    }

    /** A simple clickable row (for opening the app picker, reset, ...). */
    static View actionRow(Context ctx, String title, String subtitle, CharSequence trailing,
            View.OnClickListener click) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(ctx, 18), dp(ctx, 16), dp(ctx, 18), dp(ctx, 16));
        row.setClickable(true);
        row.setFocusable(true);

        LinearLayout textColumn = new LinearLayout(ctx);
        textColumn.setOrientation(LinearLayout.VERTICAL);
        textColumn.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView titleView = new TextView(ctx);
        titleView.setText(title);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        titleView.setTextColor(text(ctx));
        textColumn.addView(titleView);

        if (subtitle != null && subtitle.length() > 0) {
            TextView subView = new TextView(ctx);
            subView.setText(subtitle);
            subView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            subView.setTextColor(textSecondary(ctx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(ctx, 2);
            textColumn.addView(subView, lp);
        }
        row.addView(textColumn);

        if (trailing != null && trailing.length() > 0) {
            TextView trailView = new TextView(ctx);
            trailView.setText(trailing);
            trailView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            trailView.setTextColor(textSecondary(ctx));
            row.addView(trailView);
        }
        row.setOnClickListener(click);
        return row;
    }

    /** A plain divider line inside a group. */
    static View divider(Context ctx) {
        View v = new View(ctx);
        v.setBackgroundColor(isDark(ctx) ? 0x1FFFFFFF : 0x14000000);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(ctx, 1)));
        v.setLayoutParams(lp);
        return v;
    }

    /** A small note under a group (explains that changes require restarting the launcher). */
    static TextView note(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTextColor(textSecondary(ctx));
        tv.setPadding(dp(ctx, 8), dp(ctx, 8), dp(ctx, 8), dp(ctx, 0));
        return tv;
    }

    /** An app row in the picker: icon, label, package, checkbox. */
    static View appRow(Context ctx, android.graphics.drawable.Drawable icon, String label,
            String packageName, boolean checked,
            CompoundButton.OnCheckedChangeListener listener) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(ctx, 18), dp(ctx, 10), dp(ctx, 14), dp(ctx, 10));

        ImageView iv = new ImageView(ctx);
        iv.setImageDrawable(icon);
        int iconSize = dp(ctx, 36);
        row.addView(iv, new LinearLayout.LayoutParams(iconSize, iconSize));

        LinearLayout textColumn = new LinearLayout(ctx);
        textColumn.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tclp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tclp.leftMargin = dp(ctx, 14);
        textColumn.setLayoutParams(tclp);

        TextView labelView = new TextView(ctx);
        labelView.setText(label);
        labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        labelView.setTextColor(text(ctx));
        textColumn.addView(labelView);

        TextView pkgView = new TextView(ctx);
        pkgView.setText(packageName);
        pkgView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        pkgView.setTextColor(textSecondary(ctx));
        textColumn.addView(pkgView);
        row.addView(textColumn);

        android.widget.CheckBox cb = new android.widget.CheckBox(ctx);
        cb.setChecked(checked);
        cb.setOnCheckedChangeListener(listener);
        row.addView(cb, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        row.setClickable(true);
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cb.setChecked(!cb.isChecked()); }
        });
        return row;
    }
}
