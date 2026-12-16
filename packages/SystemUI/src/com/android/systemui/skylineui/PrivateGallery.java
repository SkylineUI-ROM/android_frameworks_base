/*
 * SPDX-FileCopyrightText: 2026 SkylineUI
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.skylineui;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.os.UserManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * SkylineUI Lab private gallery.
 *
 * Screenshots of the chosen apps, and screen recordings if the user wants, are kept in the
 * credential encrypted storage of SystemUI instead of shared storage. No other app can list,
 * watch or read them, and MediaStore never sees them. The gallery itself lives in
 * {@link PrivateGalleryActivity}.
 */
public final class PrivateGallery {
    private static final String TAG = "SkylineUIPrivateGallery";

    /** Keep screenshots of the chosen apps in the private gallery. */
    public static final String KEY_SCREENSHOTS = "skylineui_private_gallery_screenshots";
    /** Comma separated package names, or "*" for every app. */
    public static final String KEY_APPS = "skylineui_private_gallery_apps";
    /** Keep screen recordings in the private gallery. */
    public static final String KEY_RECORDINGS = "skylineui_private_gallery_recordings";

    public static final String ALL_APPS = "*";
    public static final String DEFAULT_APPS =
            "com.instagram.android,com.whatsapp,com.whatsapp.w4b";

    public static final String AUTHORITY = "com.android.systemui.fileprovider";
    private static final String DIR_NAME = "private_gallery";

    private PrivateGallery() {}

    /**
     * Whether credential encrypted storage can be used. Until the user unlocks the device for
     * the first time after a reboot it cannot, and captures go to the normal places instead.
     */
    public static boolean isAvailable(Context context) {
        UserManager um = context.getSystemService(UserManager.class);
        return um != null && um.isUserUnlocked();
    }

    /** Whether a screenshot taken while {@code packageName} is on top stays private. */
    public static boolean keepScreenshot(Context context, int userId, String packageName) {
        if (!isAvailable(context)) {
            return false;
        }
        ContentResolver resolver = context.getContentResolver();
        if (getInt(resolver, KEY_SCREENSHOTS, userId) == 0) {
            return false;
        }
        String apps = Settings.Secure.getStringForUser(resolver, KEY_APPS, userId);
        if (apps == null) {
            apps = DEFAULT_APPS;
        }
        if (ALL_APPS.equals(apps.trim())) {
            return true;
        }
        if (TextUtils.isEmpty(packageName)) {
            return false;
        }
        return Arrays.asList(apps.split(",")).contains(packageName);
    }

    /** Whether new screen recordings stay private. */
    public static boolean keepRecording(Context context, int userId) {
        return isAvailable(context)
                && getInt(context.getContentResolver(), KEY_RECORDINGS, userId) != 0;
    }

    private static int getInt(ContentResolver resolver, String key, int userId) {
        try {
            return Settings.Secure.getIntForUser(resolver, key, 0, userId);
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not read " + key, e);
            return 0;
        }
    }

    /**
     * The private directory, in SystemUI's credential encrypted storage so the user's PIN
     * protects it. Only SystemUI can open it.
     */
    public static File getDir(Context context) {
        Context ce = context.isCredentialProtectedStorage()
                ? context : context.createCredentialProtectedStorageContext();
        File dir = new File(ce.getFilesDir(), DIR_NAME);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            Log.e(TAG, "Could not create " + dir);
        }
        moveFromDeviceStorage(context, dir);
        return dir;
    }

    /**
     * The first builds kept the gallery in SystemUI's device encrypted storage, which the PIN
     * does not protect. Move anything left there. A plain rename cannot cross the two
     * encryption policies, so copy and then delete.
     */
    private static void moveFromDeviceStorage(Context context, File ceDir) {
        Context de = context.isDeviceProtectedStorage()
                ? context : context.createDeviceProtectedStorageContext();
        File old = new File(de.getFilesDir(), DIR_NAME);
        File[] files = old.listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            File target = new File(ceDir, file.getName());
            try {
                if (!target.exists()) {
                    Files.copy(file.toPath(), target.toPath(),
                            StandardCopyOption.COPY_ATTRIBUTES);
                }
                if (!file.delete()) {
                    Log.w(TAG, "Could not delete " + file);
                }
            } catch (IOException e) {
                Log.e(TAG, "Could not move " + file + " to " + ceDir, e);
            }
        }
        if (!old.delete()) {
            Log.w(TAG, "Could not delete " + old);
        }
    }

    /** A new, not yet existing file such as {@code IMG_20261216_144532.png}. */
    public static File newFile(Context context, String prefix, String extension) {
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        File dir = getDir(context);
        File file = new File(dir, prefix + stamp + "." + extension);
        for (int i = 1; file.exists(); i++) {
            file = new File(dir, prefix + stamp + "_" + i + "." + extension);
        }
        return file;
    }

    /** A content URI that SystemUI can grant to the app the user picks. */
    public static Uri getUri(Context context, File file) {
        return FileProvider.getUriForFile(context, AUTHORITY, file);
    }

    /** Every private item, newest first. */
    public static List<File> list(Context context) {
        File[] files = getDir(context).listFiles(f -> f.isFile() && !f.getName().startsWith("."));
        List<File> result = new ArrayList<>();
        if (files != null) {
            result.addAll(Arrays.asList(files));
        }
        result.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        return result;
    }

    public static boolean isVideo(File file) {
        return file.getName().toLowerCase(Locale.ROOT).endsWith(".mp4");
    }

    public static String mimeType(File file) {
        String name = file.getName().toLowerCase(Locale.ROOT);
        if (name.endsWith(".mp4")) return "video/mp4";
        if (name.endsWith(".jpg") || name.endsWith(".jpeg")) return "image/jpeg";
        if (name.endsWith(".webp")) return "image/webp";
        return "image/png";
    }
}
