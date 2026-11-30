package com.aicryptotrader.app.data

import com.aicryptotrader.app.data.engine.LocalMarketEngine
import com.aicryptotrader.app.data.local.AppDatabase
import com.aicryptotrader.app.data.local.ModelEntity
import com.aicryptotrader.app.data.local.SignalEventEntity
import com.aicryptotrader.app.data.local.SignalStateEntity
import com.aicryptotrader.app.data.settings.SettingsRepository
import com.aicryptotrader.app.domain.ml.Features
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
)

/** Delivers signal notifications; implemented with Android notifications in the app, faked in tests. */
interface SignalNotifier {
    /** [silent] = no sound/vibration. Not called at all while notifications are off or snoozed. */
    fun notify(event: SignalEvent, silent: Boolean)
}

/**
 * Trains one model per symbol on years of closed 1h candles and turns the newest closed
 * candle into BUY / SELL / HOLD. A notification is sent only when a symbol's signal
 * *changes* to BUY or SELL, so the same opportunity is never reported twice.
 */
class SignalRepository(
    private val db: AppDatabase,
    private val engine: LocalMarketEngine,
    private val settings: SettingsRepository,
    private val portfolio: PortfolioRepository,
    private val notifier: SignalNotifier,
    private val clock: () -> Long = System::currentTimeMillis,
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

    /**
     * Evaluates every trained model on the newest closed 1h candle. Returns the new
     * opportunities (signal changed to BUY or SELL); notifies and auto-trades for each.
     */
    suspend fun checkAll(): List<SignalEvent> = checkLock.withLock {
        val reports = dao.models().mapNotNull { runCatching { json.decodeFromString(ModelReport.serializer(), it.reportJson) }.getOrNull() }
        val s = settings.current()
        val out = mutableListOf<SignalEvent>()
        for (report in reports) {
            val candles = engine.candles(report.symbol, TF, Features.WARMUP + 100)
            val feats = withContext(Dispatchers.Default) { Features.build(candles) }
            val x = feats.lastOrNull() ?: continue
            val p = report.model.predict(x)
            val signal = Trainer.signalFor(p, report)
            val last = candles.last()
            val prev = dao.state(report.symbol)
            dao.saveState(SignalStateEntity(report.symbol, signal.name, p, last.time, clock()))
            val isNewCandle = prev == null || last.time > prev.candleTime
            if (!isNewCandle || signal == Signal.HOLD || signal.name == prev?.signal) continue

            var event = SignalEvent(report.symbol, signal, p, last.close, last.time)
            if (s.autoTrade) event = event.copy(autoTrade = autoTrade(event, s.autoTradePct))
            dao.addEvent(SignalEventEntity(symbol = event.symbol, signal = signal.name, probability = p, price = last.close, candleTime = last.time, createdAt = clock()))
            if (!s.notificationsMuted(clock())) notifier.notify(event, silent = s.notifyMode == com.aicryptotrader.app.data.settings.NotifyMode.SILENT)
            out += event
        }
        out
    }

    private suspend fun autoTrade(e: SignalEvent, pct: Int): PortfolioRepository.OrderResult? = when (e.signal) {
        Signal.BUY -> if (portfolio.position(e.symbol) != null) null else {
            val cash = portfolio.ensureWallet().cash
            portfolio.buy(e.symbol, cash * pct / 100.0, e.price, source = "AUTO")
        }
        Signal.SELL -> if (portfolio.position(e.symbol) == null) null else portfolio.sell(e.symbol, 1.0, e.price, source = "AUTO")
        Signal.HOLD -> null
    }

    companion object {
        val TF = Timeframe.H1
    }
}
