package com.ccmra.adblockpro

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ccmra.adblockpro.ui.AdBlockProTheme
import com.ccmra.adblockpro.ui.OverviewScreen
import com.ccmra.adblockpro.ui.OverviewViewModel

/**
 * The app's only activity. It is exported solely to carry the LAUNCHER intent
 * filter and never reads, forwards or redelivers incoming intents.
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AdBlockProTheme {
                val model: OverviewViewModel = viewModel()
                val state by model.state.collectAsStateWithLifecycle()
                OverviewScreen(
                    state = state,
                    onRefresh = model::refresh,
                    onTakeover = model::setTakeover,
                    onFiltering = model::setFiltering,
                    onClearCache = model::clearCache,
                    onRestart = model::restartCore,
                    onDisablePrivateDns = model::disablePrivateDns,
                )
            }
        }
    }
}
