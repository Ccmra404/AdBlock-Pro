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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Optional quiet status card in the notification shade.
 *
 * Off until the user enables it in the WebUI (`status_notification_enabled` is
 * the only state, kept in SharedPreferences). It never owns a foreground service
 * or a timer: every refresh rides an app, tile, widget or shortcut event, and
 * disabling it cancels the card immediately.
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
        val core = status.core
        return Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(
                context.getString(
                    when (status.takeover) {
                        true -> R.string.status_title_running
                        false -> R.string.status_title_paused
                        null -> R.string.status_title_unavailable
                    },
                ),
            )
            .setContentText(
                if (core == null) {
                    context.getString(R.string.status_text_unavailable)
                } else {
                    context.getString(
                        R.string.status_text,
                        core.queriesBlocked,
                        core.queriesTotal,
                        core.cacheEntries,
                    )
                },
            )
            .setContentIntent(openAppPendingIntent(context, REQUEST_OPEN))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(
                action(context, R.string.status_action_toggle, ACTION_TOGGLE_TAKEOVER, REQUEST_TOGGLE),
            )
            .addAction(
                action(context, R.string.status_action_clear, ACTION_CLEAR_CACHE, REQUEST_CLEAR),
            )
            .build()
    }

    private fun action(context: Context, label: Int, action: String, requestCode: Int): Notification.Action =
        Notification.Action.Builder(
            Icon.createWithResource(context, R.drawable.ic_tile),
            context.getString(label),
            appBroadcastPendingIntent(context, action, requestCode),
        ).build()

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
