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

@RunWith(AndroidJUnit4::class)
class PortfolioAndSignalsTest {
    private lateinit var db: AppDatabase
    private lateinit var portfolio: PortfolioRepository
    private lateinit var fake: FakeBackend
    private lateinit var settings: SettingsRepository
    private lateinit var signals: SignalRepository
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
        signals = SignalRepository(db, engine, settings, portfolio, object : SignalNotifier {
            override fun notify(event: SignalEvent, silent: Boolean) { notified += event to silent }
        })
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

    @Test fun notifiesOnlyOnNewOpportunityAndRespectsMuteAndAutoTrade() = runBlocking {
        signals.train("ETH/USDT")
        settings.setAutoTrade(true, 50)

        forceThresholds("ETH/USDT", buy = 0.0, sell = -1.0) // always BUY
        val first = signals.checkAll()
        assertEquals(listOf(Signal.BUY), first.map { it.signal })
        assertEquals(1, notified.size)
        assertEquals(false, notified[0].second)
        val auto = first[0].autoTrade as PortfolioRepository.OrderResult.Filled
        assertEquals(5_000.0, auto.trade.quantity * auto.trade.price + auto.trade.fee, 1e-6)

        // same closed candle again → no duplicate notification
        assertTrue(signals.checkAll().isEmpty())
        assertEquals(1, notified.size)

        // pretend the previous evaluation was on an older candle, now SELL
        val st = db.signalDao().state("ETH/USDT")!!
        db.signalDao().saveState(st.copy(candleTime = st.candleTime - 3_600_000L))
        forceThresholds("ETH/USDT", buy = 2.0, sell = 1.0) // always SELL
        settings.setNotifyMode(NotifyMode.SILENT)
        val sell = signals.checkAll()
        assertEquals(listOf(Signal.SELL), sell.map { it.signal })
        assertEquals(true, notified.last().second) // silent channel
        assertNull(portfolio.position("ETH/USDT")) // auto-sold

        // muted (snoozed): event recorded, no notification
        db.signalDao().saveState(db.signalDao().state("ETH/USDT")!!.let { it.copy(candleTime = it.candleTime - 3_600_000L, signal = "HOLD") })
        settings.setSnoozeUntil(System.currentTimeMillis() + 3_600_000L)
        val before = notified.size
        assertEquals(1, signals.checkAll().size)
        assertEquals(before, notified.size)

        // notifications OFF
        settings.setSnoozeUntil(0L)
        settings.setNotifyMode(NotifyMode.OFF)
        db.signalDao().saveState(db.signalDao().state("ETH/USDT")!!.let { it.copy(candleTime = it.candleTime - 3_600_000L, signal = "HOLD") })
        assertEquals(1, signals.checkAll().size)
        assertEquals(before, notified.size)
        assertEquals(4, signals.events().first().size)
    }

    @Test fun backgroundWorkerRuns() = runBlocking {
        val worker = TestListenableWorkerBuilder<SignalWorker>(ApplicationProvider.getApplicationContext<Context>()).build()
        assertTrue(worker.doWork() is ListenableWorker.Result.Success)
    }
}
