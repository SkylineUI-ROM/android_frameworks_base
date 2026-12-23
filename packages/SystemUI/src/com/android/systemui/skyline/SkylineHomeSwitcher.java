/*
 * Copyright (C) 2026 SkylineUI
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

package com.android.systemui.skyline;

import android.app.AlertDialog;
import android.app.role.RoleManager;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Log;

import com.android.systemui.CoreStartable;
import com.android.systemui.broadcast.BroadcastDispatcher;
import com.android.systemui.dagger.SysUISingleton;
import com.android.systemui.dagger.qualifiers.Background;
import com.android.systemui.dagger.qualifiers.Main;
import com.android.systemui.res.R;
import com.android.systemui.settings.UserTracker;
import com.android.systemui.statusbar.phone.SystemUIDialog;
import com.android.systemui.statusbar.policy.KeyguardStateController;

import java.util.List;
import java.util.concurrent.Executor;

import javax.inject.Inject;

/**
 * Follows the Skyline-Themes choice with the home app: the "System" theme keeps the
 * stock Pixel Launcher and any Skyline theme switches Home to the Skyline Launcher3.
 *
 * <p>The first time a build runs for a user, Home is not switched by theme: a clean
 * install (setup not finished yet) starts with the Pixel Launcher, and a dirty install
 * asks the user which of the two launchers to use. After that, Home only changes when
 * the theme family changes, so a launcher picked by hand stays until the next theme
 * family change, and a third-party launcher is never replaced. Pixel Launcher keeps
 * handling Recents and gestures either way.
 */
@SysUISingleton
public class SkylineHomeSwitcher implements CoreStartable {
    private static final String TAG = "SkylineHome";
    private static final Uri THEME_URI =
            Uri.parse("content://com.skylineui.widgets.appearance/theme");
    static final String PIXEL_LAUNCHER = "com.google.android.apps.nexuslauncher";
    static final String SKYLINE_LAUNCHER = "com.android.launcher3";
    /** Last theme family applied to Home for the user: 0 System, 1 Skyline. */
    private static final String APPLIED_MODE = "skylineui_home_mode";
    /** Build time of the last build that ran for the user, to tell new installs apart. */
    private static final String HOME_BUILD = "skylineui_home_build";
    private static final int MODE_SYSTEM = 0;
    private static final int MODE_SKYLINE = 1;

    private final Context mContext;
    private final UserTracker mUserTracker;
    private final Handler mBgHandler;
    private final Executor mMainExecutor;
    private final BroadcastDispatcher mBroadcastDispatcher;
    private final KeyguardStateController mKeyguardStateController;

    @Inject
    public SkylineHomeSwitcher(Context context, UserTracker userTracker,
            @Background Handler bgHandler, @Main Executor mainExecutor,
            BroadcastDispatcher broadcastDispatcher,
            KeyguardStateController keyguardStateController) {
        mContext = context;
        mUserTracker = userTracker;
        mBgHandler = bgHandler;
        mMainExecutor = mainExecutor;
        mBroadcastDispatcher = broadcastDispatcher;
        mKeyguardStateController = keyguardStateController;
    }

    @Override
    public void start() {
        mContext.getContentResolver().registerContentObserver(THEME_URI, false,
                new ContentObserver(mBgHandler) {
                    @Override
                    public void onChange(boolean selfChange) {
                        update();
                    }
                }, UserHandle.USER_ALL);
        mUserTracker.addCallback(new UserTracker.Callback() {
            @Override
            public void onUserChanged(int newUser, Context userContext) {
                update();
            }
        }, mBgHandler::post);
        // Skyline-Themes keeps the theme in credential-encrypted storage, so it can't be
        // read before the user unlocks: try again once they do.
        mBroadcastDispatcher.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent.getIntExtra(Intent.EXTRA_USER_HANDLE, UserHandle.USER_NULL)
                        == mUserTracker.getUserId()) {
                    update();
                }
            }
        }, new IntentFilter(Intent.ACTION_USER_UNLOCKED), mBgHandler::post, UserHandle.ALL);
        mBgHandler.post(this::update);
    }

    private void update() {
        final int userId = mUserTracker.getUserId();
        final int theme = readTheme(mUserTracker.getUserContext());
        if (theme < 0) return;
        final int mode = theme == 0 ? MODE_SYSTEM : MODE_SKYLINE;
        final ContentResolver resolver = mContext.getContentResolver();
        final String build = Long.toString(Build.TIME);
        if (!build.equals(Settings.Secure.getStringForUser(resolver, HOME_BUILD, userId))) {
            Settings.Secure.putStringForUser(resolver, HOME_BUILD, build, userId);
            remember(mode, userId);
            onNewBuild(userId);
            return;
        }
        if (Settings.Secure.getIntForUser(resolver, APPLIED_MODE, -1, userId) == mode) {
            return;
        }
        final String current = currentHome(userId);
        if (current != null && !PIXEL_LAUNCHER.equals(current)
                && !SKYLINE_LAUNCHER.equals(current)) {
            Log.i(TAG, "Keeping the user's launcher " + current);
            remember(mode, userId);
            return;
        }
        final String target = mode == MODE_SKYLINE ? SKYLINE_LAUNCHER : PIXEL_LAUNCHER;
        if (target.equals(current) || !isInstalled(target, userId)) {
            remember(mode, userId);
            return;
        }
        setHome(target, userId, () -> remember(mode, userId));
    }

    /** First run of this build for the user: pick Pixel on a clean install, else ask. */
    private void onNewBuild(int userId) {
        final String current = currentHome(userId);
        if (current != null && !PIXEL_LAUNCHER.equals(current)
                && !SKYLINE_LAUNCHER.equals(current)) {
            Log.i(TAG, "Keeping the user's launcher " + current);
            return;
        }
        if (!isInstalled(PIXEL_LAUNCHER, userId)) return;
        final boolean setupDone = Settings.Secure.getIntForUser(mContext.getContentResolver(),
                Settings.Secure.USER_SETUP_COMPLETE, 0, userId) != 0;
        if (!setupDone) {
            Log.i(TAG, "Clean install: starting with the Pixel Launcher");
            if (!PIXEL_LAUNCHER.equals(current)) setHome(PIXEL_LAUNCHER, userId, null);
        } else if (isInstalled(SKYLINE_LAUNCHER, userId)) {
            Log.i(TAG, "Dirty install: asking which launcher to use");
            mMainExecutor.execute(() -> askWhenUnlocked(userId));
        }
    }

    private void askWhenUnlocked(int userId) {
        if (!mKeyguardStateController.isShowing()) {
            showHomeDialog(userId);
            return;
        }
        mKeyguardStateController.addCallback(new KeyguardStateController.Callback() {
            @Override
            public void onKeyguardShowingChanged() {
                if (mKeyguardStateController.isShowing()) return;
                mKeyguardStateController.removeCallback(this);
                showHomeDialog(userId);
            }
        });
    }

    private void showHomeDialog(int userId) {
        if (userId != mUserTracker.getUserId()) return;
        final String[] packages = {PIXEL_LAUNCHER, SKYLINE_LAUNCHER};
        final CharSequence[] labels = {label(PIXEL_LAUNCHER, userId),
                label(SKYLINE_LAUNCHER, userId)};
        final AlertDialog dialog = new AlertDialog.Builder(mContext, SystemUIDialog.DEFAULT_THEME)
                .setTitle(R.string.skylineui_home_choose_title)
                .setItems(labels, (d, which) -> mBgHandler.post(() -> {
                    if (!packages[which].equals(currentHome(userId))) {
                        setHome(packages[which], userId, null);
                    }
                }))
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        SystemUIDialog.applyFlags(dialog, /* showWhenLocked= */ false);
        SystemUIDialog.registerDismissListener(dialog);
        dialog.show();
    }

    private void setHome(String target, int userId, Runnable onSuccess) {
        final RoleManager roles = mContext.getSystemService(RoleManager.class);
        roles.addRoleHolderAsUser(RoleManager.ROLE_HOME, target, 0, UserHandle.of(userId),
                mBgHandler::post, successful -> {
                    if (successful) {
                        if (onSuccess != null) onSuccess.run();
                        Log.i(TAG, "Home set to " + target);
                    } else {
                        Log.w(TAG, "Could not set Home to " + target);
                    }
                });
    }

    private String currentHome(int userId) {
        final List<String> holders = mContext.getSystemService(RoleManager.class)
                .getRoleHoldersAsUser(RoleManager.ROLE_HOME, UserHandle.of(userId));
        return holders.isEmpty() ? null : holders.get(0);
    }

    private void remember(int mode, int userId) {
        Settings.Secure.putIntForUser(mContext.getContentResolver(), APPLIED_MODE, mode, userId);
    }

    private CharSequence label(String packageName, int userId) {
        final PackageManager pm = mContext.getPackageManager();
        try {
            ApplicationInfo info = pm.getApplicationInfoAsUser(packageName, 0, userId);
            return pm.getApplicationLabel(info);
        } catch (PackageManager.NameNotFoundException e) {
            return packageName;
        }
    }

    private boolean isInstalled(String packageName, int userId) {
        try {
            mContext.getPackageManager().getPackageInfoAsUser(packageName, 0, userId);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** Returns the Skyline-Themes theme (0 System, 1-3 Skyline) or -1 if unavailable. */
    private static int readTheme(Context userContext) {
        try (Cursor cursor = userContext.getContentResolver().query(THEME_URI,
                new String[]{"theme"}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) return cursor.getInt(0);
        } catch (RuntimeException e) {
            Log.w(TAG, "Skyline-Themes is not available", e);
        }
        return -1;
    }
}
