/*
 * SPDX-FileCopyrightText: 2026 SkylineUI
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.window;

import android.app.ActivityManager;
import android.app.AlarmManager;
import android.app.StatusBarManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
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
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.android.internal.graphics.ColorUtils;
import com.android.internal.graphics.drawable.BackgroundBlurDrawable;
import com.android.internal.os.BackgroundThread;
import com.android.internal.policy.SystemBarUtils;
import com.android.systemui.Dependency;
import com.android.systemui.SkylineSurface;
import com.android.systemui.plugins.DarkIconDispatcher;
import com.android.systemui.res.R;
import com.android.systemui.statusbar.CommandQueue;
import com.android.systemui.statusbar.phone.StatusIconContainer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Second row of the status bar. It either drops below the bar when the user taps it, on top of the
 * app, and folds back by itself, or stays there as part of the bar. It only takes samples while it
 * can be seen.
 */
final class SkylineSecondBar extends FrameLayout {
    /** Receives the room, in pixels, that the row needs below the bar. */
    interface HeightListener {
        void onHeightChanged(int floating, int fixed);
    }

    /** Neighboring texts, which share a view. */
    private record Text(TextView view, List<String> keys) {}

    private static final int OPEN_MILLIS = 5000;
    private static final int SAMPLE_MILLIS = 1000;
    private static final int FIXED_SAMPLE_MILLIS = 2000;
    /** The data other than the network and the battery current hardly changes. */
    private static final int SLOW_SAMPLE_MILLIS = 30_000;
    private static final int ANIMATION_MILLIS = 220;

    private static final String BATTERY = "battery";
    private static final String NOTIFICATIONS = "notifications";
    /** Status icons of each item. They are only shown while the system would show them. */
    private static final Map<String, List<String>> SLOTS = Map.of(
            "bluetooth", List.of("bluetooth"),
            "sound", List.of("mute", "volume", "zen"),
            "vpn", List.of("vpn"),
            "mobile", List.of("stacked_mobile", "mobile", "airplane"),
            "wifi", List.of("wifi"),
            "alarmicon", List.of("alarm_clock"),
            "location", List.of("location"),
            "nfc", List.of("nfc"),
            "hotspot", List.of("hotspot"),
            "headset", List.of("headset"));

    private final float[] mRadii = new float[8];
    private final LinearLayout mCard;
    private final LinearLayout mStart;
    private final LinearLayout mEnd;
    private final HeightListener mHeight;
    private final Runnable mRegionChanged;
    private final Runnable mFold = () -> fold(true);
    private final Runnable mSample = this::sample;
    private final OnLayoutChangeListener mBarLayout =
            (view, l, t, r, b, oldL, oldT, oldR, oldB) -> post(this::alignWithBar);
    private final DarkIconDispatcher.DarkReceiver mDarkReceiver =
            new DarkIconDispatcher.DarkReceiver() {
                @Override
                public void onDarkChanged(ArrayList<Rect> areas, float intensity, int tint) {}

                @Override
                public void onDarkChangedWithContrast(ArrayList<Rect> areas, int tint,
                        int contrast) {
                    int center = getWidth() / 2;
                    for (boolean left : new boolean[]{true, false}) {
                        Rect half = new Rect(left ? 0 : center, 0, left ? center : getWidth(),
                                getHeight());
                        boolean inArea = DarkIconDispatcher.isInAreas(areas, half);
                        setTint(left != isLayoutRtl(),
                                inArea ? tint : DarkIconDispatcher.DEFAULT_ICON_TINT,
                                inArea ? contrast : DarkIconDispatcher.DEFAULT_INVERSE_ICON_TINT);
                    }
                }
            };
    private final CommandQueue.Callbacks mWindowState = new CommandQueue.Callbacks() {
        @Override
        public void setWindowState(int displayId, int window, int state) {
            if (window != StatusBarManager.WINDOW_STATUS_BAR
                    || displayId != getContext().getDisplayId()) {
                return;
            }
            mWindowShown = state != StatusBarManager.WINDOW_STATE_HIDDEN;
            updateSampling();
        }
    };
    @Nullable private SkylineStatusBarItems mItems;
    /** Changes every time the row starts or stops taking samples, to drop the late ones. */
    private volatile int mSession;
    private volatile List<Text> mTexts = List.of();
    private boolean mSampling;
    /** Whether the folding row is open. */
    private boolean mOpen;
    /** Whether the row is part of the bar. */
    private boolean mFixed;
    /** What the views of the fixed row were made for. */
    private String mFixedLook = "";
    private boolean mHasCard = true;
    private boolean mAllowed;
    private boolean mScreenOn = true;
    private boolean mWindowShown = true;
    // Only used in the background thread.
    private int mSampledSession;
    private String mInterface;
    private long mRxBytes;
    private long mTxBytes;
    private long mSampleTime;
    private long mSlowSampleTime;
    private final Map<String, String> mSlowValues = new HashMap<>();

    /**
     * @param height receives the height that the window needs below the bar
     * @param regionChanged called when {@link #getTouchableBounds} changes
     */
    SkylineSecondBar(Context context, HeightListener height, Runnable regionChanged) {
        super(context);
        mHeight = height;
        mRegionChanged = regionChanged;
        setClipChildren(false);
        setClipToPadding(false);
        mCard = new LinearLayout(context) {
            private final SkylineSurface mSurface = new SkylineSurface();
            private final Rect mBounds = new Rect();

            @Override
            protected void onDraw(Canvas canvas) {
                if (!mHasCard) return;
                mBounds.set(0, 0, getWidth(), getHeight());
                mSurface.draw(canvas, mBounds, mRadii, getResources().getDisplayMetrics().density,
                        SkylineSurface.floatingCardRelief(getContext()));
            }
        };
        mCard.setWillNotDraw(false);
        mCard.setClipChildren(false);
        mCard.setGravity(Gravity.CENTER_VERTICAL);
        mStart = side(context, Gravity.START);
        mEnd = side(context, Gravity.END);
        mCard.addView(mStart, new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        mCard.addView(mEnd, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT,
                LayoutParams.MATCH_PARENT));
        mCard.setOnClickListener(view -> fold(true));
        addView(mCard, new LayoutParams(LayoutParams.MATCH_PARENT, dp(28)));
        setVisibility(GONE);
    }

    private static LinearLayout side(Context context, int gravity) {
        LinearLayout side = new LinearLayout(context);
        side.setClipChildren(false);
        side.setGravity(gravity | Gravity.CENTER_VERTICAL);
        return side;
    }

    private static TextView label(Context context) {
        TextView view = new TextView(context);
        view.setSingleLine();
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setIncludeFontPadding(false);
        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        view.setFontFeatureSettings("tnum");
        return view;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    void setItems(@Nullable SkylineStatusBarItems items) {
        if (mItems == items) return;
        leaveFixed();
        fold(false);
        if (mItems != null) mItems.hideFromFirstRow(Set.of(), false, false);
        mItems = items;
    }

    /** Follows the options and the configuration. */
    void update() {
        int mode = SkylineSurface.secondBar();
        Configuration configuration = getResources().getConfiguration();
        boolean fixed = mItems != null
                && configuration.orientation == Configuration.ORIENTATION_PORTRAIT
                && (mode == SkylineSurface.SECOND_BAR_FIXED
                        || mode == SkylineSurface.SECOND_BAR_FIXED_CARD);
        if (fixed) {
            String look = mode + "|" + SkylineSurface.secondBarStart() + "|"
                    + SkylineSurface.secondBarEnd() + "|" + configuration.densityDpi + "|"
                    + configuration.fontScale + "|" + configuration.getLocales() + "|"
                    + configuration.uiMode + "|" + configuration.assetsSeq;
            if (mFixed && look.equals(mFixedLook)) {
                updateBackground();
            } else {
                showFixed(mode == SkylineSurface.SECOND_BAR_FIXED_CARD);
                mFixedLook = look;
            }
        } else {
            leaveFixed();
            if (mode != SkylineSurface.SECOND_BAR_FOLDING) fold(false);
            else if (mOpen) updateBackground();
        }
        hideFromFirstRow(mode != SkylineSurface.SECOND_BAR_OFF);
    }

    private void hideFromFirstRow(boolean enabled) {
        if (mItems == null) return;
        Set<String> hidden = new HashSet<>();
        if (enabled) hidden.addAll(split(SkylineSurface.secondBarHidden()));
        boolean noNotifications = hidden.contains(NOTIFICATIONS);
        if (mFixed) {
            hidden.addAll(split(SkylineSurface.secondBarStart()));
            hidden.addAll(split(SkylineSurface.secondBarEnd()));
        }
        Set<String> slots = new HashSet<>();
        for (String key : hidden) slots.addAll(SLOTS.getOrDefault(key, List.of()));
        mItems.hideFromFirstRow(slots, hidden.contains(BATTERY), noNotifications);
    }

    private static List<String> split(String keys) {
        return keys.isEmpty() ? List.of() : Arrays.asList(keys.split(","));
    }

    private void showFixed(boolean card) {
        fold(false);
        if (mFixed) release();
        else Dependency.get(CommandQueue.class).addCallback(mWindowState);
        mFixed = true;
        mHasCard = card;
        int height = Math.max(dp(card ? 22 : 20),
                getResources().getDimensionPixelSize(R.dimen.status_bar_icon_size_sp));
        build(SystemBarUtils.getStatusBarHeight(getContext()) - dp(1), height);
        mItems.getBar().findViewById(R.id.status_bar_contents)
                .addOnLayoutChangeListener(mBarLayout);
        mHeight.onHeightChanged(0, height + dp(card ? 3 : 0));
        if (!card) {
            Dependency.get(DarkIconDispatcher.class).addDarkReceiver(mDarkReceiver);
        }
        mCard.animate().cancel();
        mCard.setTranslationY(0);
        setVisibility(VISIBLE);
        showAllowed(false);
    }

    private void leaveFixed() {
        if (!mFixed) return;
        mFixed = false;
        Dependency.get(CommandQueue.class).removeCallback(mWindowState);
        release();
        setVisibility(GONE);
        mCard.setVisibility(VISIBLE);
        mHeight.onHeightChanged(0, 0);
        mRegionChanged.run();
    }

    /** Whether the first row shows its icons: not in the lock screen or below the shade. */
    void setAllowed(boolean allowed, boolean animate) {
        mAllowed = allowed;
        if (mFixed) showAllowed(animate);
    }

    private void showAllowed(boolean animate) {
        mCard.animate().cancel();
        if (mAllowed) {
            if (mCard.getVisibility() != VISIBLE) mCard.setAlpha(0);
            mCard.setVisibility(VISIBLE);
            if (animate) mCard.animate().alpha(1).setDuration(ANIMATION_MILLIS).withEndAction(null);
            else mCard.setAlpha(1);
        } else if (animate) {
            mCard.animate().alpha(0).setDuration(ANIMATION_MILLIS)
                    .withEndAction(() -> mCard.setVisibility(INVISIBLE));
        } else {
            mCard.setVisibility(INVISIBLE);
        }
        updateSampling();
    }

    @Override
    public void onScreenStateChanged(int state) {
        super.onScreenStateChanged(state);
        mScreenOn = state == SCREEN_STATE_ON;
        updateSampling();
    }

    /** Creates the items of the row. */
    private void build(int top, int height) {
        fill(mStart, split(SkylineSurface.secondBarStart()));
        fill(mEnd, split(SkylineSurface.secondBarEnd()));
        mCard.getLayoutParams().height = height;
        Arrays.fill(mRadii, height / 2f);
        int margin = mHasCard ? dp(16) : 0;
        setPadding(margin, top, margin, 0);
        alignWithBar();
        updateBackground();
    }

    private void fill(LinearLayout side, List<String> keys) {
        List<Text> texts = new ArrayList<>(mTexts);
        for (int first = 0, next; first < keys.size(); first = next) {
            next = first + 1;
            String key = keys.get(first);
            if (key.equals(NOTIFICATIONS)) {
                // Their views can only be in one place: the folding row leaves them in the bar.
                if (mFixed) {
                    mItems.moveNotifications(side, mHasCard ? getContext().getColor(
                            com.android.internal.R.color.materialColorOnSurface) : null);
                }
            } else if (key.equals(BATTERY)) {
                if (mItems != null) add(side, mItems.createBattery(side == mStart));
            } else if (SLOTS.containsKey(key)) {
                List<String> slots = new ArrayList<>(SLOTS.get(key));
                while (next < keys.size() && SLOTS.containsKey(keys.get(next))) {
                    slots.addAll(SLOTS.get(keys.get(next++)));
                }
                if (mItems != null) add(side, mItems.createIcons(slots, side == mStart));
            } else {
                while (next < keys.size() && isText(keys.get(next))) next++;
                TextView view = label(getContext());
                view.setVisibility(GONE);
                add(side, view);
                texts.add(new Text(view, keys.subList(first, next)));
            }
        }
        mTexts = List.copyOf(texts);
    }

    private static boolean isText(String key) {
        return !key.equals(NOTIFICATIONS) && !key.equals(BATTERY) && !SLOTS.containsKey(key);
    }

    private void add(LinearLayout side, View view) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, view instanceof StatusIconContainer
                        ? LayoutParams.MATCH_PARENT : LayoutParams.WRAP_CONTENT);
        params.setMarginStart(side == mEnd ? dp(6) : 0);
        params.setMarginEnd(side == mEnd ? 0 : dp(6));
        side.addView(view, params);
    }

    private void release() {
        stopSampling();
        mTexts = List.of();
        Dependency.get(DarkIconDispatcher.class).removeDarkReceiver(mDarkReceiver);
        if (mItems != null) {
            mItems.getBar().findViewById(R.id.status_bar_contents)
                    .removeOnLayoutChangeListener(mBarLayout);
            mItems.release();
        }
        mStart.removeAllViews();
        mEnd.removeAllViews();
    }

    /** Without a card, the row starts and ends where the content of the first one does. */
    private void alignWithBar() {
        int start = dp(16);
        int end = dp(16);
        if (!mHasCard && mItems != null) {
            View bar = mItems.getBar();
            View contents = bar.findViewById(R.id.status_bar_contents);
            start = bar.getPaddingStart() + contents.getPaddingStart()
                    + getResources().getDimensionPixelSize(
                            R.dimen.status_bar_left_clock_starting_padding);
            end = bar.getPaddingEnd() + contents.getPaddingEnd()
                    + getResources().getDimensionPixelSize(R.dimen.status_bar_icons_padding_end);
        }
        if (start != mCard.getPaddingStart() || end != mCard.getPaddingEnd()) {
            mCard.setPaddingRelative(start, 0, end, 0);
        }
    }

    private void setTint(boolean atStart, int tint, int contrast) {
        for (Text text : mTexts) {
            if ((text.view.getParent() == mStart) == atStart) text.view.setTextColor(tint);
        }
        if (mItems != null) {
            mItems.setTint(atStart, tint, contrast,
                    ColorUtils.calculateLuminance(tint | 0xff000000) > .5);
        }
    }

    void toggle() {
        if (mFixed) return;
        if (mOpen) fold(true);
        else open();
    }

    private void open() {
        hide();
        mOpen = true;
        mHasCard = true;
        Context context = getContext();
        build(SystemBarUtils.getStatusBarHeight(context) + dp(2), dp(28));
        mHeight.onHeightChanged(dp(34), 0);
        setVisibility(VISIBLE);
        mCard.animate().cancel();
        mCard.setVisibility(VISIBLE);
        mCard.setAlpha(0);
        mCard.setTranslationY(-dp(14));
        mCard.animate().alpha(1).translationY(0).setDuration(ANIMATION_MILLIS)
                .withEndAction(null);
        updateSampling();
        removeCallbacks(mFold);
        postDelayed(mFold, context.getSystemService(AccessibilityManager.class)
                .getRecommendedTimeoutMillis(OPEN_MILLIS, AccessibilityManager.FLAG_CONTENT_TEXT));
    }

    /** Follows the theme, the relief and the transparencies chosen for the notifications. */
    private void updateBackground() {
        if (!mHasCard) {
            mCard.setBackground(null);
            mCard.invalidate();
            return;
        }
        Context context = getContext();
        boolean blur = getViewRootImpl() != null
                && context.getSystemService(WindowManager.class).isCrossWindowBlurEnabled();
        int color = SkylineSurface.floatingCardColor(context, blur);
        if (blur) {
            BackgroundBlurDrawable background = getViewRootImpl().createBackgroundBlurDrawable();
            background.setBlurRadius(getResources().getDimensionPixelSize(
                    R.dimen.notification_background_blur_radius));
            background.setCornerRadius(mRadii[0]);
            background.setColor(color);
            mCard.setBackground(background);
        } else {
            GradientDrawable background = new GradientDrawable();
            background.setColor(color);
            background.setCornerRadius(mRadii[0]);
            mCard.setBackground(background);
        }
        mCard.invalidate();
        int tint = context.getColor(com.android.internal.R.color.materialColorOnSurface);
        setTint(true, tint, color | 0xff000000);
        setTint(false, tint, color | 0xff000000);
    }

    void fold(boolean animate) {
        if (mFixed || !mOpen && animate) return;
        mOpen = false;
        stopSampling();
        removeCallbacks(mFold);
        mCard.animate().cancel();
        if (animate && isShown()) {
            mCard.animate().alpha(0).translationY(-dp(14)).setDuration(ANIMATION_MILLIS)
                    .withEndAction(this::hide);
        } else {
            hide();
        }
    }

    private void hide() {
        if (mOpen || mFixed || getVisibility() == GONE) return;
        setVisibility(GONE);
        release();
        mHeight.onHeightChanged(0, 0);
        mRegionChanged.run();
    }

    /** Area of the window that the row needs to receive touches, or false when there is none. */
    boolean getTouchableBounds(Rect out) {
        if (getVisibility() != VISIBLE || mCard.getHeight() == 0) return false;
        out.set(getLeft() + mCard.getLeft(), getTop() + mCard.getTop(),
                getLeft() + mCard.getRight(), getTop() + mCard.getBottom());
        if (mFixed) {
            out.left = getLeft();
            out.right = getRight();
        }
        return true;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        return mFixed;
    }

    /** The fixed row behaves as the rest of the bar. This view also covers the first row. */
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!mFixed || mItems == null
                || event.getAction() == MotionEvent.ACTION_DOWN && event.getY() < mCard.getTop()) {
            return false;
        }
        return mItems.getBar().onSecondBarTouchEvent(event, mCard.getHeight());
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (changed) mRegionChanged.run();
        // The tint depends on what is behind the row.
        if (changed && mFixed && !mHasCard) {
            Dependency.get(DarkIconDispatcher.class).applyDark(mDarkReceiver);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        stopSampling();
        super.onDetachedFromWindow();
    }

    private void updateSampling() {
        boolean sampling = isAttachedToWindow() && mScreenOn
                && (mOpen || mFixed && mAllowed && mWindowShown) && !mTexts.isEmpty();
        if (sampling == mSampling) return;
        if (!sampling) {
            stopSampling();
            return;
        }
        mSampling = true;
        mSession++;
        BackgroundThread.getHandler().post(mSample);
    }

    private void stopSampling() {
        mSampling = false;
        mSession++;
        BackgroundThread.getHandler().removeCallbacks(mSample);
    }

    /** Runs in the background: the statistics and the predictions are binder calls. */
    private void sample() {
        int session = mSession;
        List<Text> texts = mTexts;
        Context context = getContext();
        long now = SystemClock.elapsedRealtime();
        boolean first = session != mSampledSession;
        if (first || now - mSlowSampleTime >= SLOW_SAMPLE_MILLIS) {
            mSlowValues.clear();
            mSlowSampleTime = now;
        }
        boolean fast = false;
        List<String> values = new ArrayList<>();
        for (Text text : texts) {
            StringBuilder value = new StringBuilder();
            for (String key : text.keys) {
                String item;
                if (key.equals("speed") || key.equals("current")) {
                    fast = true;
                    item = key.equals("speed") ? speeds(context, now, first) : item(context, key);
                } else {
                    // Not computeIfAbsent: there may be nothing to show.
                    if (!mSlowValues.containsKey(key)) mSlowValues.put(key, item(context, key));
                    item = mSlowValues.get(key);
                }
                if (item == null || item.isEmpty()) continue;
                if (value.length() > 0) value.append("  ·  ");
                value.append(item);
            }
            values.add(value.toString());
        }
        mSampledSession = session;
        int delay = !fast ? SLOW_SAMPLE_MILLIS : mFixed ? FIXED_SAMPLE_MILLIS : SAMPLE_MILLIS;
        post(() -> {
            if (session != mSession) return;
            for (int i = 0; i < texts.size(); i++) {
                TextView view = texts.get(i).view;
                if (!TextUtils.equals(view.getText(), values.get(i))) view.setText(values.get(i));
                view.setVisibility(values.get(i).isEmpty() ? GONE : VISIBLE);
            }
            BackgroundThread.getHandler().removeCallbacks(mSample);
            BackgroundThread.getHandler().postDelayed(mSample, delay);
        });
    }

    private String speeds(Context context, long now, boolean first) {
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
        long elapsed = Math.max(1, now - mSampleTime);
        String speeds = first || name == null || !name.equals(mInterface) ? speeds(0, 0)
                : speeds(Math.max(0, rx - mRxBytes) * 1000 / elapsed,
                        Math.max(0, tx - mTxBytes) * 1000 / elapsed);
        mInterface = name;
        mRxBytes = rx;
        mTxBytes = tx;
        mSampleTime = now;
        return speeds;
    }

    private static String speeds(long down, long up) {
        return "↓ " + speed(down) + "   ↑ " + speed(up);
    }

    private static String speed(long bytes) {
        if (bytes < 1_000_000) return bytes / 1000 + " KB/s";
        return String.format(Locale.getDefault(), "%.1f MB/s", bytes / 1_000_000f);
    }

    /** Text of an item, or null when it is unknown or has nothing to show. */
    private static String item(Context context, String key) {
        switch (key) {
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
                return SkylineSurface.weather(context);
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
