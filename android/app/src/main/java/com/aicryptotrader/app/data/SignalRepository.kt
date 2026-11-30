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
            Trainer.train(symbol, exchange.displayName, TF.code, candles, clock())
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
            if (!changed) continue

            val signal = if (stance == LONG) Signal.BUY else Signal.SELL
            val reasons = withContext(Dispatchers.Default) { Strategies.explain(strategy, ctx) }
            var event = SignalEvent(report.symbol, signal, p, last.close, last.time, strategy = strategy, reasons = reasons)
            if (s.autoTrade) event = event.copy(autoTrade = autoTrade(event, s))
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

    private suspend fun autoTrade(e: SignalEvent, s: AppSettings): PortfolioRepository.OrderResult? = when (e.signal) {
        Signal.BUY -> if (portfolio.position(e.symbol) != null) null else {
            val cash = portfolio.ensureWallet().cash
            portfolio.buy(e.symbol, cash * s.autoTradePct / 100.0, e.price, source = "AUTO").also { r ->
                val exit = s.exitFor(e.symbol)
                if (r is PortfolioRepository.OrderResult.Filled && (exit.takeProfitPct != null || exit.stopLossPct != null)) {
                    orders?.setProtectionPercent(e.symbol, exit.takeProfitPct, exit.stopLossPct)
                }
            }
        }
        Signal.SELL -> if (portfolio.position(e.symbol) == null) null else portfolio.sell(e.symbol, 1.0, e.price, source = "AUTO")
        Signal.HOLD -> null
    }

    companion object {
        val TF = Timeframe.H1
        /** EMA 200 warm-up + room for stateful strategies to settle. */
        const val CHECK_BARS = 500
        const val LONG = "LONG"
        const val FLAT = "FLAT"
    }
}
