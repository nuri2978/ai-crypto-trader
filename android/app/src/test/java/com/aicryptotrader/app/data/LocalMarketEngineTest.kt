package com.aicryptotrader.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aicryptotrader.app.FakeBackend
import com.aicryptotrader.app.data.engine.BinanceProvider
import com.aicryptotrader.app.data.engine.BybitProvider
import com.aicryptotrader.app.data.engine.Exchange
import com.aicryptotrader.app.data.engine.GateProvider
import com.aicryptotrader.app.data.engine.HttpJson
import com.aicryptotrader.app.data.engine.KucoinProvider
import com.aicryptotrader.app.data.engine.LocalMarketEngine
import com.aicryptotrader.app.data.engine.OkxProvider
import com.aicryptotrader.app.data.local.AppDatabase
import com.aicryptotrader.app.data.local.EngineCandleEntity
import com.aicryptotrader.app.data.remote.MarketApiFactory
import com.aicryptotrader.app.domain.model.AppError
import com.aicryptotrader.app.domain.model.Candle
import com.aicryptotrader.app.domain.model.Timeframe
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalMarketEngineTest {
    private lateinit var fake: FakeBackend
    private lateinit var db: AppDatabase
    private var deviceSkewMs = 0L
    private var choice: Exchange? = null
    private lateinit var engine: LocalMarketEngine

    @Before fun setUp() {
        fake = FakeBackend().start()
        db = AppDatabase.build(ApplicationProvider.getApplicationContext<Context>(), inMemory = true)
        val http = HttpJson(MarketApiFactory.defaultClient())
        val base = { fake.baseUrl }
        val providers = listOf(
            OkxProvider(http, base), BybitProvider(http, base), KucoinProvider(http, base),
            GateProvider(http, base), BinanceProvider(http, base),
        )
        engine = LocalMarketEngine(db.engineCandleDao(), providers, { choice }, { System.currentTimeMillis() + deviceSkewMs })
    }

    @After fun tearDown() {
        db.close()
        fake.shutdown()
    }

    private fun assertClosedContiguousAndCorrect(c: List<Candle>, tf: Timeframe, what: String) {
        val now = System.currentTimeMillis()
        val lastClosedOpen = now - now % tf.millis - tf.millis
        assertTrue("$what all closed", c.all { it.time + tf.millis <= now })
        assertTrue("$what contiguous", c.zipWithNext().all { (a, b) -> b.time - a.time == tf.millis })
        assertTrue("$what newest closed candle present", c.last().time >= lastClosedOpen - tf.millis)
        // Field mapping (o/h/l/c/v order differs per exchange) must reproduce the source exactly.
        for (k in listOf(0, c.size / 2, c.size - 1)) {
            val e = fake.row("BTC", c[k].time, tf.millis, c[k].time + tf.millis)
            assertEquals("$what open", e.o, c[k].open, 1e-6)
            assertEquals("$what high", e.h, c[k].high, 1e-6)
            assertEquals("$what low", e.l, c[k].low, 1e-6)
            assertEquals("$what close", e.c, c[k].close, 1e-6)
            assertEquals("$what volume", e.v, c[k].volume, 1e-9)
        }
    }

    @Test fun everyExchangeEveryTimeframeOnlyClosedAndCorrectlyMapped() = runBlocking {
        for (ex in Exchange.entries) {
            choice = ex
            for (tf in Timeframe.entries) {
                val c = engine.candles("BTC/USDT", tf, 300)
                assertEquals("${ex.name} ${tf.code}", 300, c.size)
                assertClosedContiguousAndCorrect(c, tf, "${ex.name} ${tf.code}")
            }
            assertEquals(ex, engine.active.value)
        }
    }

    @Test fun formingCandleExcludedEvenWhenDeviceClockIsAhead() = runBlocking {
        deviceSkewMs = 10 * 60_000L // phone clock 10 min fast; the exchange's Date header is authoritative
        for (ex in Exchange.entries) {
            choice = ex
            val c = engine.candles("BTC/USDT", Timeframe.M1, 100)
            assertTrue(ex.name, c.all { it.time + 60_000L <= System.currentTimeMillis() })
        }
    }

    @Test fun incrementalSyncDoesNotRefetchOrDuplicate() = runBlocking {
        choice = Exchange.BYBIT
        engine.candles("SOL/USDT", Timeframe.H4, 200)
        val before = fake.klineRequests().size
        val again = engine.candles("SOL/USDT", Timeframe.H4, 200)
        assertEquals("no new closed candle → no kline request", before, fake.klineRequests().size)
        assertEquals(200, again.size)
        assertEquals(again.map { it.time }.distinct().size, again.size)
    }

    @Test fun largerRequestExtendsHistory() = runBlocking {
        choice = Exchange.OKX
        engine.candles("BTC/USDT", Timeframe.H1, 300)
        val c = engine.candles("BTC/USDT", Timeframe.H1, 500)
        assertEquals(500, c.size)
        assertClosedContiguousAndCorrect(c, Timeframe.H1, "OKX 1h 500")
    }

    @Test fun oldDataWithGapIsReplacedByFreshWindow() = runBlocking {
        choice = Exchange.KUCOIN
        val old = 1_600_000_000_000L
        db.engineCandleDao().upsert((0 until 50).map { EngineCandleEntity("KUCOIN", "BTC/USDT", "1h", old + it * 3_600_000L, 1.0, 1.0, 1.0, 1.0, 1.0) })
        val c = engine.candles("BTC/USDT", Timeframe.H1, 100)
        assertEquals(100, c.size)
        assertFalse(c.any { it.time < 1_700_000_000_000L })
    }

    @Test fun tickersUseRolling24hOfClosedMinuteCandles() = runBlocking {
        choice = Exchange.GATE
        val (tickers, _) = engine.tickers(LocalMarketEngine.DEFAULT_SYMBOLS)
        assertEquals(LocalMarketEngine.DEFAULT_SYMBOLS, tickers.map { it.symbol })
        val btc = tickers[0]
        val rows = db.engineCandleDao().latest("GATE", "BTC/USDT", "1m", 1440).map { it.toDomain() }
        assertEquals(1440, rows.size)
        assertEquals(rows.last().close, btc.lastPrice, 1e-9)
        assertEquals(rows.first().open, btc.open24h, 1e-9)
        assertEquals(rows.maxOf { it.high }, btc.high24h, 1e-9)
        assertEquals(rows.minOf { it.low }, btc.low24h, 1e-9)
        assertEquals((btc.lastPrice - btc.open24h) / btc.open24h * 100, btc.changePct24h, 1e-9)
        assertEquals(1440 * 12.5, btc.volume24h, 1e-6)
        assertFalse(btc.isStale)
    }

    @Test fun automaticModeFailsOverToNextExchangeAndKeepsSeriesSeparate() = runBlocking {
        choice = null
        fake.blocked["/api/v5"] = 403 // OKX refuses this network
        val c = engine.candles("ETH/USDT", Timeframe.M15, 50)
        assertEquals(50, c.size)
        assertEquals(Exchange.BYBIT, engine.active.value)
        assertEquals(0, db.engineCandleDao().count("OKX", "ETH/USDT", "15m"))
        assertEquals(50, db.engineCandleDao().count("BYBIT", "ETH/USDT", "15m"))
        fake.blocked["/v5/market"] = 451 // Bybit too → KuCoin
        engine.tickers(LocalMarketEngine.DEFAULT_SYMBOLS)
        assertEquals(Exchange.KUCOIN, engine.active.value)
        assertEquals(Exchange.KUCOIN, engine.ping())
    }

    @Test fun allExchangesBlockedIsReportedNotCrashed() = runBlocking {
        choice = null
        listOf("/api/v5", "/v5/market", "/api/v1/market", "/api/v4", "/api/v3").forEach { fake.blocked[it] = 451 }
        try {
            engine.candles("BTC/USDT", Timeframe.H1, 10)
            fail("expected error")
        } catch (e: Exception) {
            assertEquals(AppError.Http(451), MarketRepository.mapError(e))
        }
    }
}
