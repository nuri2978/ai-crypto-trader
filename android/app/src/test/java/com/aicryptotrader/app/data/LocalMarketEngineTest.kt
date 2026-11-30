package com.aicryptotrader.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aicryptotrader.app.FakeBackend
import com.aicryptotrader.app.data.engine.LocalMarketEngine
import com.aicryptotrader.app.data.local.AppDatabase
import com.aicryptotrader.app.data.local.EngineCandleEntity
import com.aicryptotrader.app.data.remote.MarketApiFactory
import com.aicryptotrader.app.domain.model.AppError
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
    private lateinit var binance: FakeBackend
    private lateinit var db: AppDatabase
    private var urls = listOf<String>()
    private var deviceSkewMs = 0L
    private lateinit var engine: LocalMarketEngine

    @Before fun setUp() {
        binance = FakeBackend().start()
        db = AppDatabase.build(ApplicationProvider.getApplicationContext<Context>(), inMemory = true)
        urls = listOf(binance.baseUrl)
        engine = LocalMarketEngine(db.engineCandleDao(), MarketApiFactory.defaultClient(), { urls }, { System.currentTimeMillis() + deviceSkewMs })
    }

    @After fun tearDown() {
        db.close()
        binance.shutdown()
    }

    private fun assertClosedAndContiguous(c: List<com.aicryptotrader.app.domain.model.Candle>, tf: Timeframe) {
        val now = System.currentTimeMillis()
        val lastClosedOpen = now - now % tf.millis - tf.millis
        assertTrue("all closed", c.all { it.time + tf.millis <= now })
        assertTrue("contiguous", c.zipWithNext().all { (a, b) -> b.time - a.time == tf.millis })
        assertTrue("newest closed candle present", c.last().time >= lastClosedOpen - tf.millis)
    }

    @Test fun backfillsOnlyClosedCandlesForEveryTimeframe() = runBlocking {
        for (tf in Timeframe.entries) {
            val c = engine.candles("BTC/USDT", tf, 300)
            assertEquals(tf.code, 300, c.size)
            assertClosedAndContiguous(c, tf)
            assertTrue(binance.klineRequests().any { it.contains("symbol=BTCUSDT") && it.contains("interval=${tf.code}") })
        }
    }

    @Test fun formingCandleExcludedEvenWhenDeviceClockIsAhead() = runBlocking {
        deviceSkewMs = 10 * 60_000L // phone clock 10 min fast; Binance server time is authoritative
        val c = engine.candles("ETH/USDT", Timeframe.M1, 100)
        assertClosedAndContiguous(c, Timeframe.M1)
    }

    @Test fun incrementalSyncDoesNotRefetchOrDuplicate() = runBlocking {
        engine.candles("SOL/USDT", Timeframe.H4, 200)
        val before = binance.klineRequests().size
        val again = engine.candles("SOL/USDT", Timeframe.H4, 200)
        assertEquals("no new closed candle → no kline request", before, binance.klineRequests().size)
        assertEquals(200, again.size)
        assertEquals(again.map { it.time }.distinct().size, again.size)
    }

    @Test fun largerRequestExtendsHistory() = runBlocking {
        engine.candles("BTC/USDT", Timeframe.H1, 300)
        val c = engine.candles("BTC/USDT", Timeframe.H1, 500)
        assertEquals(500, c.size)
        assertClosedAndContiguous(c, Timeframe.H1)
    }

    @Test fun oldDataWithGapIsReplacedByFreshWindow() = runBlocking {
        val dao = db.engineCandleDao()
        val old = 1_600_000_000_000L
        dao.upsert((0 until 50).map { EngineCandleEntity("BTC/USDT", "1h", old + it * 3_600_000L, 1.0, 1.0, 1.0, 1.0, 1.0) })
        val c = engine.candles("BTC/USDT", Timeframe.H1, 100)
        assertEquals(100, c.size)
        assertFalse(c.any { it.time < 1_700_000_000_000L })
        assertClosedAndContiguous(c, Timeframe.H1)
    }

    @Test fun tickersUseRolling24hOfClosedMinuteCandles() = runBlocking {
        val (tickers, _) = engine.tickers(LocalMarketEngine.DEFAULT_SYMBOLS)
        assertEquals(LocalMarketEngine.DEFAULT_SYMBOLS, tickers.map { it.symbol })
        val btc = tickers[0]
        val rows = db.engineCandleDao().latest("BTC/USDT", "1m", 1440).map { it.toDomain() }
        assertEquals(1440, rows.size)
        assertEquals(rows.last().close, btc.lastPrice, 1e-9)
        assertEquals(rows.first().open, btc.open24h, 1e-9)
        assertEquals(rows.maxOf { it.high }, btc.high24h, 1e-9)
        assertEquals(rows.minOf { it.low }, btc.low24h, 1e-9)
        assertEquals((btc.lastPrice - btc.open24h) / btc.open24h * 100, btc.changePct24h, 1e-9)
        assertEquals(1440 * 12.5, btc.volume24h, 1e-6)
        assertFalse(btc.isStale)
    }

    @Test fun failsOverToNextHost() = runBlocking {
        urls = listOf("http://127.0.0.1:1/", binance.baseUrl)
        assertEquals(50, engine.candles("ETH/USDT", Timeframe.M15, 50).size)
    }

    @Test fun regionBlockIsReportedNotCrashed() = runBlocking {
        binance.binanceError = 451
        try {
            engine.candles("BTC/USDT", Timeframe.H1, 10)
            fail("expected error")
        } catch (e: Exception) {
            assertEquals(AppError.Http(451), MarketRepository.mapError(e))
        }
    }
}
