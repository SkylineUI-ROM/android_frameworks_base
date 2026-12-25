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
import com.android.systemui.statusbar.phone.PhoneStatusBarView;

import java.util.function.IntConsumer;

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

    @Nullable private IntConsumer mSkylineExtraHeight;
    @Nullable private SkylineSecondBar mSecondBar;
    @Nullable private PhoneStatusBarView mTappedBar;
    private final Runnable mSkylineListener = () -> {
        if (SkylineSurface.secondBar() != SkylineSurface.SECOND_BAR_FOLDING) foldSecondBar();
        else if (mSecondBar != null) mSecondBar.updateBackground();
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
    }

    void setSkylineExtraHeightListener(@NonNull IntConsumer listener) {
        mSkylineExtraHeight = listener;
    }

    /** Opens or folds the second row after a tap on the status bar. */
    public void toggleSecondBar(@NonNull PhoneStatusBarView bar) {
        if (mSkylineExtraHeight == null) return;
        mTappedBar = bar;
        if (mSecondBar == null) {
            mSecondBar = new SkylineSecondBar(getContext(), mSkylineExtraHeight,
                    this::updateSecondBarRegion);
            addView(mSecondBar, new LayoutParams(LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT));
            applyMargins();
        }
        mSecondBar.toggle();
    }

    /** Folds the second row at once, for example when the shade starts to open. */
    public void foldSecondBar() {
        if (mSecondBar != null) mSecondBar.fold(false);
    }

    private void updateSecondBarRegion() {
        if (mTappedBar == null || mSecondBar == null) return;
        Rect card = new Rect();
        mTappedBar.setSkylineTouchableArea(mSecondBar.getCardBounds(card) ? card : null);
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
