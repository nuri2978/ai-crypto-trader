package com.aicryptotrader.app.data

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aicryptotrader.app.FakeBackend
import com.aicryptotrader.app.data.local.AppDatabase
import com.aicryptotrader.app.data.remote.MarketApiFactory
import com.aicryptotrader.app.data.settings.DataSourceMode
import com.aicryptotrader.app.data.settings.SettingsRepository
import com.aicryptotrader.app.data.engine.BinanceProvider
import com.aicryptotrader.app.data.engine.BybitProvider
import com.aicryptotrader.app.data.engine.GateProvider
import com.aicryptotrader.app.data.engine.HttpJson
import com.aicryptotrader.app.data.engine.KucoinProvider
import com.aicryptotrader.app.data.engine.LocalMarketEngine
import com.aicryptotrader.app.data.engine.OkxProvider
import com.aicryptotrader.app.domain.model.AppError
import com.aicryptotrader.app.domain.model.ConnectionState
import com.aicryptotrader.app.domain.model.Timeframe
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class MarketRepositoryTest {
    private lateinit var backend: FakeBackend
    private lateinit var db: AppDatabase
    private lateinit var settings: SettingsRepository
    private lateinit var repo: MarketRepository
    private lateinit var engine: LocalMarketEngine

    @Before fun setUp() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        backend = FakeBackend().start()
        db = AppDatabase.build(ctx, inMemory = true)
        val file = File(ctx.filesDir, "repo_test_${System.nanoTime()}.preferences_pb")
        settings = SettingsRepository(PreferenceDataStoreFactory.create { file })
        settings.setBackend(backend.host, backend.port)
        settings.setSource(DataSourceMode.REMOTE)
        val http = HttpJson(MarketApiFactory.defaultClient())
        val base = { backend.baseUrl }
        engine = LocalMarketEngine(
            db.engineCandleDao(),
            listOf(OkxProvider(http, base), BybitProvider(http, base), KucoinProvider(http, base), GateProvider(http, base), BinanceProvider(http, base)),
            { settings.current().exchange },
        )
        repo = MarketRepository(settings, MarketApiFactory(), db, engine)
    }

    @After fun tearDown() {
        db.close()
        backend.shutdown()
    }

    @Test fun loadsTickersAndCandlesForAllTimeframes() = runBlocking {
        val r = repo.loadTickers()
        assertNull(r.error)
        assertEquals(listOf("BTC/USDT", "ETH/USDT", "SOL/USDT"), r.data!!.tickers.map { it.symbol })
        assertTrue(repo.connection.value is ConnectionState.Connected)
        for (tf in Timeframe.entries) {
            val c = repo.loadCandles("BTC/USDT", tf, 120)
            assertNull(c.error)
            assertEquals(120, c.data!!.candles.size)
            assertEquals(tf, c.data!!.timeframe)
            assertTrue(backend.requests.any { it.contains("timeframe=${tf.code}") })
        }
    }

    @Test fun disconnectFallsBackToCacheThenReconnects() = runBlocking {
        repo.loadTickers()
        repo.loadCandles("ETH/USDT", Timeframe.M15, 50)

        backend.online = false
        val t = repo.loadTickers()
        assertNotNull(t.error)
        assertTrue(t.data!!.fromCache)
        assertEquals(3, t.data!!.tickers.size)
        val c = repo.loadCandles("ETH/USDT", Timeframe.M15, 50)
        assertTrue(c.data!!.fromCache)
        assertEquals(50, c.data!!.candles.size)
        assertTrue(repo.connection.value is ConnectionState.Disconnected)

        backend.online = true
        val again = repo.loadTickers()
        assertNull(again.error)
        assertFalse(again.data!!.fromCache)
        assertTrue(repo.connection.value is ConnectionState.Connected)
    }

    @Test fun unreachableWithoutCacheDoesNotCrash() = runBlocking {
        backend.shutdown()
        val r = repo.loadTickers()
        assertNull(r.data)
        assertEquals(AppError.Unreachable, r.error)
    }

    @Test fun localModeUsesOnDeviceEngineAndFallsBackToCache() = runBlocking {
        settings.setSource(DataSourceMode.LOCAL)
        val t = repo.loadTickers()
        assertNull(t.error)
        assertEquals(3, t.data!!.tickers.size)
        assertTrue(backend.requests.none { it.startsWith("/api/v1/tickers") })
        val c = repo.loadCandles("BTC/USDT", Timeframe.M5, 120)
        assertEquals(120, c.data!!.candles.size)
        assertTrue(repo.testExchange().isSuccess)

        backend.online = false
        val offline = repo.loadTickers()
        assertNotNull(offline.error)
        assertTrue(offline.data!!.fromCache)
        assertTrue(repo.connection.value is ConnectionState.Disconnected)
        backend.online = true
        assertNull(repo.loadTickers().error)
        assertTrue(repo.connection.value is ConnectionState.Connected)
    }

    @Test fun connectionTestReportsHealth() = runBlocking {
        val ok = repo.testConnection("http://${backend.host}:${backend.port}/")
        assertTrue(ok.isSuccess)
        assertEquals("binance", ok.getOrThrow().exchange)
        val bad = repo.testConnection("http://127.0.0.1:1/")
        assertTrue(bad.isFailure)
    }
}
