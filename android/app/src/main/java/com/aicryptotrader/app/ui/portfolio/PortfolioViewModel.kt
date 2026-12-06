package com.aicryptotrader.app.ui.portfolio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aicryptotrader.app.data.MarketRepository
import com.aicryptotrader.app.data.OrderRepository
import com.aicryptotrader.app.data.OrderType
import com.aicryptotrader.app.data.PortfolioRepository
import com.aicryptotrader.app.data.PortfolioStats
import com.aicryptotrader.app.data.engine.Exchange
import com.aicryptotrader.app.data.engine.LocalMarketEngine
import com.aicryptotrader.app.data.engine.OrderBook
import com.aicryptotrader.app.data.local.EquitySnapshotEntity
import com.aicryptotrader.app.data.local.PendingOrderEntity
import com.aicryptotrader.app.data.local.PositionEntity
import com.aicryptotrader.app.data.local.TradeEntity
import com.aicryptotrader.app.data.local.WalletEntity
import com.aicryptotrader.app.data.settings.AppSettings
import com.aicryptotrader.app.data.settings.ExitPref
import com.aicryptotrader.app.data.settings.SettingsRepository
import com.aicryptotrader.app.domain.model.AppError
import com.aicryptotrader.app.domain.model.Candle
import com.aicryptotrader.app.domain.model.Ticker
import com.aicryptotrader.app.domain.model.Timeframe
import com.aicryptotrader.app.domain.trading.FillEstimate
import com.aicryptotrader.app.domain.trading.Fills
import com.aicryptotrader.app.ui.common.Poller
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

enum class Side { BUY, SELL }
enum class OrderMode { MARKET, LIMIT }

sealed interface OrderFeedback {
    data class Done(val trade: TradeEntity, val protectionSet: Boolean = false) : OrderFeedback
    data class Placed(val type: OrderType, val price: Double) : OrderFeedback
    data class ProtectionSaved(val takeProfit: Double?, val stopLoss: Double?) : OrderFeedback
    data class Rejected(val reason: PortfolioRepository.Reason) : OrderFeedback
}

data class PortfolioUi(
    val selected: String = MarketRepository.DEFAULT_SYMBOLS[0],
    val side: Side = Side.BUY,
    val mode: OrderMode = OrderMode.MARKET,
    val amount: String = "1000",
    val sellFraction: Double = 1.0,
    val limitPrice: String = "",
    /** Net take-profit / stop-loss % typed in the ticket ("" = none). */
    val takeProfitPct: String = "",
    val stopLossPct: String = "",
    val useForBot: Boolean = false,
    /** Trailing distance after the take-profit is reached (0 = sell at the target). */
    val trailPct: Double = ExitPref.DEFAULT_TRAIL_PCT,
    val tickers: Map<String, Ticker> = emptyMap(),
    val priceError: AppError? = null,
    val candles: List<Candle> = emptyList(),
    val book: OrderBook? = null,
    val bookExchange: Exchange? = null,
    val bookError: AppError? = null,
    val feedback: OrderFeedback? = null,
) {
    val price: Double? get() = tickers[selected]?.lastPrice
    val amountValue: Double? get() = amount.replace(',', '.').toDoubleOrNull()
    val limitValue: Double? get() = limitPrice.replace(',', '.').toDoubleOrNull()
    val tpValue: Double? get() = takeProfitPct.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 }
    val slValue: Double? get() = stopLossPct.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 && it < 100 }
}

class PortfolioViewModel(
    private val portfolio: PortfolioRepository,
    private val orders: OrderRepository,
    private val market: MarketRepository,
    private val engine: LocalMarketEngine,
    private val settingsRepo: SettingsRepository,
) : ViewModel() {
    val symbols = MarketRepository.DEFAULT_SYMBOLS
    val wallet: StateFlow<WalletEntity?> = portfolio.wallet.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val positions: StateFlow<List<PositionEntity>> = portfolio.positions.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val trades: StateFlow<List<TradeEntity>> = portfolio.trades(100).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val orderList: StateFlow<List<PendingOrderEntity>> = orders.orders(50).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val snapshots: StateFlow<List<EquitySnapshotEntity>> =
        portfolio.snapshots(System.currentTimeMillis() - 90L * 86_400_000L).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val settings: StateFlow<AppSettings?> = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _stats = MutableStateFlow<PortfolioStats?>(null)
    val stats: StateFlow<PortfolioStats?> = _stats.asStateFlow()

    private val _ui = MutableStateFlow(PortfolioUi())
    val ui: StateFlow<PortfolioUi> = _ui.asStateFlow()

    private val poller = Poller(
        scope = viewModelScope,
        intervalSec = { settingsRepo.current().refreshSeconds },
        load = ::load,
    )

    init {
        viewModelScope.launch {
            portfolio.ensureWallet()
            prefillExits(_ui.value.selected)
        }
        viewModelScope.launch { trades.collect { _stats.value = portfolio.stats() } }
        poller.start()
    }

    private suspend fun load(): AppError? {
        val r = market.loadTickers()
        _ui.update { u -> u.copy(tickers = r.data?.tickers?.associateBy { it.symbol } ?: u.tickers, priceError = r.error) }
        loadMarket(_ui.value.selected)
        return r.error
    }

    /** Chart candles and the order book of the selected coin. */
    private suspend fun loadMarket(symbol: String) {
        val c = market.loadCandles(symbol, Timeframe.H1, 120)
        val book = try {
            engine.orderBook(symbol, 20) to null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null to MarketRepository.mapError(e)
        }
        _ui.update { u ->
            if (u.selected != symbol) u else u.copy(
                candles = c.data?.candles ?: u.candles,
                book = book.first?.second,
                bookExchange = book.first?.first,
                bookError = book.second,
            )
        }
    }

    private suspend fun prefillExits(symbol: String) {
        val e = settingsRepo.current().exitFor(symbol)
        _ui.update {
            it.copy(
                takeProfitPct = e.takeProfitPct?.let(::fmtPct) ?: "",
                stopLossPct = e.stopLossPct?.let(::fmtPct) ?: "",
                trailPct = e.effectiveTrail,
            )
        }
    }

    private fun fmtPct(v: Double) = if (v % 1.0 == 0.0) v.toInt().toString() else "%.2f".format(Locale.US, v)

    fun select(symbol: String) {
        if (symbol == _ui.value.selected) return
        _ui.update { it.copy(selected = symbol, feedback = null, candles = emptyList(), book = null, limitPrice = "") }
        viewModelScope.launch {
            prefillExits(symbol)
            loadMarket(symbol)
        }
    }

    fun setSide(side: Side) = _ui.update { it.copy(side = side, feedback = null) }
    fun setMode(mode: OrderMode) = _ui.update { u ->
        u.copy(mode = mode, feedback = null, limitPrice = if (mode == OrderMode.LIMIT && u.limitPrice.isEmpty()) u.price?.let { "%.2f".format(Locale.US, it) } ?: "" else u.limitPrice)
    }
    fun setAmount(v: String) = _ui.update { it.copy(amount = clean(v), feedback = null) }
    fun setLimitPrice(v: String) = _ui.update { it.copy(limitPrice = clean(v), feedback = null) }
    fun setSellFraction(f: Double) = _ui.update { it.copy(sellFraction = f, feedback = null) }
    fun setTakeProfit(v: String) = _ui.update { it.copy(takeProfitPct = clean(v).take(6), feedback = null) }
    fun setStopLoss(v: String) = _ui.update { it.copy(stopLossPct = clean(v).take(5), feedback = null) }
    fun setUseForBot(b: Boolean) = _ui.update { it.copy(useForBot = b) }
    fun setTrail(pct: Double) = _ui.update { it.copy(trailPct = pct, feedback = null) }
    fun setEntryConfirm(pct: Double) = viewModelScope.launch { settingsRepo.setEntryConfirm(pct) }
    fun setAmountPct(pct: Int) {
        val cash = wallet.value?.cash ?: return
        _ui.update { it.copy(amount = "%.2f".format(Locale.US, cash * pct / 100.0), feedback = null) }
    }

    private fun clean(v: String) = v.filter { c -> c.isDigit() || c == ',' || c == '.' }.take(14)

    /** Market-order estimate from the live order book (null if no book). */
    fun estimate(u: PortfolioUi, position: PositionEntity?): FillEstimate? {
        val b = u.book ?: return null
        return when (u.side) {
            Side.BUY -> u.amountValue?.let { Fills.buy(b.asks, it * (1 - PortfolioRepository.FEE_RATE)) }
            Side.SELL -> position?.let { Fills.sell(b.bids, it.quantity * u.sellFraction) }
        }
    }

    fun submit() {
        val u = _ui.value
        viewModelScope.launch {
            val pos = portfolio.position(u.selected)
            when {
                u.mode == OrderMode.LIMIT -> {
                    val px = u.limitValue ?: return@launch reject(PortfolioRepository.Reason.INVALID_PRICE)
                    val type = if (u.side == Side.BUY) OrderType.LIMIT_BUY else OrderType.LIMIT_SELL
                    when (val r = orders.place(u.selected, type, px, amountUsdt = u.amountValue ?: 0.0, fraction = u.sellFraction)) {
                        is OrderRepository.PlaceResult.Placed -> show(OrderFeedback.Placed(type, px))
                        is OrderRepository.PlaceResult.Rejected -> reject(r.reason)
                    }
                }
                u.side == Side.BUY -> {
                    val amount = u.amountValue ?: return@launch reject(PortfolioRepository.Reason.INVALID_AMOUNT)
                    // Realistic fill: walk the asks; fall back to the last price without a book.
                    val px = estimate(u, pos)?.avgPrice ?: u.price ?: return@launch reject(PortfolioRepository.Reason.INVALID_PRICE)
                    when (val r = portfolio.buy(u.selected, amount, px)) {
                        is PortfolioRepository.OrderResult.Filled -> {
                            val protect = u.tpValue != null || u.slValue != null
                            if (protect) orders.setProtectionPercent(u.selected, u.tpValue, u.slValue, u.trailPct)
                            if (u.useForBot) settingsRepo.setExit(u.selected, ExitPref(u.tpValue, u.slValue, u.trailPct))
                            show(OrderFeedback.Done(r.trade, protect))
                        }
                        is PortfolioRepository.OrderResult.Rejected -> reject(r.reason)
                    }
                }
                else -> {
                    val px = estimate(u, pos)?.avgPrice ?: u.price ?: return@launch reject(PortfolioRepository.Reason.INVALID_PRICE)
                    when (val r = portfolio.sell(u.selected, u.sellFraction, px)) {
                        is PortfolioRepository.OrderResult.Filled -> show(OrderFeedback.Done(r.trade))
                        is PortfolioRepository.OrderResult.Rejected -> reject(r.reason)
                    }
                }
            }
            loadMarket(u.selected)
        }
    }

    /** Sets / replaces take-profit and stop-loss (net %) of the selected coin's open position. */
    fun saveProtection() {
        val u = _ui.value
        viewModelScope.launch {
            val r = orders.setProtectionPercent(u.selected, u.tpValue, u.slValue, u.trailPct)
            if (u.useForBot) settingsRepo.setExit(u.selected, ExitPref(u.tpValue, u.slValue, u.trailPct))
            val rejected = r.filterIsInstance<OrderRepository.PlaceResult.Rejected>().firstOrNull()
            if (rejected != null) reject(rejected.reason) else show(OrderFeedback.ProtectionSaved(u.tpValue, u.slValue))
        }
    }

    fun cancelOrder(id: Long) = viewModelScope.launch { orders.cancel(id) }

    fun reset(balance: Double) = viewModelScope.launch {
        portfolio.reset(balance)
        _ui.update { it.copy(feedback = null) }
    }

    fun setAutoTrade(enabled: Boolean, pct: Int) = viewModelScope.launch { settingsRepo.setAutoTrade(enabled, pct) }

    fun refresh() = poller.refreshNow()

    private fun reject(r: PortfolioRepository.Reason) = show(OrderFeedback.Rejected(r))
    private fun show(f: OrderFeedback) = _ui.update { it.copy(feedback = f) }
}
