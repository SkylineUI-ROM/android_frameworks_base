/*
 * Copyright (C) 2026 The Android Open Source Project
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

package com.android.systemui.statusbar.pipeline.wifi.ui.compose

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.android.systemui.statusbar.pipeline.shared.ui.composable.ActivityIndicators
import com.android.systemui.statusbar.shared.ui.compose.StatusBarIcon
import com.android.systemui.statusbar.systemstatusicons.ui.viewmodel.SystemStatusIconViewModel

/** Composable for displaying a wifi icon. */
@Composable
fun WifiIcon(viewModel: SystemStatusIconViewModel.Wifi, modifier: Modifier = Modifier) {
    val icon = viewModel.icon ?: return
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        if (viewModel.isActivityContainerVisible) {
            Column {
                ActivityIndicators(
                    isActivityInVisible = viewModel.isActivityInVisible,
                    isActivityOutVisible = viewModel.isActivityOutVisible,
                    color = LocalContentColor.current,
                )
            }
        }
        StatusBarIcon(icon = icon)
        if (viewModel.badge.isNotEmpty()) {
            Text(
                text = viewModel.badge,
                modifier = Modifier.align(Alignment.Top),
                fontSize = 8.sp,
                lineHeight = 9.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }
}
