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
import android.webkit.MimeTypeMap;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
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
 * {@link PrivateGalleryActivity}. Photos and videos of other apps arrive through
 * {@link PrivateGalleryAddActivity}.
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
    /**
     * Added items are in directories with this prefix and the encoded path they had in shared
     * storage, such as DCIM/Camera/, to be able to put them back there.
     */
    private static final String ADDED_PREFIX = "from_";
    /** Items that are still being copied. The dot keeps them out of the gallery. */
    static final String TEMP_PREFIX = ".adding_";
    private static final long TEMP_MAX_AGE_MS = 60 * 60 * 1000;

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

    /** A new, not yet existing file for an item that was at a path of shared storage. */
    static File newAddedFile(Context context, String relativePath, String name)
            throws IOException {
        String dirName = ADDED_PREFIX + (relativePath == null ? "" : Uri.encode(relativePath));
        if (dirName.length() > 255) dirName = ADDED_PREFIX;
        File dir = new File(getDir(context), dirName);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("Could not create " + dir);
        }
        int dot = name.lastIndexOf('.');
        String extension = name.substring(dot);
        String base = name.substring(0, dot);
        // A file name has at most 255 bytes, and a character at most 4.
        if (base.length() > 50 && name.getBytes(StandardCharsets.UTF_8).length > 240) {
            base = base.substring(0, 50);
        }
        File file = new File(dir, base + extension);
        for (int i = 1; file.exists(); i++) {
            file = new File(dir, base + "_" + i + extension);
        }
        return file;
    }

    /** Whether the user added this item from another app. */
    static boolean isAdded(File file) {
        return file.getParentFile().getName().startsWith(ADDED_PREFIX);
    }

    /** The path that an added item had in shared storage, or null. */
    static String getOriginalPath(File file) {
        String path = isAdded(file) ? Uri.decode(
                file.getParentFile().getName().substring(ADDED_PREFIX.length())) : null;
        return TextUtils.isEmpty(path) ? null : path;
    }

    /** A content URI that SystemUI can grant to the app the user picks. */
    public static Uri getUri(Context context, File file) {
        return FileProvider.getUriForFile(context, AUTHORITY, file);
    }

    /** Every private item, newest first. */
    public static List<File> list(Context context) {
        List<File> result = new ArrayList<>();
        File[] files = getDir(context).listFiles();
        for (File file : files == null ? new File[0] : files) {
            if (file.isDirectory() && file.getName().startsWith(ADDED_PREFIX)) {
                File[] added = file.listFiles();
                if (added != null) result.addAll(Arrays.asList(added));
            } else if (file.isFile() && !file.getName().startsWith(".")) {
                result.add(file);
            } else if (file.getName().startsWith(TEMP_PREFIX)
                    && System.currentTimeMillis() - file.lastModified() > TEMP_MAX_AGE_MS) {
                // The process stopped in the middle of a copy.
                file.delete();
            }
        }
        result.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        return result;
    }

    public static boolean isVideo(File file) {
        return mimeType(file).startsWith("video/");
    }

    public static String mimeType(File file) {
        String type = mimeTypeOf(file.getName());
        return type == null ? "image/png" : type;
    }

    /** The type that the extension of a name stands for, or null. */
    static String mimeTypeOf(String name) {
        int dot = name.lastIndexOf('.');
        if (dot < 0) return null;
        String extension = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
    }
}
