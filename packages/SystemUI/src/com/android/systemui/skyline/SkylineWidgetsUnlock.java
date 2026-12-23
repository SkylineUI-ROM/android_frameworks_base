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

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.UserHandle;

import com.android.systemui.CoreStartable;
import com.android.systemui.broadcast.BroadcastDispatcher;
import com.android.systemui.broadcast.BroadcastSender;
import com.android.systemui.dagger.SysUISingleton;
import com.android.systemui.dagger.qualifiers.Background;
import com.android.systemui.settings.UserTracker;

import java.util.concurrent.Executor;

import javax.inject.Inject;

/**
 * Tells the Skyline-Themes widgets each time the user unlocks the phone, so they refresh the
 * weather then instead of waking the phone up for it while it sleeps. Apps can't receive
 * ACTION_USER_PRESENT from their manifest, so it is forwarded to a receiver that only callers
 * holding STATUS_BAR_SERVICE (SystemUI) can reach.
 */
@SysUISingleton
public class SkylineWidgetsUnlock implements CoreStartable {
    private static final String ACTION = "com.skylineui.widgets.action.USER_PRESENT";
    private static final ComponentName RECEIVER =
            new ComponentName("com.skylineui.widgets", "com.skylineui.widgets.UserPresent");

    private final BroadcastDispatcher mBroadcastDispatcher;
    private final BroadcastSender mBroadcastSender;
    private final UserTracker mUserTracker;
    private final Executor mBgExecutor;

    @Inject
    public SkylineWidgetsUnlock(BroadcastDispatcher broadcastDispatcher,
            BroadcastSender broadcastSender, UserTracker userTracker,
            @Background Executor bgExecutor) {
        mBroadcastDispatcher = broadcastDispatcher;
        mBroadcastSender = broadcastSender;
        mUserTracker = userTracker;
        mBgExecutor = bgExecutor;
    }

    @Override
    public void start() {
        mBroadcastDispatcher.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                mBroadcastSender.sendBroadcastAsUser(new Intent(ACTION).setComponent(RECEIVER)
                        .addFlags(Intent.FLAG_RECEIVER_FOREGROUND), mUserTracker.getUserHandle());
            }
        }, new IntentFilter(Intent.ACTION_USER_PRESENT), mBgExecutor, UserHandle.ALL);
    }
}
