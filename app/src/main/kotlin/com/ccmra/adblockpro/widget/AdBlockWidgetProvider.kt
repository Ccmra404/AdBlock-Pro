package com.ccmra.adblockpro.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.ccmra.adblockpro.MainActivity
import com.ccmra.adblockpro.R
import com.ccmra.adblockpro.data.RootModuleClient
import com.ccmra.adblockpro.data.WidgetStatus
import com.ccmra.adblockpro.notify.StatusNotificationManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Internal actions of the widget receiver. The notification card reuses the
 * toggle and cache ones, so they live at file level next to the provider.
 */
const val ACTION_TOGGLE_TAKEOVER = "com.ccmra.adblockpro.action.WIDGET_TOGGLE_TAKEOVER"
const val ACTION_CLEAR_CACHE = "com.ccmra.adblockpro.action.WIDGET_CLEAR_CACHE"
const val ACTION_REFRESH = "com.ccmra.adblockpro.action.WIDGET_REFRESH"

/**
 * Event-driven home-screen widget: one black-and-white row with the shield,
 * status, blocked/query counts and a DNS takeover pill. The system wakes it on
 * placement, boot or launcher changes (`updatePeriodMillis = 0`); the app also
 * pings [requestRefresh] after its own state changes. Every root read happens
 * inside `goAsync()` on [Dispatchers.IO] with a 2 s budget.
 *
 * The receiver is not exported: only the system widget service and this app's
 * own immutable PendingIntents can reach it, and [onReceive] runs nothing but
 * the three actions above - any other Intent goes to the framework (and
 * `AppWidgetProvider` ignores it).
 */
class AdBlockWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        if (appWidgetIds.isEmpty()) return
        val pending = goAsync()
        scope.launch {
            try {
                StatusNotificationManager.notifyIfEnabled(context, refresh(context))
            } finally {
                pending.finish()
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_REFRESH, ACTION_TOGGLE_TAKEOVER, ACTION_CLEAR_CACHE -> {
                val pending = goAsync()
                scope.launch {
                    try {
                        when (intent.action) {
                            ACTION_TOGGLE_TAKEOVER -> client.setTakeoverShortcut()
                            ACTION_CLEAR_CACHE -> client.clearDnsCacheShortcut()
                        }
                        // One read feeds both the widget and the optional card.
                        StatusNotificationManager.notifyIfEnabled(context, refresh(context))
                    } finally {
                        pending.finish()
                    }
                }
            }
            else -> super.onReceive(context, intent)
        }
    }

    private suspend fun refresh(context: Context): WidgetStatus {
        val status = client.widgetStatus()
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(ComponentName(context, AdBlockWidgetProvider::class.java))
        if (ids.isNotEmpty()) {
            val views = widgetViews(context, status)
            ids.forEach { manager.updateAppWidget(it, views) }
        }
        return status
    }

    private fun widgetViews(context: Context, status: WidgetStatus): RemoteViews =
        RemoteViews(context.packageName, R.layout.adblock_widget).apply {
            setTextViewText(
                R.id.widget_status,
                context.getString(
                    when (status.takeover) {
                        true -> R.string.widget_status_running
                        false -> R.string.widget_status_paused
                        null -> R.string.widget_status_unavailable
                    },
                ),
            )
            val core = status.core
            setTextViewText(
                R.id.widget_counts,
                if (core == null) {
                    context.getString(R.string.widget_counts_unavailable)
                } else {
                    context.getString(R.string.widget_counts, core.queriesBlocked, core.queriesTotal)
                },
            )
            setTextViewText(
                R.id.widget_toggle,
                context.getString(
                    if (status.takeover == true) R.string.widget_toggle_pause else R.string.widget_toggle_takeover,
                ),
            )
            setOnClickPendingIntent(R.id.widget_open, openAppPendingIntent(context, REQUEST_OPEN))
            setOnClickPendingIntent(
                R.id.widget_toggle,
                appBroadcastPendingIntent(context, ACTION_TOGGLE_TAKEOVER, REQUEST_TOGGLE),
            )
        }

    companion object {

        private const val REQUEST_OPEN = 0
        private const val REQUEST_TOGGLE = 1

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val client = RootModuleClient()

        /** Best-effort sync from app events; costs nothing when no widget is placed. */
        fun requestRefresh(context: Context) {
            val app = context.applicationContext
            if (!hasWidgets(app)) return
            app.sendBroadcast(
                Intent(app, AdBlockWidgetProvider::class.java).setAction(ACTION_REFRESH),
            )
        }

        private fun hasWidgets(context: Context): Boolean = try {
            AppWidgetManager.getInstance(context)
                .getAppWidgetIds(ComponentName(context, AdBlockWidgetProvider::class.java))
                .isNotEmpty()
        } catch (_: Exception) {
            false
        }
    }
}

/**
 * Explicit, immutable PendingIntent to this app's widget receiver. The provider
 * whitelists the action, so only its own three action strings can run through it.
 */
internal fun appBroadcastPendingIntent(
    context: Context,
    action: String,
    requestCode: Int,
): PendingIntent = PendingIntent.getBroadcast(
    context,
    requestCode,
    Intent(context, AdBlockWidgetProvider::class.java).setAction(action),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
)

/** Explicit, immutable launch of the app's only activity. */
internal fun openAppPendingIntent(context: Context, requestCode: Int): PendingIntent =
    PendingIntent.getActivity(
        context,
        requestCode,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
