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
import com.aicryptotrader.app.domain.ml.Trainer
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
    /** Trains the real model on 2 years of real BTC/ETH/SOL 1h candles and reports its honest test-period results. */
    @Test fun realTraining() = runBlocking {
        assumeTrue(System.getenv("LIVE_EXCHANGES") == "1")
        val db = AppDatabase.build(ApplicationProvider.getApplicationContext<Context>(), inMemory = true)
        val http = HttpJson(MarketApiFactory.defaultClient())
        val providers = listOf(OkxProvider(http), BybitProvider(http), KucoinProvider(http), GateProvider(http), BinanceProvider(http))
        val report = StringBuilder()
        // BTC on every exchange (explicit choice), ETH/SOL in automatic mode.
        val runs = Exchange.entries.map { "BTC/USDT" to it } + listOf("ETH/USDT" to null, "SOL/USDT" to null)
        for ((symbol, choice) in runs) {
            val engine = LocalMarketEngine(db.engineCandleDao(), providers, { choice })
            val t0 = System.nanoTime()
            val (ex, candles) = try {
                engine.history(symbol, Timeframe.H1, 730)
            } catch (e: Exception) {
                report.append("FAIL $symbol ${choice ?: "auto"}: ${e.javaClass.simpleName} ${e.message?.take(120)}\n")
                continue
            }
            val r = Trainer.train(symbol, ex.displayName, "1h", candles, System.currentTimeMillis())
            val b = r.backtest
            report.append(
                "$symbol via ${ex.displayName}: ${candles.size} candles, train ${r.trainRows} / test ${r.testRows}, " +
                    "acc ${"%.1f".format(r.testAccuracyPct)}% vs baseline ${"%.1f".format(r.baselineAccuracyPct)}%, AUC ${"%.3f".format(r.testAuc)}, " +
                    "strategy ${"%.1f".format(b.strategyReturnPct)}% vs buy&hold ${"%.1f".format(b.buyHoldReturnPct)}%, trades ${b.trades}, " +
                    "win ${"%.0f".format(b.winRatePct)}%, maxDD ${"%.1f".format(b.maxDrawdownPct)}%, " +
                    "thresholds ${"%.3f".format(r.sellThreshold)}/${"%.3f".format(r.buyThreshold)}, ${(System.nanoTime() - t0) / 1_000_000} ms\n",
            )
            r.strategies.sortedByDescending { it.test.returnPct }.forEach { st ->
                report.append(
                    "      ${if (st.id == r.selected) "*" else " "} ${st.id.name.padEnd(20)} val ${"%7.1f".format(st.validation.returnPct)}% (S ${"%5.2f".format(st.validation.sharpe)})" +
                        "  test ${"%7.1f".format(st.test.returnPct)}% (S ${"%5.2f".format(st.test.sharpe)}, ${st.test.trades} tr, DD ${"%.1f".format(st.test.maxDrawdownPct)}%)\n",
                )
            }
            r.exit?.let { e ->
                report.append("      exit for ${r.selected}: TP ${e.takeProfitPct}% SL ${e.stopLossPct}% → test ${"%.1f".format(e.test.returnPct)}% vs ${"%.1f".format(e.testWithoutExits.returnPct)}% without\n")
            }
            if (choice == null || choice == Exchange.OKX) {
                // V1.3: entry confirmation + trailing take-profit vs. trading right on the signal
                for (confirm in listOf(0.0, 0.5, 1.0, 2.0)) {
                    val rc = Trainer.train(symbol, ex.displayName, "1h", candles, System.currentTimeMillis(), confirmPct = confirm)
                    val sel = rc.strategies.first { it.id == rc.selected }
                    val e = rc.exit
                    report.append(
                        "      confirm ${confirm}%: ${rc.selected} test ${"%.1f".format(sel.test.returnPct)}% (${sel.test.trades} tr)" +
                            (e?.let { " | exits TP ${it.takeProfitPct} SL ${it.stopLossPct} trail ${it.trailPct} → ${"%.1f".format(it.test.returnPct)}% vs immediate ${"%.1f".format(it.testImmediate?.returnPct ?: Double.NaN)}%" } ?: "") + "\n",
                    )
                }
            }
            assertTrue(candles.size > 9_000)
        }
        File("build").mkdirs()
        File("build/live-training.txt").writeText(report.toString())
        println(report)
        db.close()
    }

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
                val (_, book) = engine.orderBook("BTC/USDT", 20)
                check(book.bestBid!! < book.bestAsk!!) { "$ex crossed book" }
                check(book.bids.zipWithNext().all { (a, b) -> a.price > b.price } && book.asks.zipWithNext().all { (a, b) -> a.price < b.price }) { "$ex book order" }
                report.append("OK   $ex book: bid ${book.bestBid} / ask ${book.bestAsk}, spread ${"%.4f".format(book.spreadPct)}%, ${book.bids.size}+${book.asks.size} levels\n")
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
