/*
 * Copyright (C) 2019 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.statusbar.window;

import static android.view.WindowInsets.Type.systemBars;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.view.DisplayCutout;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.android.systemui.SkylineSurface;
import com.android.systemui.compose.ComposeInitializer;
import com.android.systemui.statusbar.data.repository.StatusBarConfigurationController;

/**
 * Status bar view
 * We now extend WindowRootView so that we can host Compose views
 */
public class StatusBarWindowView extends FrameLayout {

    public static final String TAG = "PhoneStatusBarWindowView";
    public static final boolean DEBUG = false;

    private int mLeftInset = 0;
    private int mRightInset = 0;
    private int mTopInset = 0;

    @Nullable private StatusBarConfigurationController mConfigurationController;

    @Nullable private SkylineSecondBar.HeightListener mSecondBarHeight;
    @Nullable private SkylineSecondBar mSecondBar;
    @Nullable private SkylineStatusBarItems mSecondBarItems;
    private boolean mSecondBarAllowed;
    private final Runnable mUpdateSecondBar = this::updateSecondBar;
    // Posted: the views may be changing when the theme, the configuration or the items change.
    private final Runnable mSkylineListener = () -> {
        removeCallbacks(mUpdateSecondBar);
        post(mUpdateSecondBar);
    };

    public StatusBarWindowView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setClipChildren(false);
    }

    @Override
    public void onAttachedToWindow() {
        super.onAttachedToWindow();

        ComposeInitializer.INSTANCE.onAttachedToWindow(this);
        SkylineSurface.add(getContext(), mSkylineListener);
    }

    @Override
    public void onDetachedFromWindow() {
        super.onDetachedFromWindow();

        ComposeInitializer.INSTANCE.onDetachedFromWindow(this);
        SkylineSurface.remove(mSkylineListener);
        removeCallbacks(mUpdateSecondBar);
    }

    void setSecondBarHeightListener(@NonNull SkylineSecondBar.HeightListener listener) {
        mSecondBarHeight = listener;
    }

    /** Sets the bar of this window and the icons that it can share with the second row. */
    public void setSecondBarItems(@NonNull SkylineStatusBarItems items) {
        mSecondBarItems = items;
        mSkylineListener.run();
    }

    /** Called when the bar of these items leaves the window; it may come back at once. */
    public void removeSecondBarItems(@NonNull SkylineStatusBarItems items) {
        getContext().getMainExecutor().execute(() -> {
            if (items.getBar().isAttachedToWindow() || mSecondBarItems != items) return;
            mSecondBarItems = null;
            if (mSecondBar != null) mSecondBar.setItems(null);
        });
    }

    /** Shows the fixed second row only while the first one shows its icons. */
    public void setSecondBarAllowed(boolean allowed, boolean animate) {
        mSecondBarAllowed = allowed;
        if (mSecondBar != null) mSecondBar.setAllowed(allowed, animate);
    }

    private void updateSecondBar() {
        if (!isAttachedToWindow() || mSecondBarItems == null || mSecondBarHeight == null) return;
        if (mSecondBar == null) {
            if (SkylineSurface.secondBar() == SkylineSurface.SECOND_BAR_OFF) return;
            mSecondBar = new SkylineSecondBar(getContext(), mSecondBarHeight,
                    this::updateSecondBarRegion);
            mSecondBar.setAllowed(mSecondBarAllowed, false);
            addView(mSecondBar, new LayoutParams(LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT));
            applyMargins();
        }
        mSecondBar.setItems(mSecondBarItems);
        mSecondBar.update();
    }

    /** Opens or folds the second row after a tap on the status bar. */
    public void toggleSecondBar() {
        if (mSecondBar != null) mSecondBar.toggle();
    }

    /** Folds the second row at once, for example when the shade starts to open. */
    public void foldSecondBar() {
        if (mSecondBar != null) mSecondBar.fold(false);
    }

    private void updateSecondBarRegion() {
        if (mSecondBarItems == null || mSecondBar == null) return;
        Rect bounds = new Rect();
        mSecondBarItems.getBar().setSkylineTouchableArea(
                mSecondBar.getTouchableBounds(bounds) ? bounds : null);
    }

    /**
     * Sets the {@link StatusBarConfigurationController} that is associated with the display that
     * this view is attached to.
     */
    public void setStatusBarConfigurationController(
            @NonNull StatusBarConfigurationController configurationController) {
        mConfigurationController = configurationController;
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        foldSecondBar();
        mSkylineListener.run();
        StatusBarConfigurationController configurationController = mConfigurationController;
        if (configurationController != null) {
            configurationController.onConfigurationChanged(newConfig);
        }
    }

    @Override
    public WindowInsets onApplyWindowInsets(WindowInsets windowInsets) {
        final Insets insets = windowInsets.getInsetsIgnoringVisibility(systemBars());
        mLeftInset = insets.left;
        mRightInset = insets.right;
        mTopInset = 0;
        DisplayCutout displayCutout = getRootWindowInsets().getDisplayCutout();
        if (displayCutout != null) {
            mTopInset = displayCutout.getWaterfallInsets().top;
        }
        applyMargins();
        return windowInsets;
    }

    private void applyMargins() {
        final int count = getChildCount();
        for (int i = 0; i < count; i++) {
            View child = getChildAt(i);
            if (child.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) child.getLayoutParams();
                if (lp.rightMargin != mRightInset || lp.leftMargin != mLeftInset
                        || lp.topMargin != mTopInset) {
                    lp.rightMargin = mRightInset;
                    lp.leftMargin = mLeftInset;
                    lp.topMargin = mTopInset;
                    child.requestLayout();
                }
            }
        }
    }
}
