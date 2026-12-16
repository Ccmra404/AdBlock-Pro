package com.ccmra.adblockpro.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ccmra.adblockpro.R
import com.ccmra.adblockpro.web.StartupFailure

internal sealed interface StartupUiState {
    /** Cold-start debounce window: keeps the background clean so granted launches never flash. */
    data object Blank : StartupUiState

    /** Shown after 400 ms if the first `su` invocation is waiting on the manager prompt. */
    data object Waiting : StartupUiState

    data class Failed(val reason: StartupFailure) : StartupUiState

    data object Ready : StartupUiState
}

@Composable
internal fun StartupView(
    state: StartupUiState,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        if (state is StartupUiState.Blank) return@Surface

        Box(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            OutlinedCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 420.dp),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.outlinedCardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 28.dp, vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(60.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_tile),
                            contentDescription = null,
                            modifier = Modifier.size(28.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    when (state) {
                        StartupUiState.Waiting -> {
                            Text(
                                text = stringResource(R.string.startup_waiting_title),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = stringResource(R.string.startup_waiting_message),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(modifier = Modifier.height(24.dp))
                            CircularProgressIndicator(
                                modifier = Modifier.size(28.dp),
                                strokeWidth = 3.dp,
                            )
                        }

                        is StartupUiState.Failed -> {
                            val (messageRes, actionRes) = failureCopy(state.reason)
                            Text(
                                text = stringResource(R.string.empty_title),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = stringResource(messageRes),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(modifier = Modifier.height(24.dp))
                            Button(
                                onClick = onRetry,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                                shape = RoundedCornerShape(24.dp),
                            ) {
                                Text(text = stringResource(actionRes))
                            }
                        }

                        StartupUiState.Blank,
                        StartupUiState.Ready,
                        -> Unit
                    }
                }
            }
        }
    }
}

private fun failureCopy(failure: StartupFailure): Pair<Int, Int> = when (failure) {
    StartupFailure.ROOT_TIMEOUT ->
        R.string.startup_root_timeout_message to R.string.startup_root_timeout_action
    StartupFailure.ROOT_DENIED ->
        R.string.startup_root_denied_message to R.string.startup_root_denied_action
    StartupFailure.MODULE_UNAVAILABLE ->
        R.string.startup_module_unavailable_message to R.string.startup_module_unavailable_action
    StartupFailure.MODULE_PENDING_REBOOT ->
        R.string.startup_module_pending_reboot_message to R.string.startup_module_pending_reboot_action
    StartupFailure.ASSET_LOAD_FAILED ->
        R.string.startup_asset_load_failed_message to R.string.startup_asset_load_failed_action
}
