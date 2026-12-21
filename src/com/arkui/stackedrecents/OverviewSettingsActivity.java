/*
 * Stacked Recents for Pixel Launcher - settings UI for the overview (recents) cards.
 * SPDX-License-Identifier: Apache-2.0
 *
 * Launcher icon opens this activity directly. Two sliders write Settings.System keys read by
 * OverviewCardHook inside the Pixel launcher process:
 *
 *   卡片大小  launcher_stack_overview_card_scale   70..130 %, default 100 %
 *   卡片下移  launcher_stack_overview_card_shift   0..60 dp,   default 0 dp
 *
 * Values take effect after the launcher process restarts.
 */
package com.arkui.stackedrecents;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.SeekBar;
import android.widget.TextView;

public class OverviewSettingsActivity extends Activity {
    private SeekBar mScaleSeek;
    private TextView mScaleValue;
    private SeekBar mShiftSeek;
    private TextView mShiftValue;
    private boolean mBinding;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        mScaleSeek = (SeekBar) findViewById(R.id.overview_card_scale_seek);
        mScaleValue = (TextView) findViewById(R.id.overview_card_scale_value);
        mShiftSeek = (SeekBar) findViewById(R.id.overview_card_offset_seek);
        mShiftValue = (TextView) findViewById(R.id.overview_card_offset_value);

        mScaleSeek.setMax(OverviewRect.MAX_SCALE_PERCENT - OverviewRect.MIN_SCALE_PERCENT);
        mShiftSeek.setMax(OverviewRect.MAX_SHIFT_DP);

        mBinding = true;
        bindScale(OverviewSettings.getCardScalePercent(this));
        bindShift(OverviewSettings.getCardShiftDp(this));
        mBinding = false;

        mScaleSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                int value = OverviewRect.MIN_SCALE_PERCENT + progress;
                mScaleValue.setText(getString(R.string.overview_scale_value, value));
                safeSetScale(value);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        mShiftSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                mShiftValue.setText(getString(R.string.overview_shift_value, progress));
                safeSetShift(progress);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        findViewById(R.id.overview_reset_button).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                safeSetScale(OverviewRect.DEFAULT_SCALE_PERCENT);
                safeSetShift(OverviewRect.DEFAULT_SHIFT_DP);
                mBinding = true;
                bindScale(OverviewRect.DEFAULT_SCALE_PERCENT);
                bindShift(OverviewRect.DEFAULT_SHIFT_DP);
                mBinding = false;
            }
        });
    }

    /** A write failure (disk full, read-only data dir) must not crash the settings screen. */
    private void safeSetScale(int value) {
        try {
            OverviewSettings.setCardScalePercent(this, value);
        } catch (Throwable ignored) {
        }
    }

    private void safeSetShift(int value) {
        try {
            OverviewSettings.setCardShiftDp(this, value);
        } catch (Throwable ignored) {
        }
    }

    private void bindScale(int percent) {
        mScaleSeek.setProgress(percent - OverviewRect.MIN_SCALE_PERCENT);
        mScaleValue.setText(getString(R.string.overview_scale_value, percent));
    }

    private void bindShift(int dp) {
        mShiftSeek.setProgress(dp);
        mShiftValue.setText(getString(R.string.overview_shift_value, dp));
    }
}
