package com.ccmra.adblockpro.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.ui.graphics.vector.ImageVector

/** Five unified top-level tabs matching the WebUI navigation structure 1:1. */
enum class MainTab(
    val label: String,
    val title: String,
    val icon: ImageVector,
) {
    HOME("总览", "总览", Icons.Outlined.GridView),
    RULES("规则管理", "规则管理", Icons.Rounded.Tune),
    LISTS("名单", "个人规则", Icons.Rounded.Language),
    SETTINGS("设置", "设置", Icons.Outlined.Settings),
    LOGS("运行日志", "运行日志", Icons.AutoMirrored.Rounded.FormatListBulleted),
}

/** Optional deep tool page inside the borderless Advanced WebView sheet. */
enum class WebToolSection(val title: String, val actionSelector: String) {
    APP_FILTER("选择应用", "[data-action=\"app-filter-open\"]"),
    DNS_UPSTREAM("DNS 上游设置", "[data-action=\"dns-settings\"]"),
    TRUSTED_WIFI("信任 Wi-Fi", "[data-action=\"trusted-wifi-open\"]"),
    BACKUP("备份与恢复", "[data-action=\"backup-open\"]"),
    AI_SETTINGS("AI 域名分析", "[data-action=\"ai-settings\"]"),
    FEEDBACK("问题反馈", "[data-action=\"feedback-open\"]"),
}
