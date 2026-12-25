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

import com.android.internal.graphics.ColorUtils;
import com.android.internal.os.BackgroundThread;
import com.android.systemui.common.shared.colors.SurfaceEffectColors;
import com.android.systemui.res.R;
import com.android.systemui.shade.ui.ShadeColors;

public final class SkylineSurface {
    private static final Uri URI = Uri.parse("content://com.skylineui.widgets.appearance/theme");
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ArraySet<Runnable> LISTENERS = new ArraySet<>();
    private static final ContentObserver OBSERVER = new ContentObserver(MAIN) {
        @Override public void onChange(boolean selfChange) { refresh(); }
    };
    private static final BroadcastReceiver SWITCH = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            publish(DEFAULT);
            refresh();
        }
    };
    private static Context sContext;
    private static int sGeneration;

    /**
     * Everything chosen in Skyline-Themes. Transparencies are percentages, or -1 to keep the
     * color of the theme.
     *
     * @param qsAlpha opacity of the Quick Settings relief in percent (30-100)
     * @param notificationsAlpha opacity of the notification relief in percent (30-100)
     * @param joined whether the notifications form a single block, as in AOSP
     * @param secondBar one of the SECOND_BAR constants
     * @param secondBarStart items at the start of the second row, separated by commas
     * @param secondBarEnd items at its end
     * @param secondBarHidden icons that are not shown in any row
     */
    private record Look(int style, int qsAlpha, int notificationsAlpha,
            int notificationsTransparency, boolean joined, int tilesTransparency,
            int panelTransparency, int secondBar, String secondBarStart, String secondBarEnd,
            String secondBarHidden) {}

    private static final int DEFAULT_TRANSPARENCY = -1;
    public static final int SECOND_BAR_OFF = 0;
    /** Opens over the app with a tap on the status bar. */
    public static final int SECOND_BAR_FOLDING = 1;
    /** Always shown, without a background; the apps start below it. */
    public static final int SECOND_BAR_FIXED = 2;
    /** Always shown, inside a card. */
    public static final int SECOND_BAR_FIXED_CARD = 3;
    private static final Look DEFAULT = new Look(0, 100, 100, DEFAULT_TRANSPARENCY, false,
            DEFAULT_TRANSPARENCY, DEFAULT_TRANSPARENCY, SECOND_BAR_OFF, "", "", "");
    private static Look sLook = DEFAULT;
    private static final int MIN_ALPHA = 30;
    /**
     * Keeps the text at 4.5:1 or more over the shade, whatever wallpaper is behind the blur, in
     * the light and dark themes.
     */
    private static final int MAX_TRANSPARENCY = 80;
    /** Transparency of the shade panel of the theme and the highest one that can be chosen. */
    private static final int THEME_PANEL_TRANSPARENCY = 28;
    private static final int MAX_PANEL_TRANSPARENCY = 45;

    private static final int NO_QS = 32;
    private static final int NO_NOTIFICATIONS = 64;

    public static int style() {
        int style = sLook.style;
        return (style & NO_QS) == 0 ? style & ~NO_NOTIFICATIONS : 0;
    }

    /** Opacity of the Quick Settings relief, from 0.3 to 1. */
    public static float qsAlpha() {
        return sLook.qsAlpha / 100f;
    }

    /**
     * Applies the chosen transparency to the background of a notification card. Only the
     * translucent color of the shade changes: heads-up, lock screen and colorized notifications
     * keep theirs.
     */
    public static int notificationColor(int color, int normalColor) {
        if (sLook.notificationsTransparency < 0 || color != normalColor
                || Color.alpha(color) == 255) {
            return color;
        }
        return withTransparency(color, readable(sLook.notificationsTransparency));
    }

    private static int withTransparency(int color, int transparency) {
        return (color & 0xffffff) | Math.round((100 - transparency) * 2.55f) << 24;
    }

    /** Lowers the transparency of a card when the panel behind it lets more light through. */
    private static int readable(int transparency) {
        int panel = Math.max(THEME_PANEL_TRANSPARENCY, sLook.panelTransparency);
        return Math.min(transparency, MAX_TRANSPARENCY * THEME_PANEL_TRANSPARENCY / panel);
    }

    /** Transparency of the inactive Quick Settings tiles in percent, or -1 for the theme's. */
    public static int tilesTransparency() {
        return sLook.tilesTransparency < 0 ? DEFAULT_TRANSPARENCY
                : readable(sLook.tilesTransparency);
    }

    /** Applies the chosen transparency to the shade panel; opaque panels (no blur) keep theirs. */
    public static int panelColor(int color) {
        if (sLook.panelTransparency < 0 || Color.alpha(color) == 255) return color;
        return withTransparency(color, sLook.panelTransparency);
    }

    /**
     * Color of a card outside the shade, over its own blur: the same mix of panel and card, with
     * their transparencies, that a notification has. It is opaque when there is no blur.
     */
    public static int floatingCardColor(Context context, boolean blur) {
        int card = SurfaceEffectColors.surfaceEffect1(context);
        int color = ColorUtils.compositeColors(notificationColor(card, card),
                panelColor(ShadeColors.shadePanel(context, blur, true)));
        return blur ? color : color | 0xff000000;
    }

    /** Opacity of the relief that goes with {@link #floatingCardColor}. */
    public static float floatingCardRelief(Context context) {
        int card = SurfaceEffectColors.surfaceEffect1(context);
        return Math.min(1f, Color.alpha(notificationColor(card, card))
                / (float) Math.max(1, Color.alpha(card)));
    }

    /** Behavior of the second row of the status bar. */
    public static int secondBar() {
        return sLook.secondBar;
    }

    /** Items chosen for the start of the second row, separated by commas. */
    public static String secondBarStart() {
        return sLook.secondBarStart;
    }

    /** Items chosen for the end of the second row, separated by commas. */
    public static String secondBarEnd() {
        return sLook.secondBarEnd;
    }

    /** Icons hidden from both rows, separated by commas. */
    public static String secondBarHidden() {
        return sLook.secondBarHidden;
    }

    /** Last weather saved by the Skyline widgets, or empty. Never asks for a new one. */
    public static String weather(Context context) {
        try {
            Context user = context.createContextAsUser(UserHandle.of(
                    ActivityManager.getCurrentUser()), 0);
            try (Cursor cursor = user.getContentResolver().query(URI, null, null, null, null)) {
                return cursor != null && cursor.moveToFirst() ? text(cursor, "weather") : "";
            }
        } catch (RuntimeException unavailable) {
            return "";
        }
    }

    /** Whether the notifications form a single block instead of separate cards. */
    public static boolean notificationsJoined() {
        return sLook.joined;
    }

    /** Space between two notifications, in pixels. */
    public static int notificationGap(Resources res) {
        return res.getDimensionPixelSize(sLook.joined
                ? R.dimen.skyline_notification_joined_gap : R.dimen.notification_divider_height);
    }

    /** Radius of the corners without an adjacent notification, in pixels. */
    public static int notificationRadius(Resources res) {
        return res.getDimensionPixelSize(sLook.joined
                ? R.dimen.skyline_notification_joined_radius : R.dimen.notification_corner_radius);
    }

    /** Radius of the corners next to another notification, in pixels. */
    public static int notificationSmallRadius(Resources res) {
        return res.getDimensionPixelSize(sLook.joined
                ? R.dimen.skyline_notification_joined_radius_small
                : R.dimen.notification_corner_radius_small);
    }

    private static int transparency(Cursor cursor, String key, int max) {
        int column = cursor.getColumnIndex(key);
        if (column < 0) return DEFAULT_TRANSPARENCY;
        return Math.max(DEFAULT_TRANSPARENCY, Math.min(max, cursor.getInt(column)));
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
                publish(DEFAULT);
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
            Look look = DEFAULT;
            try {
                Context user = context.createContextAsUser(UserHandle.of(
                        ActivityManager.getCurrentUser()), 0);
                try (Cursor cursor = user.getContentResolver().query(URI, null, null, null, null)) {
                    if (cursor != null && cursor.moveToFirst()) look = read(cursor);
                }
            } catch (RuntimeException unavailable) {
                look = DEFAULT;
            }
            Look result = look;
            MAIN.post(() -> {
                if (request == sGeneration) publish(result);
            });
        });
    }

    private static Look read(Cursor cursor) {
        int theme = cursor.getInt(cursor.getColumnIndexOrThrow("theme"));
        int shape = number(cursor, "shape");
        int style = 0;
        if (theme >= 1 && theme <= 3) {
            style = theme | (shape == 2 ? 16 : 0);
            if (disabled(cursor, "relief_qs")) style |= NO_QS;
            if (disabled(cursor, "relief_notifications")) style |= NO_NOTIFICATIONS;
        }
        int secondBar = number(cursor, "second_bar");
        return new Look(style, alpha(cursor, "relief_qs_alpha"),
                alpha(cursor, "relief_notifications_alpha"),
                transparency(cursor, "notifications_transparency", MAX_TRANSPARENCY),
                number(cursor, "notifications_joined") == 1,
                transparency(cursor, "tiles_transparency", MAX_TRANSPARENCY),
                transparency(cursor, "panel_transparency", MAX_PANEL_TRANSPARENCY),
                secondBar >= SECOND_BAR_FOLDING && secondBar <= SECOND_BAR_FIXED_CARD
                        ? secondBar : SECOND_BAR_OFF,
                text(cursor, "second_bar_start"), text(cursor, "second_bar_end"),
                text(cursor, "second_bar_hidden"));
    }

    private static String text(Cursor cursor, String key) {
        int column = cursor.getColumnIndex(key);
        String value = column < 0 ? null : cursor.getString(column);
        return value == null ? "" : value;
    }

    private static int number(Cursor cursor, String key) {
        int column = cursor.getColumnIndex(key);
        return column < 0 ? 0 : cursor.getInt(column);
    }

    private static void publish(Look look) {
        if (look.equals(sLook)) return;
        sLook = look;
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
        int theme = sLook.style & 15;
        if (theme == 0 || (sLook.style & NO_NOTIFICATIONS) != 0 || bounds.isEmpty()) return;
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
        mPaint.setAlpha(Math.round(sLook.notificationsAlpha * 2.55f * opacity * opacity));
        mPaint.setShader(mFace);
        mPaint.setStyle(Paint.Style.FILL);
        canvas.drawPath(mPath, mPaint);
        mPaint.setAlpha(Math.round(sLook.notificationsAlpha * 2.55f));
        mPaint.setShader(mRim);
        mPaint.setStyle(Paint.Style.STROKE);
        mPaint.setStrokeWidth(density);
        canvas.drawPath(mPath, mPaint);
        canvas.restore();
    }
}
