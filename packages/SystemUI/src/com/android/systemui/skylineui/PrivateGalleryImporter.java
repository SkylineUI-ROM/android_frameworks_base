/*
 * SPDX-FileCopyrightText: 2026 SkylineUI
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.skylineui;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.MediaStore.Files.FileColumns;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.util.Log;
import android.webkit.MimeTypeMap;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/**
 * Copies a photo or video that another app shares into the private gallery, and finds the item
 * of MediaStore it came from, so that the user can delete it afterwards.
 */
final class PrivateGalleryImporter {
    private static final String TAG = "SkylineUIPrivateGallery";

    /** Free space to leave for the rest of the system. */
    private static final long RESERVED_BYTES = 256L * 1024 * 1024;

    /** An item of MediaStore, not the ones of the photo picker, which are read only. */
    private static final Pattern MEDIA_PATH =
            Pattern.compile("/[^/]+/(images|video)/media/\\d+|/[^/]+/file/\\d+");

    private static final String[] MEDIA_COLUMNS = {
            FileColumns._ID,
            FileColumns.VOLUME_NAME,
            FileColumns.DISPLAY_NAME,
            FileColumns.RELATIVE_PATH,
            FileColumns.DATE_TAKEN,
            FileColumns.DATE_MODIFIED,
    };

    private final Context mContext;
    private final ContentResolver mResolver;

    PrivateGalleryImporter(Context context) {
        mContext = context;
        mResolver = context.getContentResolver();
    }

    /** What was found in MediaStore with the same content as the private copy. */
    private static final class Original {
        Uri uri;
        String name;
        String relativePath;
        long date;
    }

    /** An item that is already in the private gallery. */
    static final class Result {
        /** The item to delete to leave only the private copy, or null if there is not one. */
        final Uri original;

        private Result(Uri original) {
            this.original = original;
        }
    }

    /** Copies an item, or returns null if it could not be copied. Not for the main thread. */
    Result add(Uri uri, BooleanSupplier cancelled) {
        String name = null;
        long size = -1;
        try (Cursor cursor = mResolver.query(uri, new String[] {
                OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (nameColumn >= 0) name = cursor.getString(nameColumn);
                if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) {
                    size = cursor.getLong(sizeColumn);
                }
            }
        } catch (RuntimeException e) {
            // Providers do not have to support this query.
            Log.w(TAG, "No name for a shared item", e);
        }

        File temp = null;
        try {
            String type = mResolver.getType(uri);
            if (!isMedia(type)) {
                type = name == null ? null : PrivateGallery.mimeTypeOf(name);
            }
            if (!isMedia(type)) {
                Log.w(TAG, "Not a photo or a video");
                return null;
            }

            File dir = PrivateGallery.getDir(mContext);
            if (dir.getUsableSpace() < Math.max(size, 0) + RESERVED_BYTES) {
                Log.w(TAG, "Not enough space");
                return null;
            }
            temp = File.createTempFile(PrivateGallery.TEMP_PREFIX, null, dir);
            copy(uri, temp, cancelled);

            Original original = findOriginal(uri, name, temp, cancelled);
            if (original != null) name = original.name;
            File file = PrivateGallery.newAddedFile(mContext,
                    original == null ? null : original.relativePath, fixName(name, type));
            if (cancelled.getAsBoolean() || !temp.renameTo(file)) {
                return null;
            }
            // The gallery sorts by this date.
            if (original != null && original.date > 0) {
                file.setLastModified(original.date);
            }
            return new Result(original != null && canDelete() ? original.uri : null);
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "Could not add a shared item", e);
            return null;
        } finally {
            // It does not exist any more when everything went well.
            if (temp != null) temp.delete();
        }
    }

    /** Deletes an item returned by {@link #add}. Ask the user first, Android does not. */
    boolean deleteOriginal(Uri uri) {
        try {
            return mResolver.delete(uri, null, null) > 0;
        } catch (RuntimeException e) {
            Log.e(TAG, "Could not delete an original", e);
            return false;
        }
    }

    /**
     * MediaStore hides the location of the photos from apps without this permission. Do not
     * offer to delete an original if the private copy may have lost it.
     */
    private boolean canDelete() {
        return mContext.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    private static boolean isMedia(String type) {
        return type != null && (type.startsWith("image/") || type.startsWith("video/"));
    }

    private InputStream open(Uri uri) throws IOException {
        // Do not let MediaStore convert HEVC and HDR videos.
        Bundle options = new Bundle();
        options.putBoolean(MediaStore.EXTRA_ACCEPT_ORIGINAL_MEDIA_FORMAT, true);
        AssetFileDescriptor fd = mResolver.openTypedAssetFileDescriptor(uri, "*/*", options);
        if (fd == null) throw new IOException("Nothing to read");
        return fd.createInputStream();
    }

    private void copy(Uri uri, File target, BooleanSupplier cancelled) throws IOException {
        try (InputStream in = open(uri); FileOutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[1 << 20];
            long left = target.getUsableSpace() - RESERVED_BYTES;
            for (int read; (read = in.read(buffer)) > 0; ) {
                if (cancelled.getAsBoolean()) throw new IOException("Cancelled");
                left -= read;
                if (left < 0) throw new IOException("Not enough space");
                out.write(buffer, 0, read);
            }
            out.flush();
            out.getFD().sync();
        }
        if (target.length() == 0) throw new IOException("Empty item");
    }

    /**
     * The item of MediaStore with the same bytes as the private copy. Galleries often share
     * their own URIs, so look for it by size then. What the other app says about the item is
     * never enough: only something with the same content can be deleted.
     */
    private Original findOriginal(Uri uri, String name, File copy, BooleanSupplier cancelled) {
        Uri files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL);
        String selection;
        String[] args;
        if (MediaStore.AUTHORITY.equals(uri.getAuthority())) {
            if (!MEDIA_PATH.matcher(String.valueOf(uri.getPath())).matches()) return null;
            selection = FileColumns._ID + "=?";
            args = new String[] {uri.getLastPathSegment()};
        } else {
            selection = FileColumns.SIZE + "=? AND " + FileColumns.MEDIA_TYPE + " IN ("
                    + FileColumns.MEDIA_TYPE_IMAGE + "," + FileColumns.MEDIA_TYPE_VIDEO + ")";
            args = new String[] {String.valueOf(copy.length())};
        }

        Original found = null;
        int matches = 0;
        try (Cursor cursor = mResolver.query(files, MEDIA_COLUMNS, selection, args, null)) {
            while (cursor != null && cursor.moveToNext()) {
                Uri item = ContentUris.withAppendedId(
                        MediaStore.Files.getContentUri(cursor.getString(1)), cursor.getLong(0));
                if (!sameContent(item, copy, cancelled)) continue;
                Original original = new Original();
                original.uri = item;
                original.name = cursor.getString(2);
                original.relativePath = cursor.getString(3);
                original.date = cursor.isNull(4)
                        ? cursor.getLong(5) * 1000 : cursor.getLong(4);
                if (name != null && name.equals(original.name)) return original;
                found = original;
                matches++;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not look for the original", e);
            return null;
        }
        // With several copies under other names there is no way to tell which one it was.
        return matches == 1 ? found : null;
    }

    private boolean sameContent(Uri uri, File copy, BooleanSupplier cancelled) {
        try (InputStream a = new BufferedInputStream(open(uri), 1 << 20);
             InputStream b = new BufferedInputStream(new FileInputStream(copy), 1 << 20)) {
            byte[] first = new byte[1 << 16];
            byte[] second = new byte[1 << 16];
            while (true) {
                if (cancelled.getAsBoolean()) return false;
                int read = a.readNBytes(first, 0, first.length);
                if (read != b.readNBytes(second, 0, second.length)) return false;
                if (read == 0) return true;
                if (!Arrays.equals(first, 0, read, second, 0, read)) return false;
            }
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Could not compare an item", e);
            return false;
        }
    }

    /** A plain file name whose extension says what the file is. */
    private static String fixName(String name, String type) {
        String fixed = TextUtils.isEmpty(name) ? "" : name.replaceAll("[/\\\\\\p{Cntrl}]", "_");
        while (fixed.startsWith(".")) fixed = fixed.substring(1);
        if (!isMedia(PrivateGallery.mimeTypeOf(fixed))) {
            String extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(type);
            if (extension == null) extension = type.startsWith("video/") ? "mp4" : "jpg";
            fixed = (fixed.isEmpty() ? "item" : fixed) + "." + extension;
        }
        return fixed;
    }
}
