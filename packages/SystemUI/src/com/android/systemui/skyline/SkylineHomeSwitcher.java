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

import android.app.role.RoleManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Log;

import com.android.systemui.CoreStartable;
import com.android.systemui.dagger.SysUISingleton;
import com.android.systemui.dagger.qualifiers.Background;
import com.android.systemui.settings.UserTracker;

import java.util.List;

import javax.inject.Inject;

/**
 * Follows the Skyline-Themes choice with the home app: the "System" theme keeps the
 * stock Pixel Launcher and any Skyline theme switches Home to the Skyline Launcher3.
 *
 * <p>Home only changes when the theme family changes, so a launcher picked by hand in
 * Settings stays until the next theme family change, and a third-party launcher is never
 * replaced. Pixel Launcher keeps handling Recents and gestures either way.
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
    private static final int MODE_SYSTEM = 0;
    private static final int MODE_SKYLINE = 1;

    private final Context mContext;
    private final UserTracker mUserTracker;
    private final Handler mBgHandler;

    @Inject
    public SkylineHomeSwitcher(Context context, UserTracker userTracker,
            @Background Handler bgHandler) {
        mContext = context;
        mUserTracker = userTracker;
        mBgHandler = bgHandler;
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
        mBgHandler.post(this::update);
    }

    private void update() {
        final int userId = mUserTracker.getUserId();
        final int theme = readTheme(mUserTracker.getUserContext());
        if (theme < 0) return;
        final int mode = theme == 0 ? MODE_SYSTEM : MODE_SKYLINE;
        if (Settings.Secure.getIntForUser(mContext.getContentResolver(), APPLIED_MODE, -1,
                userId) == mode) {
            return;
        }
        final UserHandle user = UserHandle.of(userId);
        final RoleManager roles = mContext.getSystemService(RoleManager.class);
        final List<String> holders = roles.getRoleHoldersAsUser(RoleManager.ROLE_HOME, user);
        final String current = holders.isEmpty() ? null : holders.get(0);
        final String target = mode == MODE_SKYLINE ? SKYLINE_LAUNCHER : PIXEL_LAUNCHER;
        if (current != null && !PIXEL_LAUNCHER.equals(current)
                && !SKYLINE_LAUNCHER.equals(current)) {
            Log.i(TAG, "Keeping the user's launcher " + current);
            remember(mode, userId);
            return;
        }
        if (target.equals(current) || !isInstalled(target, userId)) {
            remember(mode, userId);
            return;
        }
        roles.addRoleHolderAsUser(RoleManager.ROLE_HOME, target, 0, user, mBgHandler::post,
                successful -> {
                    if (successful) {
                        remember(mode, userId);
                        Log.i(TAG, "Home set to " + target + " for theme " + theme);
                    } else {
                        Log.w(TAG, "Could not set Home to " + target);
                    }
                });
    }

    private void remember(int mode, int userId) {
        Settings.Secure.putIntForUser(mContext.getContentResolver(), APPLIED_MODE, mode, userId);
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
