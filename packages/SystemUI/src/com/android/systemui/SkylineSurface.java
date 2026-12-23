package com.android.systemui;

import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.database.Cursor;
import android.graphics.Canvas;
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

public final class SkylineSurface {
    private static final Uri URI = Uri.parse("content://com.skylineui.widgets.appearance/theme");
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ArraySet<Runnable> LISTENERS = new ArraySet<>();
    private static final ContentObserver OBSERVER = new ContentObserver(MAIN) {
        @Override public void onChange(boolean selfChange) { refresh(); }
    };
    private static final BroadcastReceiver SWITCH = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            publish(0, 100, 100);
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

    private static final int NO_QS = 32;
    private static final int NO_NOTIFICATIONS = 64;

    public static int style() {
        return (sStyle & NO_QS) == 0 ? sStyle & ~NO_NOTIFICATIONS : 0;
    }

    /** Opacity of the Quick Settings relief, from 0.3 to 1. */
    public static float qsAlpha() {
        return sQsAlpha / 100f;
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
                publish(0, 100, 100);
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
            try {
                Context user = context.createContextAsUser(UserHandle.of(
                        ActivityManager.getCurrentUser()), 0);
                try (Cursor cursor = user.getContentResolver().query(URI, null, null, null, null)) {
                    if (cursor != null && cursor.moveToFirst()) {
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
            MAIN.post(() -> {
                if (request == sGeneration) publish(result, qs, notifications);
            });
        });
    }

    private static void publish(int style, int qsAlpha, int notificationsAlpha) {
        if (style == sStyle && qsAlpha == sQsAlpha && notificationsAlpha == sNotificationsAlpha) {
            return;
        }
        sStyle = style;
        sQsAlpha = qsAlpha;
        sNotificationsAlpha = notificationsAlpha;
        for (Runnable listener : LISTENERS.toArray(new Runnable[0])) listener.run();
    }

    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path mPath = new Path();
    private int mHeight;
    private int mTheme;
    private Shader mFace;
    private Shader mRim;

    public void draw(Canvas canvas, Rect bounds, float[] radii, float density) {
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
        mPaint.setAlpha(Math.round(sNotificationsAlpha * 2.55f));
        mPaint.setShader(mFace);
        mPaint.setStyle(Paint.Style.FILL);
        canvas.drawPath(mPath, mPaint);
        mPaint.setShader(mRim);
        mPaint.setStyle(Paint.Style.STROKE);
        mPaint.setStrokeWidth(density);
        canvas.drawPath(mPath, mPaint);
        canvas.restore();
    }
}
