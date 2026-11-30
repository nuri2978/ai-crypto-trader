package com.aicryptotrader.app.ui.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aicryptotrader.app.data.MarketRepository
import com.aicryptotrader.app.data.settings.AppSettings
import com.aicryptotrader.app.data.settings.SettingsRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import com.aicryptotrader.app.domain.model.AppError
import com.aicryptotrader.app.domain.model.ConnectionState
import com.aicryptotrader.app.domain.model.MarketSnapshot
import com.aicryptotrader.app.ui.common.Poller
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DashboardUiState(
    val snapshot: MarketSnapshot? = null,
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: AppError? = null,
)

class DashboardViewModel(
    private val repo: MarketRepository,
    settings: SettingsRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(DashboardUiState())
    val state: StateFlow<DashboardUiState> = _state.asStateFlow()
    val connection: StateFlow<ConnectionState> = repo.connection
    val activeExchange = repo.activeExchange
    val settings: StateFlow<AppSettings?> = settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val poller = Poller(
        scope = viewModelScope,
        intervalSec = { settings.current().refreshSeconds },
        onRetryCountdown = { err, sec -> repo.markRetrying(err, sec) },
        load = ::load,
    )

    init {
        poller.start()
        // Backend address / interval changed in Settings → reload immediately.
        viewModelScope.launch { settings.settings.drop(1).collect { poller.refreshNow() } }
    }

    private suspend fun load(): AppError? {
        val result = repo.loadTickers()
        _state.update {
            it.copy(
                snapshot = result.data ?: it.snapshot,
                loading = false,
                refreshing = false,
                error = result.error ?: if (result.data?.tickers.isNullOrEmpty()) AppError.NoData else null,
            )
        }
        return result.error
    }

    fun refresh() {
        _state.update { it.copy(refreshing = true) }
        poller.refreshNow()
    }
}
