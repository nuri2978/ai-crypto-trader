package com.aicryptotrader.app.domain

import com.aicryptotrader.app.domain.ml.Features
import com.aicryptotrader.app.domain.ml.Labels
import com.aicryptotrader.app.domain.ml.LogisticModel
import com.aicryptotrader.app.domain.ml.Signal
import com.aicryptotrader.app.domain.ml.Trainer
import com.aicryptotrader.app.domain.model.Candle
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin
import kotlin.random.Random

class SignalModelTest {
    private fun series(n: Int, seed: Int = 1): List<Candle> {
        val rnd = Random(seed)
        var p = 100.0
        return (0 until n).map { i ->
            val o = p
            p *= 1 + 0.004 * sin(i / 9.0) + 0.002 * sin(i / 31.0) + rnd.nextDouble(-0.002, 0.002)
            Candle(i * 3_600_000L, o, maxOf(o, p) * 1.001, minOf(o, p) * 0.999, p, 10 + rnd.nextDouble(0.0, 5.0))
        }
    }

    @Test fun featuresHaveNoLookAhead() {
        val c = series(600)
        val short = Features.build(c.subList(0, 400))
        val long = Features.build(c)
        for (i in Features.WARMUP until 400) assertArrayEquals(short[i]!!, long[i]!!, 1e-12)
        assertNull(long[Features.WARMUP - 1])
        assertEquals(Features.NAMES.size, long[300]!!.size)
    }

    @Test fun labelsLookExactlyHorizonAhead() {
        val c = listOf(100.0, 100.0, 101.0, 99.0, 100.0).mapIndexed { i, p -> Candle(i.toLong(), p, p, p, p, 1.0) }
        val y = Labels.build(c, horizon = 2, minMovePct = 0.5)
        assertEquals(listOf(1, 0, 0, null, null), y)
    }

    @Test fun logisticRegressionLearnsSeparableData() {
        val rnd = Random(7)
        val x = (0 until 2000).map { doubleArrayOf(rnd.nextDouble(-1.0, 1.0) * 50 + 3, rnd.nextDouble(-1.0, 1.0)) }
        val y = x.map { if ((it[0] - 3) / 50 + 0.5 * it[1] > 0) 1 else 0 }
        val m = LogisticModel.train(x, y)
        val acc = x.indices.count { (m.predict(x[it]) >= 0.5) == (y[it] == 1) } / x.size.toDouble()
        assertTrue("accuracy $acc", acc > 0.95)
    }

    @Test fun aucBasics() {
        assertEquals(1.0, Trainer.auc(listOf(0.1, 0.2, 0.8, 0.9), listOf(0, 0, 1, 1)), 1e-12)
        assertEquals(0.0, Trainer.auc(listOf(0.9, 0.8, 0.2, 0.1), listOf(0, 0, 1, 1)), 1e-12)
        assertEquals(0.5, Trainer.auc(listOf(0.5, 0.5, 0.5, 0.5), listOf(0, 1, 0, 1)), 1e-12)
    }

    @Test fun backtestAppliesFeesAndTracksPosition() {
        val prices = listOf(100.0, 110.0, 121.0, 121.0)
        val c = prices.mapIndexed { i, p -> Candle(i.toLong(), p, p, p, p, 1.0) }
        // buy at 100, hold through 121, sell at bar 3
        val r = Trainer.backtest(c, listOf(0.9, 0.5, 0.5, 0.1), buyTh = 0.8, sellTh = 0.2)
        assertEquals((1.21 * 0.999 * 0.999 - 1) * 100, r.strategyReturnPct, 1e-9)
        assertEquals((1.21 * 0.999 * 0.999 - 1) * 100, r.buyHoldReturnPct, 1e-9)
        assertEquals(1, r.trades)
        assertEquals(100.0, r.winRatePct, 1e-9)
        // never in the market → 0 % return, no trades
        val flat = Trainer.backtest(c, listOf(0.5, 0.5, 0.5, 0.5), 0.8, 0.2)
        assertEquals(0.0, flat.strategyReturnPct, 1e-12)
        assertEquals(0, flat.trades)
    }

    @Test fun trainerProducesConsistentChronologicalReport() {
        val c = series(3000)
        val r = Trainer.train("BTC/USDT", "TEST", "1h", c, now = 42L)
        assertTrue(r.trainRows > 0 && r.testRows > 0)
        assertTrue("test is the most recent ~20 %", r.testRows in 500..600)
        assertTrue(r.sellThreshold < r.buyThreshold)
        assertTrue(r.testAuc in 0.0..1.0)
        assertTrue(r.testAccuracyPct in 0.0..100.0)
        // this synthetic market is partly predictable (smooth cycles) → the model must beat chance
        assertTrue("auc ${r.testAuc}", r.testAuc > 0.55)
        assertEquals(8, r.strategies.size)
        assertTrue(r.selected.selectable)
        assertTrue(r.testFrom > r.validationFrom)
        assertEquals(Signal.BUY, Trainer.signalFor(r.buyThreshold, r))
        assertEquals(Signal.SELL, Trainer.signalFor(r.sellThreshold, r))
        assertEquals(Signal.HOLD, Trainer.signalFor((r.buyThreshold + r.sellThreshold) / 2, r))
    }

    @Test(expected = IllegalArgumentException::class)
    fun trainerRejectsTooLittleHistory() {
        Trainer.train("BTC/USDT", "TEST", "1h", series(300), 0)
    }
}
