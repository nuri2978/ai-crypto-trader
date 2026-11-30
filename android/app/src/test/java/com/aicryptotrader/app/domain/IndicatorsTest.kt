package com.aicryptotrader.app.domain

import com.aicryptotrader.app.domain.indicators.IndicatorSet
import com.aicryptotrader.app.domain.indicators.Indicators
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class IndicatorsTest {

    /**
     * StockCharts' published Wilder RSI(14) example. Their spreadsheet rounds the
     * intermediate average gain/loss, so exact Wilder values differ by up to ~0.07.
     */
    private val rsiCloses = listOf(
        44.34, 44.09, 44.15, 43.61, 44.33, 44.83, 45.10, 45.42, 45.84, 46.08, 45.89, 46.03, 45.61, 46.28,
        46.28, 46.00, 46.03, 46.41, 46.22, 45.64, 46.21, 46.25, 45.71, 46.45, 45.78, 45.35, 44.03, 44.18,
        44.22, 44.57, 43.42, 42.66, 43.13,
    )
    private val rsiExpected = listOf(
        70.53, 66.32, 66.55, 69.41, 66.36, 57.97, 62.93, 63.26, 56.06, 62.38, 54.71, 50.42, 39.99, 41.46,
        41.87, 45.46, 37.30, 33.08, 37.77,
    )

    /** Deterministic series; reference values computed independently with pandas. */
    private val closes = (0 until 260).map { 100 + 10 * sin(it / 7.0) + it * 0.3 }

    @Test fun rsiMatchesWilderReference() {
        val rsi = Indicators.rsi(rsiCloses, 14)
        (0 until 14).forEach { assertNull(rsi[it]) }
        rsiExpected.forEachIndexed { i, exp -> assertEquals("RSI at ${i + 14}", exp, rsi[i + 14]!!, 0.1) }
    }

    @Test fun rsiBoundsAndFlatSeries() {
        assertEquals(100.0, Indicators.rsi((1..30).map { it.toDouble() }).last()!!, 1e-9)
        assertEquals(0.0, Indicators.rsi((30 downTo 1).map { it.toDouble() }).last()!!, 1e-9)
        assertEquals(50.0, Indicators.rsi(List(30) { 5.0 }).last()!!, 1e-9)
        Indicators.rsi(closes).filterNotNull().forEach { assertTrue(it in 0.0..100.0) }
    }

    @Test fun emaMatchesReference() {
        val e20 = Indicators.ema(closes, 20)
        val e50 = Indicators.ema(closes, 50)
        val e200 = Indicators.ema(closes, 200)
        assertNull(e20[18]); assertEquals(closes.take(20).average(), e20[19]!!, 1e-9)
        assertNull(e200[198])
        assertEquals(131.38771710980117, e20[100]!!, 1e-8)
        assertEquals(169.1081915526, e20.last()!!, 1e-8)
        assertEquals(167.8198577455, e50.last()!!, 1e-8)
        assertEquals(147.2692764558, e200.last()!!, 1e-8)
    }

    @Test fun emaTooShortIsAllNull() {
        assertTrue(Indicators.ema(listOf(1.0, 2.0), 5).all { it == null })
    }

    @Test fun macdMatchesReference() {
        val m = Indicators.macd(closes)
        assertNull(m.macd[24]); assertTrue(m.macd[25] != null)
        assertNull(m.signal[32]); assertTrue(m.signal[33] != null)
        assertEquals(5.699914261484821, m.macd[100]!!, 1e-8)
        assertEquals(4.761789298211987, m.signal[100]!!, 1e-8)
        assertEquals(-0.5958013651, m.macd.last()!!, 1e-8)
        assertEquals(-0.8634269871, m.signal.last()!!, 1e-8)
        assertEquals(0.2676256219, m.histogram.last()!!, 1e-8)
    }

    @Test fun bollingerMatchesReference() {
        val b = Indicators.bollinger(closes)
        assertNull(b.middle[18])
        assertEquals(168.7160696501, b.middle.last()!!, 1e-8)
        assertEquals(174.1423888148, b.upper.last()!!, 1e-8)
        assertEquals(163.2897504854, b.lower.last()!!, 1e-8)
        val flat = Indicators.bollinger(List(25) { 10.0 })
        assertEquals(10.0, flat.upper.last()!!, 1e-12)
        assertEquals(10.0, flat.lower.last()!!, 1e-12)
    }

    @Test fun indicatorSetKeepsAlignment() {
        val s = IndicatorSet.from(closes)
        listOf(s.ema20, s.ema50, s.ema200, s.rsi14, s.macd.macd, s.macd.signal, s.bollinger.upper)
            .forEach { assertEquals(closes.size, it.size) }
    }
}
