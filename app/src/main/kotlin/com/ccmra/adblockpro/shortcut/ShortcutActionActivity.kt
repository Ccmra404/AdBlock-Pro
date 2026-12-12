package com.ccmra.adblockpro.shortcut

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.TileService
import android.widget.Toast
import com.ccmra.adblockpro.data.RootModuleClient
import com.ccmra.adblockpro.notify.StatusNotificationManager
import com.ccmra.adblockpro.tile.TakeoverTileService
import com.ccmra.adblockpro.widget.AdBlockWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Target of the two static App Shortcuts. It has no window (`Theme.NoDisplay`
 * requires finishing inside `onCreate`), so it hands the command to
 * [ShortcutRunner] and finishes: the WebView is never shown for a shortcut.
 *
 * It is exported only because the launcher is a different package. Nothing from
 * the incoming Intent is read except the action, and only [ShortcutAction]'s two
 * names do anything - no extras, data or nested Intents are accepted.
 */
class ShortcutActionActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ShortcutAction.fromAction(intent?.action)?.let { ShortcutRunner.run(applicationContext, it) }
        finish()
    }
}

/**
 * Runs one shortcut command off the UI thread. The activity is already gone, so
 * the result is reported with a Toast from the application context and the QS
 * tile state is refreshed.
 */
internal object ShortcutRunner {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = RootModuleClient()
    private val main = Handler(Looper.getMainLooper())

    fun run(context: Context, action: ShortcutAction) {
        val app = context.applicationContext
        scope.launch {
            val result = when (action) {
                ShortcutAction.ToggleTakeover -> client.setTakeoverShortcut()
                ShortcutAction.ClearCache -> client.clearDnsCacheShortcut()
            }
            main.post {
                Toast.makeText(app, result.message, Toast.LENGTH_SHORT).show()
                TileService.requestListeningState(
                    app,
                    ComponentName(app, TakeoverTileService::class.java),
                )
                AdBlockWidgetProvider.requestRefresh(app)
                StatusNotificationManager.refresh(app)
            }
        }
    }
}
