/*
 * SPDX-FileCopyrightText: 2026 SkylineUI
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.skylineui;

import android.app.Activity;
import android.app.role.RoleManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Process;
import android.util.Log;

/**
 * Lets the system gallery open the private gallery, which other apps cannot start. The private
 * gallery still asks for the fingerprint, the face or the screen lock.
 */
public class PrivateGalleryOpenActivity extends Activity {
    private static final String TAG = "SkylineUIPrivateGallery";
    /** Only a system app can have this role, and the user cannot change it. */
    private static final String ROLE_SYSTEM_GALLERY = "android.app.role.SYSTEM_GALLERY";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!isFromSystemGallery()) {
            Log.w(TAG, "Only the system gallery can open the private gallery");
        } else if (PrivateGallery.isAvailable(this)) {
            startActivity(new Intent(this, PrivateGalleryActivity.class));
        }
        finish();
    }

    private boolean isFromSystemGallery() {
        int caller = getLaunchedFromUid();
        if (caller == Process.INVALID_UID) return false;
        for (String name : getSystemService(RoleManager.class)
                .getRoleHolders(ROLE_SYSTEM_GALLERY)) {
            try {
                if (getPackageManager().getPackageUid(name, 0) == caller) return true;
            } catch (PackageManager.NameNotFoundException e) {
                Log.w(TAG, "The system gallery is not installed", e);
            }
        }
        return false;
    }
}
