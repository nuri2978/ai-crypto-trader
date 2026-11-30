package com.aicryptotrader.app.ui.analysis

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aicryptotrader.app.data.CandleSeries
import com.aicryptotrader.app.data.MarketRepository
import com.aicryptotrader.app.data.settings.SettingsRepository
import com.aicryptotrader.app.domain.indicators.IndicatorSet
import com.aicryptotrader.app.domain.model.AppError
import com.aicryptotrader.app.domain.model.ConnectionState
import com.aicryptotrader.app.domain.model.Timeframe
import com.aicryptotrader.app.ui.common.Poller
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

data class AnalysisUiState(
    val symbol: String,
    val timeframe: Timeframe = Timeframe.H1,
    val series: CandleSeries? = null,
    val indicators: IndicatorSet? = null,
    val loading: Boolean = true,
    val error: AppError? = null,
    val showEma: Boolean = true,
    val showBollinger: Boolean = true,
)

class AnalysisViewModel(
    initialSymbol: String,
    private val repo: MarketRepository,
    settings: SettingsRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(AnalysisUiState(initialSymbol))
    val state: StateFlow<AnalysisUiState> = _state.asStateFlow()
    val connection: StateFlow<ConnectionState> = repo.connection
    val symbols: StateFlow<List<String>> = repo.symbols

    private val poller = Poller(
        scope = viewModelScope,
        intervalSec = { settings.current().refreshSeconds },
        onRetryCountdown = { err, sec -> repo.markRetrying(err, sec) },
        load = ::load,
    ).also { it.start() }

    private suspend fun load(): AppError? {
        val req = _state.value
        val result = repo.loadCandles(req.symbol, req.timeframe, CANDLE_LIMIT)
        val series = result.data
        val indicators = series?.let { s -> withContext(Dispatchers.Default) { IndicatorSet.from(s.candles.map { it.close }) } }
        _state.update { cur ->
            if (cur.symbol != req.symbol || cur.timeframe != req.timeframe) return@update cur
            cur.copy(
                series = series ?: cur.series,
                indicators = indicators ?: cur.indicators,
                loading = false,
                error = result.error ?: if (series?.candles.isNullOrEmpty()) AppError.NoData else null,
            )
        }
        return result.error
    }

    fun setSymbol(symbol: String) {
        if (symbol == _state.value.symbol) return
        _state.update { it.copy(symbol = symbol, series = null, indicators = null, loading = true, error = null) }
        poller.refreshNow()
    }

    fun setTimeframe(tf: Timeframe) {
        if (tf == _state.value.timeframe) return
        _state.update { it.copy(timeframe = tf, series = null, indicators = null, loading = true, error = null) }
        poller.refreshNow()
    }

    fun toggleEma() = _state.update { it.copy(showEma = !it.showEma) }
    fun toggleBollinger() = _state.update { it.copy(showBollinger = !it.showBollinger) }
    fun refresh() = poller.refreshNow()

    companion object {
        /** EMA 200 needs ≥200 candles of warm-up; 500 leaves 300 fully-defined points. */
        const val CANDLE_LIMIT = 500
    }
}
