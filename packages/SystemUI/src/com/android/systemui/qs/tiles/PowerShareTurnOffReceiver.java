/*
 * Copyright (C) 2026 The LineageOS Project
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

package com.android.systemui.qs.tiles;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.ServiceManager;
import android.util.Log;

import vendor.lineage.powershare.IPowerShare;

/** Turns reverse wireless charging off from its ongoing notification. */
public class PowerShareTurnOffReceiver extends BroadcastReceiver {
    private static final String TAG = "PowerShareTurnOff";

    @Override
    public void onReceive(Context context, Intent intent) {
        final PendingResult result = goAsync();
        // The HAL blocks until the hardware has been switched off.
        new Thread(() -> {
            try {
                IPowerShare powerShare = IPowerShare.Stub.asInterface(
                        ServiceManager.getService(IPowerShare.DESCRIPTOR + "/default"));
                if (powerShare != null) {
                    powerShare.setEnabled(false);
                    context.getSystemService(NotificationManager.class)
                            .cancel(PowerShareTile.NOTIFICATION_ID);
                }
            } catch (Exception e) {
                Log.e(TAG, "Failed to turn PowerShare off", e);
            } finally {
                result.finish();
            }
        }, TAG).start();
    }
}
