package com.ccmra.adblockpro.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import com.ccmra.adblockpro.R
import com.ccmra.adblockpro.data.RootModuleClient
import com.ccmra.adblockpro.data.WidgetStatus
import com.ccmra.adblockpro.widget.ACTION_CLEAR_CACHE
import com.ccmra.adblockpro.widget.ACTION_TOGGLE_TAKEOVER
import com.ccmra.adblockpro.widget.appBroadcastPendingIntent
import com.ccmra.adblockpro.widget.openAppPendingIntent
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

internal enum class NotificationActionKind {
    TOGGLE_TAKEOVER,
    CLEAR_CACHE,
    OPEN_APP,
}

internal data class NotificationActionSpec(
    val label: String,
    val kind: NotificationActionKind,
)

internal data class NotificationCardModel(
    val colorArgb: Int,
    val subText: String,
    val title: String,
    val text: String,
    val actions: List<NotificationActionSpec>,
)

internal fun resolveNotificationModel(status: WidgetStatus): NotificationCardModel {
    val core = status.core
    if (status.watchdogTripped && core == null) {
        return NotificationCardModel(
            colorArgb = 0xFFC93B37.toInt(),
            subText = "已熔断",
            title = "核心异常，已自动恢复直连",
            text = "已停止接管防断网，点此查看原因",
            actions = listOf(NotificationActionSpec("查看原因", NotificationActionKind.OPEN_APP)),
        )
    }
    if (core == null) {
        return NotificationCardModel(
            colorArgb = 0xFFC93B37.toInt(),
            subText = "未运行",
            title = "DNS 防护暂不可用",
            text = "模块未启动或权限受限，点此检查",
            actions = listOf(NotificationActionSpec("打开检查", NotificationActionKind.OPEN_APP)),
        )
    }
    if (status.takeover == false) {
        return NotificationCardModel(
            colorArgb = 0xFF646873.toInt(),
            subText = "接管已关",
            title = "系统 DNS 接管已关闭",
            text = "点击下方按钮可随时恢复防护",
            actions = listOf(
                NotificationActionSpec("恢复接管", NotificationActionKind.TOGGLE_TAKEOVER),
                NotificationActionSpec("清理缓存", NotificationActionKind.CLEAR_CACHE),
            ),
        )
    }
    if (status.vpnCompatState == "error" || status.wifiPause == "error") {
        val label = if (status.wifiPause == "error") "Wi-Fi 异常" else "旁路异常"
        return NotificationCardModel(
            colorArgb = 0xFFC93B37.toInt(),
            subText = label,
            title = "自动旁路状态异常",
            text = "请打开控制台检查网络与代理兼容状态",
            actions = listOf(NotificationActionSpec("打开检查", NotificationActionKind.OPEN_APP)),
        )
    }
    val bypassSubText = when {
        status.vpnCompatState.startsWith("netproxy_") -> "NetProxy 旁路"
        status.vpnCompatState == "vpn" -> "VPN 旁路"
        status.vpnCompatState == "unknown" -> "代理未知"
        status.vpnCompatState == "resume_wait" -> "等待恢复"
        status.wifiPause == "wifi" -> "可信 Wi-Fi"
        status.wifiPause == "resume_wait" -> "等待恢复"
        else -> null
    }
    if (bypassSubText != null) {
        return NotificationCardModel(
            colorArgb = 0xFF4A6FA5.toInt(),
            subText = bypassSubText,
            title = "已自动让出 DNS 接管",
            text = "核心待命中，条件解除后自动恢复",
            actions = listOf(
                NotificationActionSpec("打开控制台", NotificationActionKind.OPEN_APP),
                NotificationActionSpec("清理缓存", NotificationActionKind.CLEAR_CACHE),
            ),
        )
    }
    if (status.takeover == null) {
        return NotificationCardModel(
            colorArgb = 0xFFD9820B.toInt(),
            subText = "接管未知",
            title = "系统 DNS 接管状态未知",
            text = "无法确认当前重定向规则，点此检查",
            actions = listOf(NotificationActionSpec("打开检查", NotificationActionKind.OPEN_APP)),
        )
    }
    val totalStr = String.format(Locale.US, "%,d", core.queriesTotal)
    val cacheStr = String.format(Locale.US, "%,d", core.cacheEntries)
    val statsText = "总查询 $totalStr · 缓存 $cacheStr 条"
    if (core.filteringEnabled == false) {
        return NotificationCardModel(
            colorArgb = 0xFFD9820B.toInt(),
            subText = "过滤已暂停",
            title = "DNS 正常解析 · 暂不拦截",
            text = statsText,
            actions = listOf(
                NotificationActionSpec("打开控制台", NotificationActionKind.OPEN_APP),
                NotificationActionSpec("清理缓存", NotificationActionKind.CLEAR_CACHE),
            ),
        )
    }
    val title = if (core.queriesTotal <= 0L) {
        "防护已就绪 · 尚无拦截记录"
    } else {
        val blockedStr = String.format(Locale.US, "%,d", core.queriesBlocked)
        String.format(Locale.US, "已拦截 %s 次", blockedStr)
    }
    return NotificationCardModel(
        colorArgb = 0xFF1F8A52.toInt(),
        subText = "防护中",
        title = title,
        text = statsText,
        actions = listOf(
            NotificationActionSpec("暂停接管", NotificationActionKind.TOGGLE_TAKEOVER),
            NotificationActionSpec("清理缓存", NotificationActionKind.CLEAR_CACHE),
        ),
    )
}

/**
 * Optional quiet status card in the notification shade.
 *
 * Uses Android's native Notification template (no custom RemoteViews) so
 * HyperOS / OneUI / ColorOS dark mode, lockscreen, and font scaling stay clean.
 */
object StatusNotificationManager {

    private const val PREFS = "adblock_status_notification"
    private const val KEY_ENABLED = "status_notification_enabled"
    private const val CHANNEL_ID = "adblock_status"
    private const val NOTIFICATION_ID = 1201
    private const val REQUEST_OPEN = 10
    private const val REQUEST_TOGGLE = 11
    private const val REQUEST_CLEAR = 12

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = RootModuleClient()

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    /** POST_NOTIFICATIONS exists from Android 13; below that notifications need no grant. */
    fun hasPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    /** Turns the card off and removes it at once. */
    fun cancel(context: Context) {
        setEnabled(context, false)
        manager(context)?.cancel(NOTIFICATION_ID)
    }

    /** Event-driven refresh; a disabled or unauthorised card costs no root call. */
    fun refresh(context: Context) {
        val app = context.applicationContext
        if (!isEnabled(app) || !hasPermission(app)) return
        scope.launch { notifyIfEnabled(app, client.widgetStatus()) }
    }

    /** Publish from an already-read status so one `su` call feeds widget and card. */
    fun notifyIfEnabled(context: Context, status: WidgetStatus) {
        val app = context.applicationContext
        if (!isEnabled(app) || !hasPermission(app)) return
        try {
            manager(app)?.notify(NOTIFICATION_ID, build(app, status))
        } catch (_: SecurityException) {
            // Permission revoked between the check and the post: leave the preference on
            // so the next event retries, and never crash a broadcast for a card.
        }
    }

    private fun build(context: Context, status: WidgetStatus): Notification {
        ensureChannel(context)
        val model = resolveNotificationModel(status)
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile)
            .setColor(model.colorArgb)
            .setSubText(model.subText)
            .setContentTitle(model.title)
            .setContentText(model.text)
            .setContentIntent(openAppPendingIntent(context, REQUEST_OPEN))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
        model.actions.forEach { spec ->
            val pendingIntent = when (spec.kind) {
                NotificationActionKind.TOGGLE_TAKEOVER ->
                    appBroadcastPendingIntent(context, ACTION_TOGGLE_TAKEOVER, REQUEST_TOGGLE)
                NotificationActionKind.CLEAR_CACHE ->
                    appBroadcastPendingIntent(context, ACTION_CLEAR_CACHE, REQUEST_CLEAR)
                NotificationActionKind.OPEN_APP ->
                    openAppPendingIntent(context, REQUEST_OPEN)
            }
            builder.addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(context, R.drawable.ic_tile),
                    spec.label,
                    pendingIntent,
                ).build(),
            )
        }
        return builder.build()
    }

    /** IMPORTANCE_LOW: no sound, no vibration, no badge. */
    private fun ensureChannel(context: Context) {
        val manager = manager(context) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.status_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.status_channel_description)
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            },
        )
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun manager(context: Context): NotificationManager? =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
}
