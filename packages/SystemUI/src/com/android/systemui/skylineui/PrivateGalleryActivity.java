/*
 * SPDX-FileCopyrightText: 2026 SkylineUI
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.skylineui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.hardware.biometrics.BiometricManager.Authenticators;
import android.hardware.biometrics.BiometricPrompt;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Log;
import android.util.LruCache;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import com.android.systemui.res.R;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * SkylineUI Lab private gallery. Opens only after fingerprint, face or screen lock, hides its
 * content from screenshots and recents, and locks again as soon as it leaves the screen.
 */
public class PrivateGalleryActivity extends Activity {
    private static final String TAG = "SkylineUIPrivateGallery";
    private static final int COLUMNS = 3;

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> mThumbs = new LruCache<>(60);
    private final List<File> mFiles = new ArrayList<>();

    private boolean mUnlocked;
    private FrameLayout mRoot;
    private GridView mGrid;
    private TextView mEmpty;
    private GalleryAdapter mAdapter;
    private CancellationSignal mAuthCancel;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Keep the private gallery out of screenshots, screen recordings and recents.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setTitle(R.string.skylineui_private_gallery_title);

        mRoot = new FrameLayout(this);
        mRoot.setBackgroundColor(Color.BLACK);
        mGrid = new GridView(this);
        mGrid.setNumColumns(COLUMNS);
        int gap = dp(2);
        mGrid.setHorizontalSpacing(gap);
        mGrid.setVerticalSpacing(gap);
        mGrid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        mGrid.setFitsSystemWindows(true);
        mGrid.setClipToPadding(false);
        mAdapter = new GalleryAdapter();
        mGrid.setAdapter(mAdapter);
        mGrid.setOnItemClickListener((parent, view, position, id) -> open(mFiles.get(position)));
        mGrid.setOnItemLongClickListener((parent, view, position, id) -> {
            showActions(mFiles.get(position), null);
            return true;
        });
        mEmpty = new TextView(this);
        mEmpty.setText(R.string.skylineui_private_gallery_empty);
        mEmpty.setTextColor(Color.LTGRAY);
        mEmpty.setGravity(Gravity.CENTER);
        mEmpty.setPadding(dp(32), 0, dp(32), 0);
        mRoot.addView(mGrid, new FrameLayout.LayoutParams(-1, -1));
        mRoot.addView(mEmpty, new FrameLayout.LayoutParams(-1, -1));
        mRoot.setVisibility(View.INVISIBLE);
        setContentView(mRoot);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mUnlocked) {
            reload();
        } else {
            authenticate();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Lock again whenever the gallery leaves the screen.
        if (!isChangingConfigurations()) {
            mUnlocked = false;
            mRoot.setVisibility(View.INVISIBLE);
            mRoot.removeAllViews();
            mRoot.addView(mGrid, new FrameLayout.LayoutParams(-1, -1));
            mRoot.addView(mEmpty, new FrameLayout.LayoutParams(-1, -1));
            mThumbs.evictAll();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (mAuthCancel != null) mAuthCancel.cancel();
        mExecutor.shutdownNow();
    }

    private void authenticate() {
        if (mAuthCancel != null) return;
        mAuthCancel = new CancellationSignal();
        BiometricPrompt prompt = new BiometricPrompt.Builder(this)
                .setTitle(getString(R.string.skylineui_private_gallery_title))
                .setSubtitle(getString(R.string.skylineui_private_gallery_unlock))
                .setAllowedAuthenticators(Authenticators.BIOMETRIC_STRONG
                        | Authenticators.DEVICE_CREDENTIAL)
                .build();
        prompt.authenticate(mAuthCancel, getMainExecutor(),
                new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(
                            BiometricPrompt.AuthenticationResult result) {
                        mAuthCancel = null;
                        mUnlocked = true;
                        mRoot.setVisibility(View.VISIBLE);
                        reload();
                    }

                    @Override
                    public void onAuthenticationError(int errorCode, CharSequence errString) {
                        mAuthCancel = null;
                        finish();
                    }
                });
    }

    private void reload() {
        mExecutor.execute(() -> {
            List<File> files = PrivateGallery.list(this);
            mMainHandler.post(() -> {
                mFiles.clear();
                mFiles.addAll(files);
                mAdapter.notifyDataSetChanged();
                mEmpty.setVisibility(mFiles.isEmpty() ? View.VISIBLE : View.GONE);
            });
        });
    }

    /** Full screen viewer with share, move and delete. */
    private void open(File file) {
        FrameLayout viewer = new FrameLayout(this);
        viewer.setBackgroundColor(Color.BLACK);
        viewer.setFitsSystemWindows(true);
        if (PrivateGallery.isVideo(file)) {
            VideoView video = new VideoView(this);
            video.setVideoPath(file.getAbsolutePath());
            video.setOnPreparedListener(mp -> mp.setLooping(true));
            viewer.addView(video, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
            video.start();
        } else {
            ImageView image = new ImageView(this);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            mExecutor.execute(() -> {
                Bitmap bitmap = decodeScaled(file, getResources().getDisplayMetrics().widthPixels);
                mMainHandler.post(() -> image.setImageBitmap(bitmap));
            });
            viewer.addView(image, new FrameLayout.LayoutParams(-1, -1));
        }

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(0xAA000000);
        bar.setGravity(Gravity.CENTER);
        Runnable close = () -> {
            mRoot.removeView(viewer);
            reload();
        };
        bar.addView(button(R.string.skylineui_private_gallery_share, v -> share(file)));
        bar.addView(button(R.string.skylineui_private_gallery_move, v -> moveToGallery(file,
                close)));
        bar.addView(button(R.string.skylineui_private_gallery_delete, v -> confirmDelete(file,
                close)));
        bar.addView(button(R.string.skylineui_private_gallery_close, v -> close.run()));
        viewer.addView(bar, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        viewer.setOnClickListener(v -> { });
        mRoot.addView(viewer, new FrameLayout.LayoutParams(-1, -1));
    }

    private void showActions(File file, Runnable after) {
        String[] items = {
                getString(R.string.skylineui_private_gallery_share),
                getString(R.string.skylineui_private_gallery_move),
                getString(R.string.skylineui_private_gallery_delete),
        };
        new AlertDialog.Builder(this)
                .setItems(items, (d, which) -> {
                    if (which == 0) share(file);
                    else if (which == 1) moveToGallery(file, this::reload);
                    else confirmDelete(file, this::reload);
                })
                .show();
    }

    private Button button(int text, View.OnClickListener listener) {
        Button button = new Button(this, null, android.R.attr.borderlessButtonStyle);
        button.setText(text);
        button.setTextColor(Color.WHITE);
        button.setOnClickListener(listener);
        button.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
        return button;
    }

    private void share(File file) {
        Uri uri = PrivateGallery.getUri(this, file);
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType(PrivateGallery.mimeType(file))
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(android.content.ClipData.newRawUri(null, uri));
        startActivity(Intent.createChooser(send, null)
                .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, new ComponentName[] {
                        new ComponentName(this, PrivateGalleryAddActivity.class)})
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
    }

    /** Where an item goes in shared storage. Added items return to where they were. */
    private static String targetPath(File file, boolean video) {
        String path = PrivateGallery.getOriginalPath(file);
        if (path != null) {
            // MediaStore only takes photos and videos in these directories.
            String top = path.split(File.separator)[0];
            if (Environment.DIRECTORY_DCIM.equals(top)
                    || Environment.DIRECTORY_PICTURES.equals(top)
                    || (video && Environment.DIRECTORY_MOVIES.equals(top))) {
                return path;
            }
        }
        if (video) return Environment.DIRECTORY_MOVIES;
        return PrivateGallery.isAdded(file) ? Environment.DIRECTORY_PICTURES
                : Environment.DIRECTORY_PICTURES + File.separator
                        + Environment.DIRECTORY_SCREENSHOTS;
    }

    /** Copies the item to shared storage and removes the private copy. */
    private void moveToGallery(File file, Runnable after) {
        mExecutor.execute(() -> {
            boolean video = PrivateGallery.isVideo(file);
            ContentResolver resolver = getContentResolver();
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, file.getName());
            values.put(MediaStore.MediaColumns.MIME_TYPE, PrivateGallery.mimeType(file));
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, targetPath(file, video));
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri collection = video
                    ? MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    : MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            boolean ok = false;
            Uri target = null;
            try {
                target = resolver.insert(collection, values);
                if (target != null) {
                    try (InputStream in = new FileInputStream(file);
                         OutputStream out = resolver.openOutputStream(target, "w")) {
                        in.transferTo(out);
                    }
                    ContentValues publish = new ContentValues();
                    publish.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    resolver.update(target, publish, null, null);
                    ok = file.delete();
                }
            } catch (Exception e) {
                Log.e(TAG, "Could not move " + file.getName(), e);
                if (target != null) resolver.delete(target, null, null);
            }
            final boolean done = ok;
            mMainHandler.post(() -> {
                Toast.makeText(this, done ? R.string.skylineui_private_gallery_moved
                        : R.string.skylineui_private_gallery_failed, Toast.LENGTH_SHORT).show();
                if (after != null) after.run();
            });
        });
    }

    private void confirmDelete(File file, Runnable after) {
        new AlertDialog.Builder(this)
                .setMessage(R.string.skylineui_private_gallery_delete_confirm)
                .setPositiveButton(R.string.skylineui_private_gallery_delete, (d, w) -> {
                    if (!file.delete()) {
                        Log.w(TAG, "Could not delete " + file.getName());
                    }
                    if (after != null) after.run();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private Bitmap thumbnail(File file, int size) {
        Bitmap cached = mThumbs.get(file.getPath());
        if (cached != null) return cached;
        Bitmap bitmap = null;
        try {
            bitmap = PrivateGallery.isVideo(file)
                    ? ThumbnailUtils.createVideoThumbnail(file, new Size(size, size), null)
                    : ThumbnailUtils.createImageThumbnail(file, new Size(size, size), null);
        } catch (Exception e) {
            Log.w(TAG, "No thumbnail for " + file.getName(), e);
        }
        if (bitmap != null) mThumbs.put(file.getPath(), bitmap);
        return bitmap;
    }

    private static Bitmap decodeScaled(File file, int targetWidth) {
        try {
            // Unlike BitmapFactory, this turns the photos of the camera the right way up.
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file),
                    (decoder, info, source) -> decoder.setTargetSampleSize(
                            Math.max(1, info.getSize().getWidth() / targetWidth)));
        } catch (IOException e) {
            Log.w(TAG, "Could not decode " + file.getName(), e);
            return null;
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private class GalleryAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return mFiles.size();
        }

        @Override
        public Object getItem(int position) {
            return mFiles.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            ImageView view = convertView instanceof ImageView ? (ImageView) convertView
                    : new ImageView(PrivateGalleryActivity.this);
            int size = parent.getWidth() > 0 ? parent.getWidth() / COLUMNS : dp(120);
            view.setLayoutParams(new GridView.LayoutParams(-1, size));
            view.setScaleType(ImageView.ScaleType.CENTER_CROP);
            view.setBackgroundColor(0xFF202124);
            File file = mFiles.get(position);
            view.setTag(file.getPath());
            Bitmap cached = mThumbs.get(file.getPath());
            view.setImageBitmap(cached);
            if (cached == null) {
                mExecutor.execute(() -> {
                    Bitmap bitmap = thumbnail(file, size);
                    mMainHandler.post(() -> {
                        if (file.getPath().equals(view.getTag())) view.setImageBitmap(bitmap);
                    });
                });
            }
            return view;
        }
    }
}
