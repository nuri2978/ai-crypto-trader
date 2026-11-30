package com.aicryptotrader.app.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aicryptotrader.app.data.CandleSeries
import com.aicryptotrader.app.data.MarketRepository
import com.aicryptotrader.app.data.settings.SettingsRepository
import com.aicryptotrader.app.domain.model.AppError
import com.aicryptotrader.app.domain.model.ConnectionState
import com.aicryptotrader.app.domain.model.Ticker
import com.aicryptotrader.app.domain.model.Timeframe
import com.aicryptotrader.app.ui.common.Poller
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class CoinDetailUiState(
    val symbol: String,
    val timeframe: Timeframe = Timeframe.H1,
    val series: CandleSeries? = null,
    val ticker: Ticker? = null,
    val loading: Boolean = true,
    val error: AppError? = null,
    /** Index of the candle whose OHLCV is shown; null = latest closed candle. */
    val selectedIndex: Int? = null,
)

class CoinDetailViewModel(
    symbol: String,
    private val repo: MarketRepository,
    settings: SettingsRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(CoinDetailUiState(symbol))
    val state: StateFlow<CoinDetailUiState> = _state.asStateFlow()
    val connection: StateFlow<ConnectionState> = repo.connection

    private val poller = Poller(
        scope = viewModelScope,
        intervalSec = { settings.current().refreshSeconds },
        onRetryCountdown = { err, sec -> repo.markRetrying(err, sec) },
        load = ::load,
    ).also { it.start() }

    private suspend fun load(): AppError? {
        val s = _state.value
        val candles = repo.loadCandles(s.symbol, s.timeframe, CANDLE_LIMIT)
        val tickers = repo.loadTickers()
        _state.update { cur ->
            if (cur.timeframe != s.timeframe) return@update cur // timeframe changed meanwhile
            val newSeries = candles.data ?: cur.series
            cur.copy(
                series = newSeries,
                ticker = tickers.data?.tickers?.firstOrNull { it.symbol == cur.symbol } ?: cur.ticker,
                loading = false,
                error = candles.error ?: if (newSeries?.candles.isNullOrEmpty()) AppError.NoData else null,
                // keep selection valid when data shifts
                selectedIndex = cur.selectedIndex?.takeIf { newSeries != null && it < newSeries.candles.size },
            )
        }
        return candles.error ?: tickers.error
    }

    fun setTimeframe(tf: Timeframe) {
        if (tf == _state.value.timeframe) return
        _state.update { it.copy(timeframe = tf, series = null, loading = true, selectedIndex = null, error = null) }
        poller.refreshNow()
    }

    fun select(index: Int?) = _state.update { it.copy(selectedIndex = index) }

    fun refresh() = poller.refreshNow()

    companion object {
        const val CANDLE_LIMIT = 300
    }
}
