package com.aicryptotrader.app.data

import com.aicryptotrader.app.data.engine.LocalMarketEngine
import com.aicryptotrader.app.data.local.AppDatabase
import com.aicryptotrader.app.data.local.ModelEntity
import com.aicryptotrader.app.data.local.SignalEventEntity
import com.aicryptotrader.app.data.local.SignalStateEntity
import com.aicryptotrader.app.data.settings.AppSettings
import com.aicryptotrader.app.data.settings.NotifyMode
import com.aicryptotrader.app.data.settings.SettingsRepository
import com.aicryptotrader.app.domain.strategy.Reason
import com.aicryptotrader.app.domain.strategy.Strategies
import com.aicryptotrader.app.domain.strategy.StrategyContext
import com.aicryptotrader.app.domain.strategy.StrategyId
import com.aicryptotrader.app.ui.format.Fmt
import com.aicryptotrader.app.domain.ml.ModelReport
import com.aicryptotrader.app.domain.ml.Signal
import com.aicryptotrader.app.domain.ml.Trainer
import com.aicryptotrader.app.domain.model.Timeframe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** A new BUY/SELL opportunity, plus what the virtual auto-trader did with it (if enabled). */
data class SignalEvent(
    val symbol: String,
    val signal: Signal,
    val probability: Double,
    val price: Double,
    val candleTime: Long,
    val autoTrade: PortfolioRepository.OrderResult? = null,
    val strategy: StrategyId = StrategyId.ML,
    /** Why: indicator values or the model's strongest feature contributions. */
    val reasons: List<Reason> = emptyList(),
    /** V1.3: the bot did not buy yet; it waits for the price to turn up by this % (0 = not waiting). */
    val awaitingConfirmPct: Double = 0.0,
)

/** Delivers signal notifications; implemented with Android notifications in the app, faked in tests. */
interface SignalNotifier {
    /** [silent] = no sound/vibration. Not called at all while notifications are off or snoozed. */
    fun notify(event: SignalEvent, silent: Boolean)
}

/**
 * Trains one model per symbol on years of closed 1h candles, compares it with rule-based
 * strategies, and turns the newest closed candle into a stance of the chosen strategy.
 * A notification is sent only when that stance changes, so an opportunity is reported once.
 */
class SignalRepository(
    private val db: AppDatabase,
    private val engine: LocalMarketEngine,
    private val settings: SettingsRepository,
    private val portfolio: PortfolioRepository,
    private val notifier: SignalNotifier,
    private val clock: () -> Long = System::currentTimeMillis,
    /** For TP/SL after automatic buys (optional in tests). */
    private val orders: OrderRepository? = null,
) {
    private val dao = db.signalDao()
    private val json = Json { ignoreUnknownKeys = true }
    private val checkLock = Mutex()

    val models: Flow<Map<String, ModelReport>> = dao.observeModels().map { list ->
        list.mapNotNull { e -> runCatching { json.decodeFromString(ModelReport.serializer(), e.reportJson) }.getOrNull()?.let { e.symbol to it } }.toMap()
    }
    val states: Flow<Map<String, SignalStateEntity>> = dao.observeStates().map { l -> l.associateBy { it.symbol } }
    fun events(limit: Int = 100): Flow<List<SignalEventEntity>> = dao.observeEvents(limit)

    /** Downloads history, trains and evaluates a model for [symbol]; replaces the previous one. */
    suspend fun train(symbol: String, onProgress: (Float) -> Unit = {}): ModelReport {
        val months = settings.current().trainingMonths
        val (exchange, candles) = engine.history(symbol, TF, months * 30) { onProgress(it * 0.9f) }
        val report = withContext(Dispatchers.Default) {
            Trainer.train(symbol, exchange.displayName, TF.code, candles, clock(), confirmPct = settings.current().entryConfirmPct)
        }
        dao.saveModel(ModelEntity(symbol, json.encodeToString(ModelReport.serializer(), report), report.trainedAt))
        onProgress(1f)
        return report
    }

    /** Strategy the bot trades for [report]'s symbol: the user's override or the training choice. */
    fun strategyFor(report: ModelReport, s: AppSettings): StrategyId =
        s.strategyOverrides[report.symbol]?.let { runCatching { StrategyId.valueOf(it) }.getOrNull() }?.takeIf { it.selectable } ?: report.selected

    /** Current stance and reasons for one symbol (no side effects) — used by the Signals screen. */
    suspend fun preview(report: ModelReport, strategy: StrategyId): Triple<Boolean, Double, List<Reason>> {
        val candles = engine.candles(report.symbol, TF, CHECK_BARS)
        return withContext(Dispatchers.Default) {
            val ctx = StrategyContext.of(candles, report.model, report.buyThreshold, report.sellThreshold)
            val pos = Strategies.positions(strategy, ctx)
            Triple(pos.last() == 1, ctx.probs.last() ?: 0.0, Strategies.explain(strategy, ctx))
        }
    }

    /**
     * Evaluates each trained symbol's strategy on the newest closed 1h candle. The stance
     * (LONG = strategy wants to hold the coin, FLAT = not) is stored; when it changes a
     * BUY or SELL opportunity is created, recorded with its reasons, notified (unless muted)
     * and — if enabled — executed in the virtual portfolio with the coin's TP/SL percentages.
     * Changes missed while the phone slept are caught on the next check.
     */
    suspend fun checkAll(): List<SignalEvent> = checkLock.withLock {
        val reports = dao.models().mapNotNull { runCatching { json.decodeFromString(ModelReport.serializer(), it.reportJson) }.getOrNull() }
        val s = settings.current()
        val out = mutableListOf<SignalEvent>()
        for (report in reports) {
            val strategy = strategyFor(report, s)
            val candles = engine.candles(report.symbol, TF, CHECK_BARS)
            val (pos, ctx) = withContext(Dispatchers.Default) {
                val ctx = StrategyContext.of(candles, report.model, report.buyThreshold, report.sellThreshold)
                Strategies.positions(strategy, ctx) to ctx
            }
            val last = candles.last()
            val stance = if (pos.last() == 1) LONG else FLAT
            val p = ctx.probs.last() ?: 0.0
            val prev = dao.state(report.symbol)
            dao.saveState(SignalStateEntity(report.symbol, stance, p, last.time, clock()))
            val changed = when {
                prev == null -> pos.size >= 2 && pos[pos.size - 1] != pos[pos.size - 2] // only a transition on the newest candle
                last.time <= prev.candleTime -> false
                else -> prev.signal != stance
            }
            if (!changed) {
                // The bot must hold what the strategy holds, even if it was switched on (or the
                // model trained / the strategy changed) while the stance was already LONG.
                if (s.autoTrade) reconcile(report.symbol, strategy, ctx, pos, stance, p, last, s)?.let { out += it }
                continue
            }

            val signal = if (stance == LONG) Signal.BUY else Signal.SELL
            val reasons = withContext(Dispatchers.Default) { Strategies.explain(strategy, ctx) }
            var event = SignalEvent(report.symbol, signal, p, last.close, last.time, strategy = strategy, reasons = reasons)
            if (s.autoTrade) {
                val r = autoTrade(event, s)
                event = event.copy(autoTrade = r.result, awaitingConfirmPct = r.awaitingPct)
            }
            dao.addEvent(
                SignalEventEntity(
                    symbol = event.symbol, signal = signal.name, probability = p, price = last.close, candleTime = last.time,
                    createdAt = clock(), reason = reasons.joinToString("\n") { it.text }, strategy = strategy.name,
                ),
            )
            if (!s.notificationsMuted(clock())) notifier.notify(event, silent = s.notifyMode == NotifyMode.SILENT)
            out += event
        }
        out
    }

    /**
     * Without a fresh signal: buys when the strategy is LONG but the bot holds nothing and has
     * not already traded this coin during the current LONG stretch (e.g. a take-profit/stop-loss
     * exit — then it waits for the next entry, like the backtest); sells a position the bot
     * itself opened when the strategy is FLAT. Only a filled order creates an event/notification.
     */
    private suspend fun reconcile(
        symbol: String, strategy: StrategyId, ctx: StrategyContext, pos: IntArray, stance: String,
        p: Double, last: com.aicryptotrader.app.domain.model.Candle, s: AppSettings,
    ): SignalEvent? {
        val held = portfolio.position(symbol)
        val signal: Signal
        val note: String
        if (stance == FLAT) orders?.cancelConfirmBuys(symbol)
        if (stance == LONG && held == null) {
            var start = pos.lastIndex
            while (start > 0 && pos[start - 1] == 1) start--
            val stanceStart = ctx.candles[start].time
            if (portfolio.tradesSince(symbol, stanceStart).isNotEmpty()) return null // already in & out this stretch
            // Already waiting for the turn up — or the wait for this stretch ended (expired): like the backtest, no re-entry.
            if (orders != null && orders.confirmBuysSince(symbol, stanceStart).isNotEmpty()) return null
            signal = Signal.BUY
            note = "Strateji ${Fmt.dateTime(stanceStart + TF.millis)} tarihinden beri AL bölgesinde; bot pozisyon açtı (geç giriş)"
        } else if (stance == FLAT && held != null && portfolio.lastTrade(symbol)?.let { it.side == "BUY" && it.source == "AUTO" } == true) {
            signal = Signal.SELL
            note = "Strateji NAKİT bölgesinde; botun açtığı pozisyon kapatıldı"
        } else {
            return null
        }
        val base0 = SignalEvent(symbol, signal, p, last.close, last.time, strategy = strategy)
        val r = autoTrade(base0, s)
        if (r.result !is PortfolioRepository.OrderResult.Filled && r.awaitingPct <= 0) return null
        val shownNote = if (r.awaitingPct > 0) {
            "Strateji AL bölgesinde; bot dipten %${Fmt.number(r.awaitingPct, 1)} dönüş bekliyor (geç giriş)"
        } else note
        val reasons = listOf(Reason(shownNote, 0)) + withContext(Dispatchers.Default) { Strategies.explain(strategy, ctx) }
        val event = base0.copy(autoTrade = r.result, awaitingConfirmPct = r.awaitingPct, reasons = reasons)
        dao.addEvent(
            SignalEventEntity(
                symbol = symbol, signal = signal.name, probability = p, price = last.close, candleTime = last.time,
                createdAt = clock(), reason = reasons.joinToString("\n") { it.text }, strategy = strategy.name,
            ),
        )
        if (!s.notificationsMuted(clock())) notifier.notify(event, silent = s.notifyMode == NotifyMode.SILENT)
        return event
    }

    private class AutoResult(val result: PortfolioRepository.OrderResult?, val awaitingPct: Double = 0.0)

    /**
     * BUY: with entry confirmation (and an order book of virtual orders) the bot does not buy at
     * once — it places a CONFIRM_BUY that buys when the price turns up from its low; otherwise it
     * buys now and applies the coin's TP/SL/trailing. SELL: sells everything and drops a wait.
     */
    private suspend fun autoTrade(e: SignalEvent, s: AppSettings): AutoResult = when (e.signal) {
        Signal.BUY -> if (portfolio.position(e.symbol) != null) AutoResult(null) else {
            val cash = portfolio.ensureWallet().cash
            val amount = cash * s.autoTradePct / 100.0
            if (orders != null && s.entryConfirmPct > 0) {
                val placed = orders.placeConfirmBuy(e.symbol, e.price, amount, s.entryConfirmPct, note = e.strategy.name)
                when (placed) {
                    is OrderRepository.PlaceResult.Placed -> AutoResult(null, s.entryConfirmPct)
                    is OrderRepository.PlaceResult.Rejected -> AutoResult(PortfolioRepository.OrderResult.Rejected(placed.reason))
                }
            } else {
                AutoResult(
                    portfolio.buy(e.symbol, amount, e.price, source = "AUTO").also { r ->
                        val exit = s.exitFor(e.symbol)
                        if (r is PortfolioRepository.OrderResult.Filled && (exit.takeProfitPct != null || exit.stopLossPct != null)) {
                            orders?.setProtectionPercent(e.symbol, exit.takeProfitPct, exit.stopLossPct, exit.effectiveTrail)
                        }
                    },
                )
            }
        }
        Signal.SELL -> {
            orders?.cancelConfirmBuys(e.symbol)
            AutoResult(if (portfolio.position(e.symbol) == null) null else portfolio.sell(e.symbol, 1.0, e.price, source = "AUTO"))
        }
        Signal.HOLD -> AutoResult(null)
    }

    companion object {
        val TF = Timeframe.H1
        /** EMA 200 warm-up + room for stateful strategies to settle. */
        const val CHECK_BARS = 500
        const val LONG = "LONG"
        const val FLAT = "FLAT"
    }
}
