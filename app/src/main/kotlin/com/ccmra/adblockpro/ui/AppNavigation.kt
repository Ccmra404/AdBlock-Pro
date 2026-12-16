package com.ccmra.adblockpro.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.ui.graphics.vector.ImageVector

/** Five unified top-level tabs — single navigation bar, zero double bars. */
enum class MainTab(
    val label: String,
    val title: String,
    val icon: ImageVector,
) {
    HOME("总览", "总览", Icons.Rounded.Dashboard),
    RULES("规则", "规则管理", Icons.Rounded.FilterList),
    OBSERVE("观察", "观察与名单", Icons.Rounded.Radar),
    SETTINGS("设置", "设置", Icons.Rounded.Tune),
    LOGS("日志", "运行日志", Icons.Rounded.History),
}
