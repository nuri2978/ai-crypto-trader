package com.aicryptotrader.app.data

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.aicryptotrader.app.FakeBackend
import com.aicryptotrader.app.background.SignalWorker
import com.aicryptotrader.app.data.engine.Exchange
import com.aicryptotrader.app.data.engine.GateProvider
import com.aicryptotrader.app.data.engine.HttpJson
import com.aicryptotrader.app.data.engine.LocalMarketEngine
import com.aicryptotrader.app.data.local.AppDatabase
import com.aicryptotrader.app.data.local.ModelEntity
import com.aicryptotrader.app.data.remote.MarketApiFactory
import com.aicryptotrader.app.data.settings.NotifyMode
import com.aicryptotrader.app.data.settings.SettingsRepository
import com.aicryptotrader.app.domain.ml.ModelReport
import com.aicryptotrader.app.domain.ml.Signal
import com.aicryptotrader.app.domain.strategy.StrategyId
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class PortfolioAndSignalsTest {
    private lateinit var db: AppDatabase
    private lateinit var portfolio: PortfolioRepository
    private lateinit var fake: FakeBackend
    private lateinit var settings: SettingsRepository
    private lateinit var signals: SignalRepository
    private lateinit var orders: OrderRepository
    private val notified = mutableListOf<Pair<SignalEvent, Boolean>>()

    @Before fun setUp() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = AppDatabase.build(ctx, inMemory = true)
        portfolio = PortfolioRepository(db)
        fake = FakeBackend().start()
        val file = File(ctx.filesDir, "sig_${System.nanoTime()}.preferences_pb")
        settings = SettingsRepository(PreferenceDataStoreFactory.create { file })
        settings.setExchange(Exchange.GATE)
        settings.setTrainingMonths(6)
        val engine = LocalMarketEngine(db.engineCandleDao(), listOf(GateProvider(HttpJson(MarketApiFactory.defaultClient())) { fake.baseUrl }), { settings.current().exchange })
        orders = OrderRepository(db, portfolio)
        orders.exitProvider = { settings.current().exitFor(it) }
        portfolio.afterBuy = { orders.refreshPercentOrders(it) }
        portfolio.afterSell = { orders.cancelOrphans(it) }
        signals = SignalRepository(db, engine, settings, portfolio, object : SignalNotifier {
            override fun notify(event: SignalEvent, silent: Boolean) { notified += event to silent }
        }, orders = orders)
    }

    @After fun tearDown() {
        db.close()
        fake.shutdown()
    }

    // ---------------- portfolio ----------------

    @Test fun buyAndSellWithFeesAndPnl() = runBlocking {
        assertEquals(10_000.0, portfolio.ensureWallet().cash, 1e-9)
        val buy = portfolio.buy("BTC/USDT", 1_000.0, 50_000.0) as PortfolioRepository.OrderResult.Filled
        assertEquals(1.0, buy.trade.fee, 1e-9)
        assertEquals(999.0 / 50_000.0, buy.trade.quantity, 1e-12)
        assertEquals(9_000.0, db.portfolioDao().wallet()!!.cash, 1e-9)
        val pos = portfolio.position("BTC/USDT")!!
        assertEquals(1_000.0 / pos.quantity, pos.avgPrice, 1e-6) // avg cost includes the fee

        val half = portfolio.sell("BTC/USDT", 0.5, 60_000.0) as PortfolioRepository.OrderResult.Filled
        val q = buy.trade.quantity / 2
        assertEquals(q * 60_000 * 0.001, half.trade.fee, 1e-9)
        assertEquals(q * 60_000 * 0.999 - q * pos.avgPrice, half.trade.realizedPnl, 1e-6)
        assertEquals(q, portfolio.position("BTC/USDT")!!.quantity, 1e-12)

        portfolio.sell("BTC/USDT", 1.0, 60_000.0)
        assertNull(portfolio.position("BTC/USDT"))
        val cash = db.portfolioDao().wallet()!!.cash
        assertEquals(9_000.0 + buy.trade.quantity * 60_000 * 0.999, cash, 1e-6)
        assertEquals(3, db.portfolioDao().allTrades().size)
    }

    @Test fun rejectsInvalidOrders() = runBlocking {
        val r1 = portfolio.buy("ETH/USDT", 20_000.0, 3_000.0) as PortfolioRepository.OrderResult.Rejected
        assertEquals(PortfolioRepository.Reason.INSUFFICIENT_CASH, r1.reason)
        val r2 = portfolio.sell("ETH/USDT", 1.0, 3_000.0) as PortfolioRepository.OrderResult.Rejected
        assertEquals(PortfolioRepository.Reason.NO_POSITION, r2.reason)
        val r3 = portfolio.buy("ETH/USDT", 0.0, 3_000.0) as PortfolioRepository.OrderResult.Rejected
        assertEquals(PortfolioRepository.Reason.INVALID_AMOUNT, r3.reason)
        val r4 = portfolio.buy("ETH/USDT", 100.0, Double.NaN) as PortfolioRepository.OrderResult.Rejected
        assertEquals(PortfolioRepository.Reason.INVALID_PRICE, r4.reason)
        assertEquals(10_000.0, db.portfolioDao().wallet()!!.cash, 1e-9)
    }

    @Test fun resetStartsOver() = runBlocking {
        portfolio.buy("SOL/USDT", 500.0, 150.0)
        portfolio.reset(2_500.0)
        assertEquals(2_500.0, db.portfolioDao().wallet()!!.cash, 1e-9)
        assertEquals(2_500.0, db.portfolioDao().wallet()!!.initialBalance, 1e-9)
        assertNull(portfolio.position("SOL/USDT"))
        assertTrue(db.portfolioDao().allTrades().isEmpty())
    }

    // ---------------- training + signals + notifications ----------------

    private suspend fun forceThresholds(symbol: String, buy: Double, sell: Double) {
        val json = Json { ignoreUnknownKeys = true }
        val m = db.signalDao().model(symbol)!!
        val r = json.decodeFromString(ModelReport.serializer(), m.reportJson).copy(buyThreshold = buy, sellThreshold = sell)
        db.signalDao().saveModel(ModelEntity(symbol, json.encodeToString(ModelReport.serializer(), r), r.trainedAt))
    }

    @Test fun trainsOnHistoryAndReportsOnUnseenPeriod() = runBlocking {
        var lastProgress = 0f
        val r = signals.train("BTC/USDT") { lastProgress = it }
        assertEquals(1f, lastProgress)
        assertEquals("Gate.io", r.exchange)
        assertTrue("6 months of 1h candles", r.historyTo - r.historyFrom > 170L * 86_400_000L)
        assertTrue(r.testRows > 0 && r.trainRows > r.testRows)
        assertEquals(setOf("BTC/USDT"), signals.models.first().keys)
    }

    /** Makes the stored state look like the previous check saw [stance] one candle earlier. */
    private suspend fun pretendPrevious(symbol: String, stance: String) {
        val st = db.signalDao().state(symbol)!!
        db.signalDao().saveState(st.copy(signal = stance, candleTime = st.candleTime - 3_600_000L))
    }

    @Test fun notifiesOnStanceChangeWithReasonsAutoTradesWithTpSlAndRespectsMute() = runBlocking {
        signals.train("ETH/USDT")
        settings.setStrategyOverride("ETH/USDT", "ML")
        settings.setExit("ETH/USDT", com.aicryptotrader.app.data.settings.ExitPref(5.0, 3.0))
        settings.setEntryConfirm(0.0) // buy right on the signal (confirmation is tested separately)

        // auto-trading off: the first evaluation only records the stance
        forceThresholds("ETH/USDT", buy = 0.0, sell = -1.0) // ML always long
        assertTrue(signals.checkAll().isEmpty())
        assertEquals(SignalRepository.LONG, db.signalDao().state("ETH/USDT")!!.signal)

        // auto-trading switched on while the strategy is already LONG → the bot buys right away
        settings.setAutoTrade(true, 50)
        val buy = signals.checkAll()
        assertEquals(listOf(Signal.BUY), buy.map { it.signal })
        assertTrue("reasons explain the late entry", buy[0].reasons.first().text.contains("geç giriş"))
        assertEquals(1, notified.size)
        assertEquals(false, notified[0].second)
        val auto = buy[0].autoTrade as PortfolioRepository.OrderResult.Filled
        assertEquals(5_000.0, auto.trade.quantity * auto.trade.price + auto.trade.fee, 1e-6)
        val open = db.orderDao().open()
        assertEquals(setOf("TAKE_PROFIT", "STOP_LOSS"), open.map { it.type }.toSet())
        assertEquals(setOf(5.0, 3.0), open.map { it.percent }.toSet())
        assertTrue(signals.events().first().first().reason.isNotBlank())

        // holding → nothing more on the same candle
        assertTrue(signals.checkAll().isEmpty())
        assertEquals(1, notified.size)

        // closed during this LONG stretch (like a take-profit) → no immediate re-buy
        portfolio.sell("ETH/USDT", 1.0, 3_000.0)
        assertTrue(db.orderDao().open().isEmpty()) // its TP/SL were cancelled
        assertTrue(signals.checkAll().isEmpty())
        assertNull(portfolio.position("ETH/USDT"))

        // a genuine new entry signal (FLAT → LONG on a newer candle) buys again
        pretendPrevious("ETH/USDT", SignalRepository.FLAT)
        assertEquals(listOf(Signal.BUY), signals.checkAll().map { it.signal })
        assertTrue(portfolio.position("ETH/USDT") != null)

        // stance flips to FLAT → SELL on the silent channel, the bot's position is closed
        pretendPrevious("ETH/USDT", SignalRepository.LONG)
        forceThresholds("ETH/USDT", buy = 2.0, sell = 1.0) // ML never enters
        settings.setNotifyMode(NotifyMode.SILENT)
        assertEquals(listOf(Signal.SELL), signals.checkAll().map { it.signal })
        assertEquals(true, notified.last().second)
        assertNull(portfolio.position("ETH/USDT"))
        assertTrue(db.orderDao().open().isEmpty())

        // snoozed: event recorded, no notification
        pretendPrevious("ETH/USDT", SignalRepository.LONG)
        settings.setSnoozeUntil(System.currentTimeMillis() + 3_600_000L)
        val before = notified.size
        assertEquals(1, signals.checkAll().size)
        assertEquals(before, notified.size)

        // notifications OFF
        settings.setSnoozeUntil(0L)
        settings.setNotifyMode(NotifyMode.OFF)
        pretendPrevious("ETH/USDT", SignalRepository.LONG)
        assertEquals(1, signals.checkAll().size)
        assertEquals(before, notified.size)
        assertEquals(5, signals.events().first().size)
    }

    @Test fun botWaitsForTheTurnUpBeforeBuyingAndDropsTheWaitWhenFlat() = runBlocking {
        signals.train("ETH/USDT")
        settings.setStrategyOverride("ETH/USDT", "ML")
        settings.setExit("ETH/USDT", com.aicryptotrader.app.data.settings.ExitPref(5.0, null, 2.0))
        settings.setEntryConfirm(1.0)
        forceThresholds("ETH/USDT", buy = 0.0, sell = -1.0) // always long
        signals.checkAll()
        settings.setAutoTrade(true, 50)

        // the strategy is LONG, but the bot does not buy yet: it waits for a 1 % turn up
        val ev = signals.checkAll().single()
        assertEquals(Signal.BUY, ev.signal)
        assertNull(ev.autoTrade)
        assertEquals(1.0, ev.awaitingConfirmPct, 0.0)
        assertTrue(ev.reasons.first().text.contains("dönüş"))
        assertNull(portfolio.position("ETH/USDT"))
        val wait = orders.openConfirmBuy("ETH/USDT")!!
        assertEquals(ev.price, wait.triggerPrice, 1e-9)
        assertTrue(signals.checkAll().isEmpty()) // still waiting, no duplicate
        assertEquals(1, db.orderDao().open().size)

        // price keeps falling, then turns up 1 % from the low → bought
        val low = ev.price * 0.95
        assertTrue(orders.evaluate(mapOf("ETH/USDT" to low)).isEmpty())
        assertEquals(1, orders.evaluate(mapOf("ETH/USDT" to low * 1.011)).size)
        val pos = portfolio.position("ETH/USDT")!!
        assertEquals("AUTO", portfolio.lastTrade("ETH/USDT")!!.source)
        val tp = db.orderDao().open().single { it.type == "TAKE_PROFIT" }
        assertEquals(2.0, tp.trailPct, 0.0)
        assertTrue(pos.avgPrice < ev.price) // bought cheaper than at the signal

        // the stance flips to FLAT → the bot sells its position
        pretendPrevious("ETH/USDT", SignalRepository.LONG)
        forceThresholds("ETH/USDT", buy = 2.0, sell = 1.0)
        assertEquals(listOf(Signal.SELL), signals.checkAll().map { it.signal })
        assertNull(portfolio.position("ETH/USDT"))

        // a new LONG stance starts another wait; going FLAT before the turn cancels it
        forceThresholds("ETH/USDT", buy = 0.0, sell = -1.0)
        pretendPrevious("ETH/USDT", SignalRepository.FLAT)
        assertEquals(1.0, signals.checkAll().single().awaitingConfirmPct, 0.0)
        val w2 = orders.openConfirmBuy("ETH/USDT")!!
        forceThresholds("ETH/USDT", buy = 2.0, sell = 1.0)
        pretendPrevious("ETH/USDT", SignalRepository.LONG)
        signals.checkAll()
        assertNull(orders.openConfirmBuy("ETH/USDT"))
        assertEquals(OrderRepository.NOTE_SIGNAL_GONE, db.orderDao().byId(w2.id)!!.note)
        assertNull(portfolio.position("ETH/USDT"))
    }

    @Test fun botClosesItsOwnPositionWhenStrategyIsFlatButNotManualOnes() = runBlocking {
        signals.train("BTC/USDT")
        settings.setStrategyOverride("BTC/USDT", "ML")
        forceThresholds("BTC/USDT", buy = 2.0, sell = 1.0) // always FLAT
        signals.checkAll() // records FLAT
        settings.setAutoTrade(true, 25)
        portfolio.buy("BTC/USDT", 500.0, 90_000.0) // manual position
        assertTrue(signals.checkAll().isEmpty())
        assertTrue(portfolio.position("BTC/USDT") != null) // manual positions are left alone
        portfolio.sell("BTC/USDT", 1.0, 90_000.0)
        portfolio.buy("BTC/USDT", 500.0, 90_000.0, source = "AUTO") // e.g. bought by the bot earlier
        assertEquals(listOf(Signal.SELL), signals.checkAll().map { it.signal })
        assertNull(portfolio.position("BTC/USDT"))
    }

    @Test fun trainingComparesStrategiesAndSuggestsExits() = runBlocking {
        val r = signals.train("SOL/USDT")
        assertEquals(StrategyId.entries.toSet(), r.strategies.map { it.id }.toSet())
        assertTrue(r.selected.selectable)
        assertTrue(r.validationRows > 0 && r.testFrom > r.validationFrom)
        r.strategies.forEach { assertTrue(it.test.equityCurve.isNotEmpty()) }
        // a user override changes which strategy the bot trades
        settings.setStrategyOverride("SOL/USDT", "RSI_REVERSION")
        assertEquals(StrategyId.RSI_REVERSION, signals.strategyFor(r, settings.current()))
        settings.setStrategyOverride("SOL/USDT", null)
        assertEquals(r.selected, signals.strategyFor(r, settings.current()))
        val (_, _, reasons) = signals.preview(r, StrategyId.EMA_TREND)
        assertEquals(2, reasons.size)
    }

    /**
     * Like on a device, the worker runs on a background thread while the main looper stays free
     * (here: idled by the test thread, which is Robolectric's main thread).
     */
    @Test fun backgroundWorkerRunsSignalsOrdersAndSnapshot() {
        val app = ApplicationProvider.getApplicationContext<com.aicryptotrader.app.AiCryptoApp>()
        app.container.exchangeBaseUrlOverride = fake.baseUrl // never touch real exchanges in unit tests
        runBlocking { app.container.settingsRepository.setExchange(Exchange.GATE) }
        val worker = TestListenableWorkerBuilder<SignalWorker>(app).build()
        val job = kotlinx.coroutines.GlobalScope.async(kotlinx.coroutines.Dispatchers.IO) { worker.doWork() }
        val deadline = System.nanoTime() + 120_000_000_000L
        while (!job.isCompleted && System.nanoTime() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("worker finished", job.isCompleted)
        assertTrue(runBlocking { job.await() } is ListenableWorker.Result.Success)
        assertTrue(runBlocking { app.container.database.orderDao().lastSnapshotTime() } != null)
    }
}
