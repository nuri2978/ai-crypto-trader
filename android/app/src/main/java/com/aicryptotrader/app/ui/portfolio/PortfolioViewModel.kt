package com.aicryptotrader.app.ui.portfolio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aicryptotrader.app.data.MarketRepository
import com.aicryptotrader.app.data.PortfolioRepository
import com.aicryptotrader.app.data.local.PositionEntity
import com.aicryptotrader.app.data.local.TradeEntity
import com.aicryptotrader.app.data.local.WalletEntity
import com.aicryptotrader.app.data.settings.AppSettings
import com.aicryptotrader.app.data.settings.SettingsRepository
import com.aicryptotrader.app.domain.model.AppError
import com.aicryptotrader.app.ui.common.Poller
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface OrderFeedback {
    data class Done(val trade: TradeEntity) : OrderFeedback
    data class Rejected(val reason: PortfolioRepository.Reason) : OrderFeedback
}

data class PortfolioUi(
    val selected: String = MarketRepository.DEFAULT_SYMBOLS[0],
    val amount: String = "1000",
    val prices: Map<String, Double> = emptyMap(),
    val priceError: AppError? = null,
    val feedback: OrderFeedback? = null,
)

class PortfolioViewModel(
    private val portfolio: PortfolioRepository,
    private val market: MarketRepository,
    private val settingsRepo: SettingsRepository,
) : ViewModel() {
    val symbols = MarketRepository.DEFAULT_SYMBOLS
    val wallet: StateFlow<WalletEntity?> = portfolio.wallet.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val positions: StateFlow<List<PositionEntity>> = portfolio.positions.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val trades: StateFlow<List<TradeEntity>> = portfolio.trades(100).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val settings: StateFlow<AppSettings?> = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _ui = MutableStateFlow(PortfolioUi())
    val ui: StateFlow<PortfolioUi> = _ui.asStateFlow()

    private val poller = Poller(
        scope = viewModelScope,
        intervalSec = { settingsRepo.current().refreshSeconds },
        load = {
            val r = market.loadTickers()
            _ui.update { u -> u.copy(prices = r.data?.tickers?.associate { it.symbol to it.lastPrice } ?: u.prices, priceError = r.error) }
            r.error
        },
    )

    init {
        viewModelScope.launch { portfolio.ensureWallet() }
        poller.start()
    }

    fun select(symbol: String) = _ui.update { it.copy(selected = symbol, feedback = null) }
    fun setAmount(v: String) = _ui.update { it.copy(amount = v.filter { c -> c.isDigit() || c == ',' || c == '.' }.take(12), feedback = null) }
    fun setAmountPct(pct: Int) {
        val cash = wallet.value?.cash ?: return
        _ui.update { it.copy(amount = "%.2f".format(java.util.Locale.US, cash * pct / 100.0), feedback = null) }
    }

    private fun parsedAmount() = _ui.value.amount.replace(',', '.').toDoubleOrNull()

    fun buy() {
        val u = _ui.value
        val price = u.prices[u.selected] ?: return
        val amount = parsedAmount() ?: return reject(PortfolioRepository.Reason.INVALID_AMOUNT)
        viewModelScope.launch { show(portfolio.buy(u.selected, amount, price)) }
    }

    fun sell(fraction: Double) {
        val u = _ui.value
        val price = u.prices[u.selected] ?: return
        viewModelScope.launch { show(portfolio.sell(u.selected, fraction, price)) }
    }

    fun reset(balance: Double) = viewModelScope.launch {
        portfolio.reset(balance)
        _ui.update { it.copy(feedback = null) }
    }

    fun setAutoTrade(enabled: Boolean, pct: Int) = viewModelScope.launch { settingsRepo.setAutoTrade(enabled, pct) }

    fun refreshPrices() = poller.refreshNow()

    private fun reject(r: PortfolioRepository.Reason) = _ui.update { it.copy(feedback = OrderFeedback.Rejected(r)) }

    private fun show(r: PortfolioRepository.OrderResult) = _ui.update {
        it.copy(
            feedback = when (r) {
                is PortfolioRepository.OrderResult.Filled -> OrderFeedback.Done(r.trade)
                is PortfolioRepository.OrderResult.Rejected -> OrderFeedback.Rejected(r.reason)
            },
        )
    }
}
