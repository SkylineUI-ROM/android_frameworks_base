/*
 * SPDX-FileCopyrightText: 2026 SkylineUI
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.window;

import android.app.ActivityManager;
import android.app.AlarmManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.icu.text.MeasureFormat;
import android.icu.util.Measure;
import android.icu.util.MeasureUnit;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.TrafficStats;
import android.os.BatteryManager;
import android.os.PowerManager;
import android.os.SystemClock;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.android.internal.graphics.drawable.BackgroundBlurDrawable;
import com.android.internal.os.BackgroundThread;
import com.android.internal.policy.SystemBarUtils;
import com.android.systemui.SkylineSurface;
import com.android.systemui.res.R;

import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.function.IntConsumer;

/**
 * Second row of the status bar. It drops below the bar when the user taps it, on top of the app,
 * and folds back by itself. It only measures the network while it is open.
 */
final class SkylineSecondBar extends FrameLayout {
    private static final int OPEN_MILLIS = 5000;
    private static final int SAMPLE_MILLIS = 1000;
    private static final int ANIMATION_MILLIS = 220;

    private final float[] mRadii = new float[8];
    private final LinearLayout mCard;
    private final TextView mStart;
    private final TextView mEnd;
    private final IntConsumer mExtraHeight;
    private final Runnable mRegionChanged;
    private final Runnable mFold = () -> fold(true);
    private final Runnable mSample = this::sample;
    /** Changes every time the row opens or closes, to drop late samples. */
    private volatile int mSession;
    private boolean mOpen;
    // Only used in the background thread.
    private int mSampledSession;
    private String mInterface;
    private long mRxBytes;
    private long mTxBytes;
    private long mSampleTime;
    private String mWeather;

    /**
     * @param extraHeight receives the height that the window needs below the bar, in pixels
     * @param regionChanged called when {@link #getCardBounds} changes
     */
    SkylineSecondBar(Context context, IntConsumer extraHeight, Runnable regionChanged) {
        super(context);
        mExtraHeight = extraHeight;
        mRegionChanged = regionChanged;
        setClipChildren(false);
        setClipToPadding(false);
        Arrays.fill(mRadii, dp(14));
        mCard = new LinearLayout(context) {
            private final SkylineSurface mSurface = new SkylineSurface();
            private final Rect mBounds = new Rect();

            @Override
            protected void onDraw(Canvas canvas) {
                mBounds.set(0, 0, getWidth(), getHeight());
                mSurface.draw(canvas, mBounds, mRadii, getResources().getDisplayMetrics().density,
                        SkylineSurface.floatingCardRelief(getContext()));
            }
        };
        mCard.setWillNotDraw(false);
        mCard.setGravity(Gravity.CENTER_VERTICAL);
        mCard.setPaddingRelative(dp(16), 0, dp(16), 0);
        mStart = label(context);
        mEnd = label(context);
        mEnd.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        mEnd.setEllipsize(TextUtils.TruncateAt.END);
        mStart.setPaddingRelative(0, 0, dp(12), 0);
        mCard.addView(mStart, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT,
                LayoutParams.MATCH_PARENT));
        mCard.addView(mEnd, new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        mCard.setOnClickListener(view -> fold(true));
        addView(mCard, new LayoutParams(LayoutParams.MATCH_PARENT, dp(28)));
        setVisibility(GONE);
    }

    private static TextView label(Context context) {
        TextView view = new TextView(context);
        view.setSingleLine();
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setIncludeFontPadding(false);
        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        view.setFontFeatureSettings("tnum");
        return view;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    void toggle() {
        if (mOpen) fold(true);
        else open();
    }

    private void open() {
        mOpen = true;
        mSession++;
        Context context = getContext();
        updateBackground();
        int text = context.getColor(com.android.internal.R.color.materialColorOnSurface);
        mStart.setTextColor(text);
        mEnd.setTextColor(text);
        mStart.setText("");
        mEnd.setText("");
        setPadding(dp(16), SystemBarUtils.getStatusBarHeight(context) + dp(2), dp(16), dp(4));
        mExtraHeight.accept(dp(34));
        setVisibility(VISIBLE);
        mCard.animate().cancel();
        mCard.setAlpha(0);
        mCard.setTranslationY(-dp(14));
        mCard.animate().alpha(1).translationY(0).setDuration(ANIMATION_MILLIS)
                .withEndAction(null);
        BackgroundThread.getHandler().post(mSample);
        removeCallbacks(mFold);
        postDelayed(mFold, context.getSystemService(AccessibilityManager.class)
                .getRecommendedTimeoutMillis(OPEN_MILLIS, AccessibilityManager.FLAG_CONTENT_TEXT));
    }

    /** Follows the theme, the relief and the transparencies chosen for the notifications. */
    void updateBackground() {
        if (!mOpen) return;
        Context context = getContext();
        boolean blur = getViewRootImpl() != null
                && context.getSystemService(WindowManager.class).isCrossWindowBlurEnabled();
        int color = SkylineSurface.floatingCardColor(context, blur);
        if (blur) {
            BackgroundBlurDrawable background = getViewRootImpl().createBackgroundBlurDrawable();
            background.setBlurRadius(getResources().getDimensionPixelSize(
                    R.dimen.notification_background_blur_radius));
            background.setCornerRadius(dp(14));
            background.setColor(color);
            mCard.setBackground(background);
        } else {
            GradientDrawable background = new GradientDrawable();
            background.setColor(color);
            background.setCornerRadius(dp(14));
            mCard.setBackground(background);
        }
        mCard.invalidate();
    }

    void fold(boolean animate) {
        if (!mOpen && animate) return;
        mOpen = false;
        mSession++;
        removeCallbacks(mFold);
        BackgroundThread.getHandler().removeCallbacks(mSample);
        mCard.animate().cancel();
        if (animate && isShown()) {
            mCard.animate().alpha(0).translationY(-dp(14)).setDuration(ANIMATION_MILLIS)
                    .withEndAction(this::hide);
        } else {
            hide();
        }
    }

    private void hide() {
        if (mOpen || getVisibility() == GONE) return;
        setVisibility(GONE);
        mExtraHeight.accept(0);
        mRegionChanged.run();
    }

    /** Bounds of the card in the window, or false when it is folded. */
    boolean getCardBounds(Rect out) {
        if (getVisibility() != VISIBLE || mCard.getHeight() == 0) return false;
        out.set(getLeft() + mCard.getLeft(), getTop() + mCard.getTop(),
                getLeft() + mCard.getRight(), getTop() + mCard.getBottom());
        return true;
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (changed) mRegionChanged.run();
    }

    @Override
    protected void onDetachedFromWindow() {
        fold(false);
        super.onDetachedFromWindow();
    }

    /** Runs in the background: the statistics and the predictions are binder calls. */
    private void sample() {
        int session = mSession;
        Context context = getContext();
        ConnectivityManager connectivity = context.getSystemService(ConnectivityManager.class);
        Network network = connectivity.getActiveNetwork();
        LinkProperties link = network == null ? null : connectivity.getLinkProperties(network);
        String name = link == null ? null : link.getInterfaceName();
        long rx = 0;
        long tx = 0;
        if (name != null) {
            // The IPv4 traffic of IPv6-only networks goes through its own interface.
            for (String part : new String[]{name, "v4-" + name}) {
                rx += Math.max(0, TrafficStats.getRxBytes(part));
                tx += Math.max(0, TrafficStats.getTxBytes(part));
            }
        }
        long now = SystemClock.elapsedRealtime();
        boolean first = session != mSampledSession || name == null || !name.equals(mInterface);
        long elapsed = Math.max(1, now - mSampleTime);
        String speeds = first ? speeds(0, 0)
                : speeds(Math.max(0, rx - mRxBytes) * 1000 / elapsed,
                        Math.max(0, tx - mTxBytes) * 1000 / elapsed);
        mSampledSession = session;
        mInterface = name;
        mRxBytes = rx;
        mTxBytes = tx;
        mSampleTime = now;
        // The weather does not change while the row is open.
        if (first) mWeather = null;
        String start = items(SkylineSurface.secondBarStart(), speeds);
        String end = items(SkylineSurface.secondBarEnd(), speeds);
        post(() -> {
            if (session != mSession || !mOpen) return;
            mStart.setText(start);
            mEnd.setText(end);
            BackgroundThread.getHandler().removeCallbacks(mSample);
            BackgroundThread.getHandler().postDelayed(mSample, SAMPLE_MILLIS);
        });
    }

    private static String speeds(long down, long up) {
        return "↓ " + speed(down) + "   ↑ " + speed(up);
    }

    private static String speed(long bytes) {
        if (bytes < 1_000_000) return bytes / 1000 + " KB/s";
        return String.format(Locale.getDefault(), "%.1f MB/s", bytes / 1_000_000f);
    }

    private String items(String keys, String speeds) {
        StringBuilder text = new StringBuilder();
        for (String key : keys.split(",")) {
            String value = item(key, speeds);
            if (value == null || value.isEmpty()) continue;
            if (text.length() > 0) text.append("  ·  ");
            text.append(value);
        }
        return text.toString();
    }

    /** Text of an item, or null when it is unknown or has nothing to show. */
    private String item(String key, String speeds) {
        Context context = getContext();
        switch (key) {
            case "speed":
                return speeds;
            case "time":
                return batteryTime(context);
            case "temp":
                Intent state = batteryState(context);
                return state == null ? null : Math.round(
                        state.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f) + " °C";
            case "current":
                // The sign of the driver depends on the device: take it from the charger instead.
                long microamps = Math.abs(context.getSystemService(BatteryManager.class)
                        .getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW));
                if (microamps == Long.MAX_VALUE || microamps == Long.MIN_VALUE) return null;
                return (isPlugged(batteryState(context)) ? "+" : "-") + microamps / 1000 + " mA";
            case "level":
                return context.getSystemService(BatteryManager.class)
                        .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) + " %";
            case "date":
                return DateFormat.format(DateFormat.getBestDateTimePattern(Locale.getDefault(),
                        "EEEdMMM"), System.currentTimeMillis()).toString();
            case "weather":
                if (mWeather == null) mWeather = SkylineSurface.weather(context);
                return mWeather;
            case "alarm":
                AlarmManager.AlarmClockInfo alarm = context.getSystemService(AlarmManager.class)
                        .getNextAlarmClock(ActivityManager.getCurrentUser());
                return alarm == null ? null : "⏰ " + DateFormat.format(
                        DateFormat.getBestDateTimePattern(Locale.getDefault(),
                                DateFormat.is24HourFormat(context) ? "EEEHm" : "EEEhm"),
                        alarm.getTriggerTime());
            default:
                return null;
        }
    }

    private static Intent batteryState(Context context) {
        return context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                Context.RECEIVER_NOT_EXPORTED);
    }

    private static boolean isPlugged(Intent state) {
        return state != null && state.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
    }

    /** Time until empty, or until full while charging. */
    private static String batteryTime(Context context) {
        Intent state = batteryState(context);
        if (state == null) return null;
        if (state.getIntExtra(BatteryManager.EXTRA_STATUS, 0)
                == BatteryManager.BATTERY_STATUS_FULL) {
            return context.getString(R.string.skyline_second_bar_full);
        }
        if (isPlugged(state)) {
            long millis = context.getSystemService(BatteryManager.class)
                    .computeChargeTimeRemaining();
            return millis > 0 ? context.getString(R.string.skyline_second_bar_until_full,
                    duration(millis)) : context.getString(R.string.skyline_second_bar_charging);
        }
        Duration left = context.getSystemService(PowerManager.class)
                .getBatteryDischargePrediction();
        return left == null || left.toMinutes() <= 0 ? null : context.getString(
                R.string.skyline_second_bar_left, duration(left.toMillis()));
    }

    /** Two units at most: days and hours, or hours and minutes. */
    private static String duration(long millis) {
        long minutes = Math.max(1, millis / 60_000);
        long hours = minutes / 60;
        MeasureFormat format = MeasureFormat.getInstance(Locale.getDefault(),
                MeasureFormat.FormatWidth.SHORT);
        if (hours >= 24) {
            return format.formatMeasures(new Measure(hours / 24, MeasureUnit.DAY),
                    new Measure(hours % 24, MeasureUnit.HOUR));
        }
        if (hours == 0) return format.formatMeasures(new Measure(minutes, MeasureUnit.MINUTE));
        return format.formatMeasures(new Measure(hours, MeasureUnit.HOUR),
                new Measure(minutes % 60, MeasureUnit.MINUTE));
    }
}
