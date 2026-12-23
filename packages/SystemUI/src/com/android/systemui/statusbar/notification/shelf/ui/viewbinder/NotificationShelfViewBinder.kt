/*
 * Copyright (C) 2023 The Android Open Source Project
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

package com.android.systemui.statusbar.notification.shelf.ui.viewbinder

import com.android.app.tracing.coroutines.launchTraced as launch
import com.android.app.tracing.traceSection
import com.android.systemui.Flags
import com.android.systemui.plugins.FalsingManager
import com.android.systemui.scene.shared.flag.SceneContainerFlag
import android.view.MotionEvent
import android.view.View
import com.android.systemui.statusbar.NotificationShelf
import com.android.systemui.statusbar.StatusBarIconView
import com.android.systemui.statusbar.notification.icon.ui.viewbinder.NotificationIconContainerShelfViewBinder
import com.android.systemui.statusbar.notification.row.ui.viewbinder.ActivatableNotificationViewBinder
import com.android.systemui.statusbar.notification.shelf.ui.viewmodel.NotificationShelfViewModel
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope

/** Binds a [NotificationShelf] to its [view model][NotificationShelfViewModel]. */
object NotificationShelfViewBinder {
    suspend fun bind(
        shelf: NotificationShelf,
        viewModel: NotificationShelfViewModel,
        falsingManager: FalsingManager,
        nicBinder: NotificationIconContainerShelfViewBinder,
    ): Unit = coroutineScope {
        ActivatableNotificationViewBinder.bind(viewModel, shelf, falsingManager)
        shelf.apply {
            traceSection("NotifShelf#bindShelfIcons") { launch { nicBinder.bind(shelfIcons) } }
            launch {
                viewModel.canModifyColorOfNotifications.collect(::setCanModifyColorOfNotifications)
            }
            launch { viewModel.isClickable.collect(::setCanInteract) }

            if (SceneContainerFlag.isEnabled) {
                launch { viewModel.isAlignedToEnd.collect(::setAlignedToEnd) }
            }

            if (Flags.notificationRowTransparency()) {
                launch { viewModel.isBlurSupported.collect(shelf::setIsBlurSupported) }
            }

            registerViewListenersWhileAttached(shelf, viewModel)
        }
    }

    private suspend fun registerViewListenersWhileAttached(
        shelf: NotificationShelf,
        viewModel: NotificationShelfViewModel,
    ) {
        try {
            // Skyline: remember where the finger went down, to know which icon was tapped.
            var downRawX = Float.NaN
            shelf.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) downRawX = event.rawX
                false
            }
            shelf.setOnClickListener { viewModel.onShelfClicked(tappedPackage(shelf, downRawX)) }
            awaitCancellation()
        } finally {
            shelf.setOnClickListener(null)
            shelf.setOnTouchListener(null)
        }
    }

    /** Skyline: package of the shelf icon closest to [rawX], if the tap landed on an icon. */
    private fun tappedPackage(shelf: NotificationShelf, rawX: Float): String? {
        if (rawX.isNaN()) return null
        val icons = shelf.shelfIcons ?: return null
        val location = IntArray(2)
        var best: StatusBarIconView? = null
        var bestDistance = Float.MAX_VALUE
        for (i in 0 until icons.childCount) {
            val icon = icons.getChildAt(i) as? StatusBarIconView ?: continue
            if (icon.visibility != View.VISIBLE || icon.alpha <= 0f || icon.width == 0) continue
            icon.getLocationOnScreen(location)
            val width = icon.width * icon.scaleX
            val distance = kotlin.math.abs(location[0] + width / 2f - rawX)
            if (distance <= width && distance < bestDistance) {
                best = icon
                bestDistance = distance
            }
        }
        return best?.notification?.packageName
    }
}
