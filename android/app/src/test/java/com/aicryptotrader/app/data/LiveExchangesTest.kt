package com.aicryptotrader.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aicryptotrader.app.data.engine.BinanceProvider
import com.aicryptotrader.app.data.engine.BybitProvider
import com.aicryptotrader.app.data.engine.Exchange
import com.aicryptotrader.app.data.engine.GateProvider
import com.aicryptotrader.app.data.engine.HttpJson
import com.aicryptotrader.app.data.engine.KucoinProvider
import com.aicryptotrader.app.data.engine.LocalMarketEngine
import com.aicryptotrader.app.data.engine.OkxProvider
import com.aicryptotrader.app.data.local.AppDatabase
import com.aicryptotrader.app.data.remote.MarketApiFactory
import com.aicryptotrader.app.domain.model.Timeframe
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * Talks to the REAL exchanges (no key). Runs only with LIVE_EXCHANGES=1 (CI step that may
 * fail when an exchange blocks the runner's region). Writes a report to build/live-exchanges.txt.
 */
@RunWith(AndroidJUnit4::class)
class LiveExchangesTest {
    @Test fun realPublicApis() = runBlocking {
        assumeTrue(System.getenv("LIVE_EXCHANGES") == "1")
        val db = AppDatabase.build(ApplicationProvider.getApplicationContext<Context>(), inMemory = true)
        val http = HttpJson(MarketApiFactory.defaultClient())
        val providers = listOf(OkxProvider(http), BybitProvider(http), KucoinProvider(http), GateProvider(http), BinanceProvider(http))
        val report = StringBuilder()
        val closes = mutableMapOf<Exchange, Double>()
        for (ex in Exchange.entries) {
            val engine = LocalMarketEngine(db.engineCandleDao(), providers, { ex })
            try {
                for (tf in listOf(Timeframe.M1, Timeframe.H1, Timeframe.D1)) {
                    val c = engine.candles("BTC/USDT", tf, 120)
                    val now = System.currentTimeMillis()
                    check(c.size == 120) { "$ex ${tf.code}: ${c.size} candles" }
                    check(c.all { it.time + tf.millis <= now }) { "$ex ${tf.code}: forming candle stored" }
                    check(c.zipWithNext().all { (a, b) -> b.time - a.time == tf.millis }) { "$ex ${tf.code}: gaps" }
                    check(c.all { it.high >= maxOf(it.open, it.close) && it.low <= minOf(it.open, it.close) && it.volume > 0 }) { "$ex ${tf.code}: OHLC order" }
                    if (tf == Timeframe.H1) closes[ex] = c.last().close
                    report.append("OK   $ex ${tf.code}: last=${c.last()}\n")
                }
                val (t, _) = engine.tickers(LocalMarketEngine.DEFAULT_SYMBOLS)
                report.append("OK   $ex tickers: " + t.joinToString { "${it.symbol}=${it.lastPrice} (${"%.2f".format(it.changePct24h)}%)" } + "\n")
            } catch (e: Throwable) {
                report.append("FAIL $ex: ${e.javaClass.simpleName}: ${e.message?.take(200)}\n")
            }
        }
        val median = closes.values.sorted().let { if (it.isEmpty()) 0.0 else it[it.size / 2] }
        closes.forEach { (ex, c) -> report.append("     $ex BTC 1h close $c (${"%.3f".format((c - median) / median * 100)}% vs median)\n") }
        File("build").mkdirs()
        File("build/live-exchanges.txt").writeText(report.toString())
        println(report)
        db.close()
        assertTrue("no exchange reachable from this runner:\n$report", closes.isNotEmpty())
        closes.values.forEach { assertTrue("prices disagree:\n$report", abs(it - median) / median < 0.02) }
    }
}
