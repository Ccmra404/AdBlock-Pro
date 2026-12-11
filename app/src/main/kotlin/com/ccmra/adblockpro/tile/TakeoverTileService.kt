package com.ccmra.adblockpro.tile

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.ccmra.adblockpro.R
import com.ccmra.adblockpro.data.RootModuleClient
import com.ccmra.adblockpro.notify.StatusNotificationManager
import com.ccmra.adblockpro.widget.AdBlockWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Quick Settings tile bound to DNS takeover only (`bindhosts.sh --takeover`).
 *
 * The framework calls both callbacks on the main thread, so the root work runs
 * in [Dispatchers.IO] with the client's 1.5 s budget; a missing module or root
 * grant degrades to [Tile.STATE_UNAVAILABLE] instead of blocking the panel.
 */
class TakeoverTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val client = RootModuleClient()

    override fun onStartListening() {
        super.onStartListening()
        scope.launch { render(client.probeTakeover()) }
    }

    override fun onClick() {
        super.onClick()
        scope.launch {
            val current = client.probeTakeover()
            if (current == null) {
                render(null)
                return@launch
            }
            val result = client.setTakeover(!current)
            render(if (result.ok) !current else null)
            if (result.ok) {
                // The widget and the optional card mirror the same takeover state.
                AdBlockWidgetProvider.requestRefresh(applicationContext)
                StatusNotificationManager.refresh(applicationContext)
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun render(enabled: Boolean?) {
        val tile = qsTile ?: return
        tile.state = when (enabled) {
            true -> Tile.STATE_ACTIVE
            false -> Tile.STATE_INACTIVE
            null -> Tile.STATE_UNAVAILABLE
        }
        // Labels and subtitles only exist from API 29; older panels show the
        // state alone, so nothing here blocks the tile.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.label = getString(R.string.tile_label)
            tile.subtitle = getString(
                when (enabled) {
                    true -> R.string.tile_subtitle_active
                    false -> R.string.tile_subtitle_inactive
                    null -> R.string.tile_subtitle_unavailable
                },
            )
        }
        tile.updateTile()
    }
}
