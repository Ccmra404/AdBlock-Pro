package com.ccmra.adblockpro.widget

import com.ccmra.adblockpro.data.WidgetStatus
import java.text.NumberFormat
import java.util.Locale

internal enum class WidgetActionKind {
    TOGGLE_TAKEOVER,
    OPEN_APP,
}

internal data class WidgetDisplayModel(
    val statusText: String,
    val countsText: String,
    val actionLabel: String,
    val actionKind: WidgetActionKind,
)

internal fun buildWidgetDisplayModel(status: WidgetStatus): WidgetDisplayModel {
    val core = status.core
    val countsText = if (core == null) {
        "无法读取统计"
    } else {
        "已拦 ${formatCount(core.queriesBlocked)} · 查询 ${formatCount(core.queriesTotal)}"
    }
    fun model(
        statusText: String,
        actionLabel: String,
        actionKind: WidgetActionKind,
    ) = WidgetDisplayModel(statusText, countsText, actionLabel, actionKind)

    // Same precedence as resolveNotificationModel so the widget and status card agree.
    if (status.watchdogTripped && core == null) {
        return model("核心已熔断", "打开", WidgetActionKind.OPEN_APP)
    }
    if (core == null) {
        return model("不可用", "打开", WidgetActionKind.OPEN_APP)
    }
    if (status.takeover == false) {
        return model("已暂停", "开启", WidgetActionKind.TOGGLE_TAKEOVER)
    }
    if (status.vpnCompatState == "error" || status.wifiPause == "error") {
        val label = if (status.wifiPause == "error") "Wi-Fi 异常" else "旁路异常"
        return model(label, "打开", WidgetActionKind.OPEN_APP)
    }
    val bypassLabel = when {
        status.vpnCompatState.startsWith("netproxy_") -> "NetProxy 旁路"
        status.vpnCompatState == "vpn" -> "VPN 旁路"
        status.vpnCompatState == "unknown" -> "代理未知"
        status.vpnCompatState == "resume_wait" -> "等待恢复"
        status.wifiPause == "wifi" -> "Wi-Fi 暂停"
        status.wifiPause == "resume_wait" -> "等待恢复"
        else -> null
    }
    if (bypassLabel != null) {
        return model(bypassLabel, "打开", WidgetActionKind.OPEN_APP)
    }
    if (status.takeover == null) {
        return model("不可用", "打开", WidgetActionKind.OPEN_APP)
    }
    if (core.filteringEnabled == false) {
        return model("过滤已暂停", "打开", WidgetActionKind.OPEN_APP)
    }
    return model("防护中", "暂停", WidgetActionKind.TOGGLE_TAKEOVER)
}

private fun formatCount(value: Long): String =
    NumberFormat.getIntegerInstance(Locale.US).format(value)
