/*
 * SPDX-FileCopyrightText: 2026 SkylineUI
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.skylineui;

import static android.view.WindowManager.LayoutParams.SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;
import android.util.Size;
import android.widget.ImageView;
import android.widget.Toast;

import com.android.systemui.res.R;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The private gallery in the share menu of other apps. Copies the photos and videos, and then
 * asks whether to delete the originals.
 *
 * Any app can start this activity, and SystemUI can read and delete every file. So take only
 * what the caller itself could read, and do nothing before the user accepts.
 */
public class PrivateGalleryAddActivity extends Activity {
    private static final String TAG = "SkylineUIPrivateGallery";

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    private volatile boolean mCancelled;
    private AlertDialog mDialog;
    private PrivateGalleryImporter mImporter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addSystemFlags(SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS);
        mImporter = new PrivateGalleryImporter(this);

        // The access to the shared items does not survive the process.
        List<Uri> uris = savedInstanceState == null ? getSharedItems() : new ArrayList<>();
        if (uris.isEmpty() || !PrivateGallery.isAvailable(this)) {
            finishWith(R.string.skylineui_private_gallery_add_failed);
            return;
        }
        askToAdd(uris);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mCancelled = true;
        mExecutor.shutdown();
        if (mDialog != null) mDialog.dismiss();
    }

    private List<Uri> getSharedItems() {
        Set<Uri> uris = new LinkedHashSet<>();
        Intent intent = getIntent();
        try {
            if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
                List<Uri> list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class);
                if (list != null) uris.addAll(list);
            } else {
                uris.add(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class));
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not read the shared items", e);
        }
        ClipData clip = intent.getClipData();
        if (uris.isEmpty() && clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                uris.add(clip.getItemAt(i).getUri());
            }
        }
        int caller = getLaunchedFromUid();
        uris.removeIf(uri -> !canRead(uri, caller));
        return new ArrayList<>(uris);
    }

    /**
     * Whether the app that started this activity can read an item. The caller that Android
     * remembers does not help: MediaStore checks each item itself, and Android does not ask it
     * while it starts an activity, so it would say no to all of them.
     */
    private boolean canRead(Uri uri, int caller) {
        if (uri == null || caller == Process.INVALID_UID
                || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())
                || PrivateGallery.AUTHORITY.equals(uri.getAuthority())) {
            Log.w(TAG, "An item cannot be shared");
            return false;
        }
        try {
            if (checkContentUriPermissionFull(uri, -1, caller,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    == PackageManager.PERMISSION_GRANTED) {
                return true;
            }
            Log.w(TAG, "The caller cannot read an item");
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not check an item", e);
        }
        return false;
    }

    private void askToAdd(List<Uri> uris) {
        ImageView preview = new ImageView(this);
        preview.setAdjustViewBounds(true);
        int padding = dp(24);
        preview.setPadding(padding, dp(16), padding, 0);
        preview.setMaxHeight(dp(220));
        mExecutor.execute(() -> {
            Bitmap bitmap = preview(uris.get(0));
            mMainHandler.post(() -> preview.setImageBitmap(bitmap));
        });
        show(new AlertDialog.Builder(this)
                .setTitle(R.string.skylineui_private_gallery_add_title)
                .setMessage(getString(R.string.skylineui_private_gallery_add_message, uris.size()))
                .setView(preview)
                .setPositiveButton(R.string.skylineui_private_gallery_add, (d, w) -> add(uris))
                .setNegativeButton(android.R.string.cancel, (d, w) -> finish()));
    }

    private void add(List<Uri> uris) {
        AlertDialog progress = show(new AlertDialog.Builder(this)
                .setTitle(R.string.skylineui_private_gallery_add_title)
                .setMessage(getString(R.string.skylineui_private_gallery_adding, 1, uris.size()))
                .setNegativeButton(android.R.string.cancel, (d, w) -> finish()));
        progress.setCanceledOnTouchOutside(false);
        mExecutor.execute(() -> {
            int added = 0;
            List<Uri> originals = new ArrayList<>();
            for (int i = 0; i < uris.size() && !mCancelled; i++) {
                String text = getString(R.string.skylineui_private_gallery_adding, i + 1,
                        uris.size());
                mMainHandler.post(() -> progress.setMessage(text));
                PrivateGalleryImporter.Result result =
                        mImporter.add(uris.get(i), () -> mCancelled);
                if (result == null) continue;
                added++;
                if (result.original != null) originals.add(result.original);
            }
            int total = added;
            mMainHandler.post(() -> onAdded(uris.size(), total, originals));
        });
    }

    private void onAdded(int requested, int added, List<Uri> originals) {
        if (mCancelled || isFinishing()) return;
        if (added < requested) {
            toast(R.string.skylineui_private_gallery_add_failed);
        }
        if (added == 0) {
            finish();
        } else if (originals.isEmpty()) {
            finishWith(R.string.skylineui_private_gallery_add_kept);
        } else {
            show(new AlertDialog.Builder(this)
                    .setTitle(R.string.skylineui_private_gallery_originals_title)
                    .setMessage(getString(R.string.skylineui_private_gallery_originals_message,
                            originals.size()))
                    .setPositiveButton(R.string.skylineui_private_gallery_delete,
                            (d, w) -> deleteOriginals(originals))
                    .setNegativeButton(R.string.skylineui_private_gallery_originals_keep,
                            (d, w) -> finish()));
        }
    }

    private void deleteOriginals(List<Uri> originals) {
        mExecutor.execute(() -> {
            boolean ok = true;
            for (Uri uri : originals) {
                ok &= mImporter.deleteOriginal(uri);
            }
            int text = ok ? R.string.skylineui_private_gallery_originals_deleted
                    : R.string.skylineui_private_gallery_originals_failed;
            mMainHandler.post(() -> finishWith(text));
        });
    }

    private Bitmap preview(Uri uri) {
        int size = dp(220);
        try {
            return getContentResolver().loadThumbnail(uri, new Size(size, size), null);
        } catch (IOException | RuntimeException e) {
            // Not every provider has thumbnails.
        }
        try {
            return ImageDecoder.decodeBitmap(
                    ImageDecoder.createSource(getContentResolver(), uri),
                    (decoder, info, source) -> decoder.setTargetSampleSize(
                            Math.max(1, info.getSize().getWidth() / size)));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Shows a dialog in the place of the current one. Leaving it closes the activity. */
    private AlertDialog show(AlertDialog.Builder builder) {
        if (mDialog != null) mDialog.dismiss();
        mDialog = builder.setOnCancelListener(d -> finish()).create();
        mDialog.getWindow().addSystemFlags(SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS);
        mDialog.show();
        return mDialog;
    }

    private void finishWith(int text) {
        toast(text);
        finish();
    }

    private void toast(int text) {
        Toast.makeText(getApplicationContext(), text, Toast.LENGTH_LONG).show();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
