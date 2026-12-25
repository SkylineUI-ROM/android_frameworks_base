/*
 * SPDX-FileCopyrightText: 2026 SkylineUI
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.window

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.isVisible
import com.android.systemui.statusbar.notification.icon.ui.viewmodel.NotificationIconColors
import com.android.systemui.statusbar.phone.NotificationIconContainer
import com.android.systemui.statusbar.phone.PhoneStatusBarView
import com.android.systemui.statusbar.phone.StatusBarLocation
import com.android.systemui.statusbar.phone.StatusIconContainer
import com.android.systemui.statusbar.phone.domain.interactor.IsAreaDark
import com.android.systemui.statusbar.phone.ui.StatusBarIconController
import com.android.systemui.statusbar.phone.ui.TintedIconManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine

/**
 * Icons for the second row of the status bar: live copies of the status icons and the battery, and
 * the notification icons, which can only be in one place and move between both rows.
 */
class SkylineStatusBarItems(
    val bar: PhoneStatusBarView,
    private val topIcons: StatusIconContainer,
    private val topBattery: View?,
    private val notificationIcons: NotificationIconContainer,
    private val iconManagerFactory: TintedIconManager.Factory,
    private val iconController: StatusBarIconController,
    private val batteryFactory: (IsAreaDark) -> View,
) {
    private val notificationArea = notificationIcons.parent as ViewGroup
    private val start = Side()
    private val end = Side()

    /** Icons that share a color. The background can be light at one side and dark at the other. */
    private class Side {
        val managers = mutableListOf<TintedIconManager>()
        var darkBackground by mutableStateOf(true)
    }

    private fun side(atStart: Boolean) = if (atStart) start else end

    /** Status icons of [slots], in that order. */
    fun createIcons(slots: List<String>, atStart: Boolean): View {
        val group = StatusIconContainer(bar.context)
        group.setSkylineSlots(slots)
        val manager = iconManagerFactory.create(group, StatusBarLocation.HOME)
        iconController.addIconGroup(manager)
        side(atStart).managers += manager
        return group
    }

    fun createBattery(atStart: Boolean): View {
        val side = side(atStart)
        return batteryFactory(IsAreaDark { side.darkBackground })
    }

    fun setTint(atStart: Boolean, tint: Int, contrast: Int, darkBackground: Boolean) {
        val side = side(atStart)
        side.darkBackground = darkBackground
        side.managers.forEach { it.setTint(tint, contrast) }
    }

    /**
     * Moves the notification icons to [row].
     *
     * @param tint their color, or null to follow the app below like the ones of the first row
     */
    fun moveNotifications(row: LinearLayout, tint: Int?) {
        (notificationIcons.parent as? ViewGroup)?.removeView(notificationIcons)
        row.addView(
            notificationIcons,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        notificationTint.value = tint
        notificationsBelow.value = true
    }

    /** Removes the icons of the second row; the notification icons go back to the first one. */
    fun release() {
        for (side in listOf(start, end)) {
            side.managers.forEach { iconController.removeIconGroup(it) }
            side.managers.clear()
        }
        val parent = notificationIcons.parent
        if (parent !== notificationArea) {
            (parent as? ViewGroup)?.removeView(notificationIcons)
            notificationArea.addView(
                notificationIcons,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            notificationTint.value = null
            notificationsBelow.value = false
        }
    }

    /** Takes out of the first row the status icons, the battery or the notification icons. */
    fun hideFromFirstRow(slots: Set<String>, battery: Boolean, notifications: Boolean) {
        topIcons.setSkylineIgnoredSlots(slots)
        topBattery?.isVisible = !battery
        notificationArea.isVisible = !notifications
    }

    companion object {
        /** The chips of the first row do not take the place of the notification icons. */
        @JvmField val notificationsBelow = MutableStateFlow(false)

        private val notificationTint = MutableStateFlow<Int?>(null)

        /** Colors of the notification icons, which do not depend on the app inside a card. */
        fun notificationColors(
            colors: Flow<NotificationIconColors>
        ): Flow<NotificationIconColors> =
            combine(colors, notificationTint) { original, tint ->
                if (tint == null) original else CardColors(tint)
            }
    }

    private class CardColors(override val tint: Int) : NotificationIconColors {
        override fun staticDrawableColor(viewBounds: Rect) = tint
    }
}
