package com.aicryptotrader.app.domain

import com.aicryptotrader.app.data.engine.BookLevel
import com.aicryptotrader.app.domain.indicators.IndicatorSet
import com.aicryptotrader.app.domain.model.Candle
import com.aicryptotrader.app.domain.strategy.Strategies
import com.aicryptotrader.app.domain.strategy.StrategyContext
import com.aicryptotrader.app.domain.strategy.StrategyId
import com.aicryptotrader.app.domain.trading.Fills
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class StrategyAndFillTest {
    private val f = Strategies.FEE
    private fun c(o: Double, h: Double, l: Double, cl: Double, t: Long = 0) = Candle(t, o, h, l, cl, 1.0)

    @Test fun takeProfitExitsAtExactNetPercent() {
        val candles = listOf(c(100.0, 100.0, 100.0, 100.0), c(100.0, 100.0, 100.0, 100.0), c(100.0, 106.0, 99.5, 101.0), c(101.0, 101.0, 101.0, 101.0))
        val pos = intArrayOf(1, 1, 1, 1)
        val m = Strategies.evaluate(StrategyId.EMA_CROSS, candles, pos, 1, 4, takeProfitPct = 5.0)
        assertEquals(5.0, m.returnPct, 1e-9) // entry at close 100, TP leaves exactly 5 % after both fees
        assertEquals(1, m.trades)
        assertEquals(100.0, m.winRatePct, 1e-9)
    }

    @Test fun stopIsAssumedFirstWhenBothAreTouched() {
        val candles = listOf(c(100.0, 100.0, 100.0, 100.0), c(100.0, 100.0, 100.0, 100.0), c(100.0, 110.0, 90.0, 100.0), c(100.0, 100.0, 100.0, 100.0))
        val m = Strategies.evaluate(StrategyId.EMA_CROSS, candles, intArrayOf(1, 1, 1, 1), 1, 4, takeProfitPct = 5.0, stopLossPct = 3.0)
        assertEquals(-3.0, m.returnPct, 1e-9)
    }

    @Test fun gapThroughStopFillsAtOpen() {
        val candles = listOf(c(100.0, 100.0, 100.0, 100.0), c(100.0, 100.0, 100.0, 100.0), c(90.0, 91.0, 89.0, 90.0), c(90.0, 90.0, 90.0, 90.0))
        val m = Strategies.evaluate(StrategyId.EMA_CROSS, candles, intArrayOf(1, 1, 1, 1), 1, 4, stopLossPct = 3.0)
        assertEquals(((1 - f) * 0.9 * (1 - f) - 1) * 100, m.returnPct, 1e-9)
    }

    @Test fun noReentryUntilStrategyTurnsFlatAfterForcedExit() {
        // each bar opens at the previous close and rises 6 %
        val up = (0 until 8).map { i -> val p = 100.0 * (1 + 0.06 * i); val o = if (i == 0) p else 100.0 * (1 + 0.06 * (i - 1)); c(o, p * 1.01, o * 0.995, p) }
        val m = Strategies.evaluate(StrategyId.EMA_CROSS, up, IntArray(8) { 1 }, 1, 8, takeProfitPct = 5.0)
        assertEquals("one TP exit, then waits for a new entry signal", 1, m.trades)
        assertEquals(5.0, m.returnPct, 1e-9)
    }

    @Test fun trailingTakeProfitRidesTheRiseAndSellsOnTheTurnDown() {
        val flat = c(100.0, 100.0, 100.0, 100.0)
        val candles = listOf(
            flat, flat,
            c(100.0, 106.0, 100.0, 105.5), // target (≈ +5.2 % gross) reached, close above the trail stop
            c(105.5, 112.0, 105.0, 111.0), // keeps rising → peak 112
            c(111.0, 111.5, 108.0, 109.0), // 2 % below 112 = 109.76 → sold there
            c(109.0, 109.0, 109.0, 109.0),
        )
        val pos = IntArray(candles.size) { 1 }
        val fixed = Strategies.evaluate(StrategyId.EMA_CROSS, candles, pos, 1, candles.size, takeProfitPct = 5.0)
        val trail = Strategies.evaluate(StrategyId.EMA_CROSS, candles, pos, 1, candles.size, takeProfitPct = 5.0, trailPct = 2.0)
        assertEquals(5.0, fixed.returnPct, 1e-9)
        assertEquals(1, trail.trades)
        assertEquals(((1 - f) * (112.0 * 0.98 / 100.0) * (1 - f) - 1) * 100, trail.returnPct, 1e-9)
        assertTrue(trail.returnPct > fixed.returnPct)
    }

    @Test fun trailingStopGapFillsAtOpen() {
        val flat = c(100.0, 100.0, 100.0, 100.0)
        val candles = listOf(flat, flat, c(100.0, 110.0, 100.0, 109.0), c(100.0, 101.0, 99.0, 100.0), flat)
        val m = Strategies.evaluate(StrategyId.EMA_CROSS, candles, IntArray(5) { 1 }, 1, 5, takeProfitPct = 5.0, trailPct = 2.0)
        assertEquals(((1 - f) * 1.0 * (1 - f) - 1) * 100, m.returnPct, 1e-9) // gap down: out at the open (100)
    }

    @Test fun entryConfirmationBuysOnlyAfterTheTurnUpFromTheLow() {
        val candles = listOf(
            c(100.0, 100.0, 100.0, 100.0),
            c(100.0, 100.0, 100.0, 100.0), // signal bar (close 100): waiting starts
            c(100.0, 100.0, 95.0, 95.5),   // falling knife: no buy (95 × 1.01 = 95.95)
            c(96.0, 96.5, 94.0, 94.5),     // new low 94
            c(94.5, 95.5, 94.5, 95.2),     // 94 × 1.01 = 94.94 → buy at 95.2
            c(95.2, 99.0, 95.0, 99.0),
            c(99.0, 99.0, 99.0, 99.0),
        )
        val pos = IntArray(candles.size).also { for (i in 1 until it.size) it[i] = 1 }
        val now = Strategies.evaluate(StrategyId.EMA_CROSS, candles, pos, 1, candles.size)
        val confirmed = Strategies.evaluate(StrategyId.EMA_CROSS, candles, pos, 1, candles.size, confirmPct = 1.0)
        assertEquals(((1 - f) * 0.99 * (1 - f) - 1) * 100, now.returnPct, 1e-9)
        assertEquals(((1 - f) * (99.0 / 95.2) * (1 - f) - 1) * 100, confirmed.returnPct, 1e-9)
        assertEquals(1, confirmed.trades)
    }

    @Test fun entryConfirmationIsDroppedWhenTheStrategyLeaves() {
        val candles = listOf(100.0, 100.0, 98.0, 97.0, 99.0, 99.0).map { c(it, it, it, it) }
        // signal on bar 1 only, never confirmed while LONG → no trade
        val m = Strategies.evaluate(StrategyId.EMA_CROSS, candles, intArrayOf(0, 1, 1, 0, 0, 0), 1, 6, confirmPct = 1.0)
        assertEquals(0, m.trades)
        assertEquals(0.0, m.returnPct, 1e-12)
    }

    @Test fun buyAndHoldAndFlatBaseline() {
        val candles = listOf(100.0, 100.0, 110.0, 121.0).map { c(it, it, it, it) }
        val bh = Strategies.evaluate(StrategyId.BUY_HOLD, candles, IntArray(4), 1, 4)
        assertEquals(((1 - f) * 1.21 * (1 - f) - 1) * 100, bh.returnPct, 1e-9)
        val flat = Strategies.evaluate(StrategyId.EMA_CROSS, candles, IntArray(4), 1, 4)
        assertEquals(0.0, flat.returnPct, 1e-12)
        assertEquals(0, flat.trades)
    }

    @Test fun ruleStrategiesFollowTheirIndicators() {
        val candles = (0 until 400).map { i -> val p = 100 + 10 * sin(i / 15.0) + i * 0.02; c(p, p + 0.3, p - 0.3, p, i * 3_600_000L) }
        val ctx = StrategyContext.of(candles, null, 0.6, 0.4)
        val ind = IndicatorSet.from(candles.map { it.close })
        val ema = Strategies.positions(StrategyId.EMA_CROSS, ctx)
        for (i in 60 until 400) assertEquals(if (ind.ema20[i]!! > ind.ema50[i]!!) 1 else 0, ema[i])
        val rsi = Strategies.positions(StrategyId.RSI_REVERSION, ctx)
        for (i in 1 until 400) {
            val r = ind.rsi14[i] ?: continue
            if (rsi[i - 1] == 0 && rsi[i] == 1) assertTrue(r < 30)
            if (rsi[i - 1] == 1 && rsi[i] == 0) assertTrue(r > 55)
        }
        val trend = Strategies.positions(StrategyId.TREND, ctx)
        assertEquals(0, trend[150]) // EMA 200 undefined → flat
        assertTrue(Strategies.explain(StrategyId.EMA_TREND, ctx).size == 2)
        assertTrue(Strategies.explain(StrategyId.ML, ctx).isEmpty()) // no model
    }

    @Test fun marketFillsWalkTheBook() {
        val asks = listOf(BookLevel(100.0, 1.0), BookLevel(101.0, 2.0))
        val buy = Fills.buy(asks, 302.0)!!
        assertEquals(3.0, buy.quantity, 1e-9) // 100 + 2 × 101
        assertEquals(302.0 / 3.0, buy.avgPrice, 1e-9)
        assertTrue(buy.complete)
        assertEquals((302.0 / 3 / 100 - 1) * 100, buy.slippagePct, 1e-9)

        val thin = Fills.buy(asks, 1_000.0)!!
        assertFalse(thin.complete)

        val bids = listOf(BookLevel(99.0, 1.0), BookLevel(98.0, 1.0))
        val sell = Fills.sell(bids, 1.5)!!
        assertEquals((99.0 + 0.5 * 98.0) / 1.5, sell.avgPrice, 1e-9)
        assertTrue(sell.slippagePct > 0)
    }
}
