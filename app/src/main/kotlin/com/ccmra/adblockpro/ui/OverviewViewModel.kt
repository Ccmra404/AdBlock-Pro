package com.ccmra.adblockpro.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ccmra.adblockpro.data.ActionResult
import com.ccmra.adblockpro.data.CoreStatus
import com.ccmra.adblockpro.data.ModuleStatus
import com.ccmra.adblockpro.data.RootModuleClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class OverviewState(
    val refreshing: Boolean = false,
    val busyAction: String? = null,
    val core: CoreStatus? = null,
    val module: ModuleStatus? = null,
    val error: String? = null,
    val message: String? = null,
)

class OverviewViewModel(
    private val client: RootModuleClient = RootModuleClient(),
) : ViewModel() {

    private val _state = MutableStateFlow(OverviewState())
    val state: StateFlow<OverviewState> = _state.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        if (_state.value.refreshing) return
        _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            val snapshot = client.snapshot()
            _state.update {
                it.copy(
                    refreshing = false,
                    core = snapshot.core ?: it.core,
                    module = snapshot.module ?: it.module,
                    error = snapshot.error,
                )
            }
        }
    }

    fun setTakeover(enabled: Boolean) = perform("takeover") { client.setTakeover(enabled) }

    fun setFiltering(enabled: Boolean) = perform("filtering") { client.setFiltering(enabled) }

    fun clearCache() = perform("cache") { client.clearDnsCache() }

    fun disablePrivateDns() = perform("private-dns") { client.disablePrivateDns() }

    fun restartCore() = perform("restart") { client.restartCore() }

    private fun perform(key: String, block: suspend () -> ActionResult) {
        if (_state.value.busyAction != null) return
        _state.update { it.copy(busyAction = key, message = null) }
        viewModelScope.launch {
            val result = block()
            _state.update {
                it.copy(
                    busyAction = null,
                    message = if (result.ok) result.message else null,
                    error = if (result.ok) null else result.message,
                )
            }
            refresh()
        }
    }
}
