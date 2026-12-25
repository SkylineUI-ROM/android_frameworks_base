package com.android.systemui;

import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Resources;
import android.database.ContentObserver;
import android.database.Cursor;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Shader;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.util.ArraySet;

import com.android.internal.os.BackgroundThread;
import com.android.systemui.res.R;

public final class SkylineSurface {
    private static final Uri URI = Uri.parse("content://com.skylineui.widgets.appearance/theme");
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ArraySet<Runnable> LISTENERS = new ArraySet<>();
    private static final ContentObserver OBSERVER = new ContentObserver(MAIN) {
        @Override public void onChange(boolean selfChange) { refresh(); }
    };
    private static final BroadcastReceiver SWITCH = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            publish(0, 100, 100, DEFAULT_TRANSPARENCY, false);
            refresh();
        }
    };
    private static Context sContext;
    private static int sGeneration;
    private static int sStyle;
    /** Relief opacity in percent chosen in Skyline-Themes (30-100). */
    private static int sQsAlpha = 100;
    private static int sNotificationsAlpha = 100;
    private static final int MIN_ALPHA = 30;
    /** Notification card transparency in percent, or -1 to keep the color of the theme. */
    private static int sNotificationsTransparency = -1;
    private static final int DEFAULT_TRANSPARENCY = -1;
    /**
     * Keeps the text at 4.5:1 or more over the shade, whatever wallpaper is behind the blur, in
     * the light and dark themes.
     */
    private static final int MAX_TRANSPARENCY = 80;

    /** Whether the notifications form a single block, as in AOSP, instead of separate cards. */
    private static boolean sNotificationsJoined;

    private static final int NO_QS = 32;
    private static final int NO_NOTIFICATIONS = 64;

    public static int style() {
        return (sStyle & NO_QS) == 0 ? sStyle & ~NO_NOTIFICATIONS : 0;
    }

    /** Opacity of the Quick Settings relief, from 0.3 to 1. */
    public static float qsAlpha() {
        return sQsAlpha / 100f;
    }

    /**
     * Applies the chosen transparency to the background of a notification card. Only the
     * translucent color of the shade changes: heads-up, lock screen and colorized notifications
     * keep theirs.
     */
    public static int notificationColor(int color, int normalColor) {
        if (sNotificationsTransparency < 0 || color != normalColor || Color.alpha(color) == 255) {
            return color;
        }
        return (color & 0xffffff) | Math.round((100 - sNotificationsTransparency) * 2.55f) << 24;
    }

    /** Whether the notifications form a single block instead of separate cards. */
    public static boolean notificationsJoined() {
        return sNotificationsJoined;
    }

    /** Space between two notifications, in pixels. */
    public static int notificationGap(Resources res) {
        return res.getDimensionPixelSize(sNotificationsJoined
                ? R.dimen.skyline_notification_joined_gap : R.dimen.notification_divider_height);
    }

    /** Radius of the corners without an adjacent notification, in pixels. */
    public static int notificationRadius(Resources res) {
        return res.getDimensionPixelSize(sNotificationsJoined
                ? R.dimen.skyline_notification_joined_radius : R.dimen.notification_corner_radius);
    }

    /** Radius of the corners next to another notification, in pixels. */
    public static int notificationSmallRadius(Resources res) {
        return res.getDimensionPixelSize(sNotificationsJoined
                ? R.dimen.skyline_notification_joined_radius_small
                : R.dimen.notification_corner_radius_small);
    }

    private static int transparency(Cursor cursor) {
        int column = cursor.getColumnIndex("notifications_transparency");
        if (column < 0) return DEFAULT_TRANSPARENCY;
        return Math.max(DEFAULT_TRANSPARENCY, Math.min(MAX_TRANSPARENCY, cursor.getInt(column)));
    }

    private static int alpha(Cursor cursor, String key) {
        int column = cursor.getColumnIndex(key);
        if (column < 0) return 100;
        return Math.max(MIN_ALPHA, Math.min(100, cursor.getInt(column)));
    }

    private static boolean disabled(Cursor cursor, String key) {
        int column = cursor.getColumnIndex(key);
        return column >= 0 && cursor.getInt(column) == 0;
    }

    public static void add(Context context, Runnable listener) {
        if (!LISTENERS.add(listener)) return;
        if (LISTENERS.size() == 1) {
            sContext = context.getApplicationContext();
            if (sContext == null) sContext = context;
            try {
                sContext.getContentResolver().registerContentObserver(URI, false, OBSERVER,
                        UserHandle.USER_ALL);
                IntentFilter filter = new IntentFilter(Intent.ACTION_USER_SWITCHED);
                filter.addAction(Intent.ACTION_USER_UNLOCKED);
                sContext.registerReceiverAsUser(SWITCH, UserHandle.ALL, filter, null, MAIN);
            } catch (SecurityException unavailable) {
                publish(0, 100, 100, DEFAULT_TRANSPARENCY, false);
            }
            refresh();
        }
        listener.run();
    }

    public static void remove(Runnable listener) {
        if (!LISTENERS.remove(listener) || !LISTENERS.isEmpty()) return;
        sGeneration++;
        sContext.getContentResolver().unregisterContentObserver(OBSERVER);
        try {
            sContext.unregisterReceiver(SWITCH);
        } catch (IllegalArgumentException ignored) {
        }
        sContext = null;
    }

    private static void refresh() {
        Context context = sContext;
        if (context == null) return;
        int request = ++sGeneration;
        BackgroundThread.getHandler().post(() -> {
            int style = 0;
            int qsAlpha = 100;
            int notificationsAlpha = 100;
            int transparency = DEFAULT_TRANSPARENCY;
            boolean joined = false;
            try {
                Context user = context.createContextAsUser(UserHandle.of(
                        ActivityManager.getCurrentUser()), 0);
                try (Cursor cursor = user.getContentResolver().query(URI, null, null, null, null)) {
                    if (cursor != null && cursor.moveToFirst()) {
                        transparency = transparency(cursor);
                        int joinedColumn = cursor.getColumnIndex("notifications_joined");
                        joined = joinedColumn >= 0 && cursor.getInt(joinedColumn) == 1;
                        int theme = cursor.getInt(cursor.getColumnIndexOrThrow("theme"));
                        int column = cursor.getColumnIndex("shape");
                        int shape = column < 0 ? 0 : cursor.getInt(column);
                        if (theme >= 1 && theme <= 3) {
                            style = theme | (shape == 2 ? 16 : 0);
                            if (disabled(cursor, "relief_qs")) style |= NO_QS;
                            if (disabled(cursor, "relief_notifications")) style |= NO_NOTIFICATIONS;
                            qsAlpha = alpha(cursor, "relief_qs_alpha");
                            notificationsAlpha = alpha(cursor, "relief_notifications_alpha");
                        }
                    }
                }
            } catch (RuntimeException unavailable) {
                style = 0;
            }
            int result = style;
            int qs = qsAlpha;
            int notifications = notificationsAlpha;
            int cards = transparency;
            boolean block = joined;
            MAIN.post(() -> {
                if (request == sGeneration) publish(result, qs, notifications, cards, block);
            });
        });
    }

    private static void publish(int style, int qsAlpha, int notificationsAlpha,
            int notificationsTransparency, boolean notificationsJoined) {
        if (style == sStyle && qsAlpha == sQsAlpha && notificationsAlpha == sNotificationsAlpha
                && notificationsTransparency == sNotificationsTransparency
                && notificationsJoined == sNotificationsJoined) {
            return;
        }
        sStyle = style;
        sQsAlpha = qsAlpha;
        sNotificationsAlpha = notificationsAlpha;
        sNotificationsTransparency = notificationsTransparency;
        sNotificationsJoined = notificationsJoined;
        for (Runnable listener : LISTENERS.toArray(new Runnable[0])) listener.run();
    }

    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path mPath = new Path();
    private int mHeight;
    private int mTheme;
    private Shader mFace;
    private Shader mRim;

    /**
     * @param opacity opacity of the card relative to the one of the theme, up to 1. The shading
     *                fades with the card so that it does not lower the contrast of the text.
     */
    public void draw(Canvas canvas, Rect bounds, float[] radii, float density, float opacity) {
        int theme = sStyle & 15;
        if (theme == 0 || (sStyle & NO_NOTIFICATIONS) != 0 || bounds.isEmpty()) return;
        if (mHeight != bounds.height() || mTheme != theme) {
            mHeight = bounds.height();
            mTheme = theme;
            int light = theme == 2 ? 0xffddb5 : theme == 1 ? 0xdcf6ff : 0xffffff;
            mFace = new LinearGradient(0, 0, 0, mHeight,
                    new int[]{0x29000000 | light, 0x06ffffff, 0x00000000, 0x30000000},
                    new float[]{0, .24f, .78f, 1}, Shader.TileMode.CLAMP);
            mRim = new LinearGradient(0, 0, 0, mHeight,
                    new int[]{0x85000000 | light, 0x24ffffff, 0x12000000, 0x69000000},
                    null, Shader.TileMode.CLAMP);
        }
        canvas.save();
        canvas.translate(bounds.left, bounds.top);
        float inset = density * .5f;
        mPath.rewind();
        mPath.addRoundRect(inset, inset, bounds.width() - inset, mHeight - inset, radii,
                Path.Direction.CW);
        mPaint.setAlpha(Math.round(sNotificationsAlpha * 2.55f * opacity * opacity));
        mPaint.setShader(mFace);
        mPaint.setStyle(Paint.Style.FILL);
        canvas.drawPath(mPath, mPaint);
        mPaint.setAlpha(Math.round(sNotificationsAlpha * 2.55f));
        mPaint.setShader(mRim);
        mPaint.setStyle(Paint.Style.STROKE);
        mPaint.setStrokeWidth(density);
        canvas.drawPath(mPath, mPaint);
        canvas.restore();
    }
}
