package com.aicryptotrader.app.domain.indicators

import kotlin.math.sqrt

/**
 * Technical indicators computed from closed-candle close prices.
 *
 * All functions return a list with the same length as the input; positions
 * where the indicator is not yet defined (warm-up period) are `null`, so the
 * output can be drawn aligned with the candles.
 */
object Indicators {

    /** Simple moving average. */
    fun sma(values: List<Double>, period: Int): List<Double?> {
        require(period > 0)
        val out = MutableList<Double?>(values.size) { null }
        var sum = 0.0
        for (i in values.indices) {
            sum += values[i]
            if (i >= period) sum -= values[i - period]
            if (i >= period - 1) out[i] = sum / period
        }
        return out
    }

    /**
     * Exponential moving average, seeded with the SMA of the first [period]
     * values (the convention used by TradingView / TA-Lib). k = 2 / (period + 1).
     */
    fun ema(values: List<Double>, period: Int): List<Double?> {
        require(period > 0)
        val out = MutableList<Double?>(values.size) { null }
        if (values.size < period) return out
        val k = 2.0 / (period + 1)
        var prev = values.subList(0, period).average()
        out[period - 1] = prev
        for (i in period until values.size) {
            prev = values[i] * k + prev * (1 - k)
            out[i] = prev
        }
        return out
    }

    /** EMA over a series that may begin with nulls (used for the MACD signal line). */
    private fun emaOfNullable(values: List<Double?>, period: Int): List<Double?> {
        val first = values.indexOfFirst { it != null }
        if (first < 0) return List(values.size) { null }
        val tail = values.subList(first, values.size).map { it!! }
        return List<Double?>(first) { null } + ema(tail, period)
    }

    /** RSI with Wilder's smoothing (period 14 by default). */
    fun rsi(values: List<Double>, period: Int = 14): List<Double?> {
        require(period > 0)
        val out = MutableList<Double?>(values.size) { null }
        if (values.size <= period) return out
        var gain = 0.0
        var loss = 0.0
        for (i in 1..period) {
            val d = values[i] - values[i - 1]
            if (d >= 0) gain += d else loss -= d
        }
        var avgGain = gain / period
        var avgLoss = loss / period
        out[period] = rsiValue(avgGain, avgLoss)
        for (i in period + 1 until values.size) {
            val d = values[i] - values[i - 1]
            avgGain = (avgGain * (period - 1) + (if (d > 0) d else 0.0)) / period
            avgLoss = (avgLoss * (period - 1) + (if (d < 0) -d else 0.0)) / period
            out[i] = rsiValue(avgGain, avgLoss)
        }
        return out
    }

    private fun rsiValue(avgGain: Double, avgLoss: Double): Double = when {
        avgLoss == 0.0 && avgGain == 0.0 -> 50.0
        avgLoss == 0.0 -> 100.0
        else -> 100.0 - 100.0 / (1.0 + avgGain / avgLoss)
    }

    data class Macd(val macd: List<Double?>, val signal: List<Double?>, val histogram: List<Double?>)

    /** MACD(fast, slow, signal) — default 12, 26, 9. */
    fun macd(values: List<Double>, fast: Int = 12, slow: Int = 26, signal: Int = 9): Macd {
        require(fast < slow)
        val f = ema(values, fast)
        val s = ema(values, slow)
        val line = values.indices.map { i -> val a = f[i]; val b = s[i]; if (a != null && b != null) a - b else null }
        val sig = emaOfNullable(line, signal)
        val hist = values.indices.map { i -> val a = line[i]; val b = sig[i]; if (a != null && b != null) a - b else null }
        return Macd(line, sig, hist)
    }

    data class Bollinger(val middle: List<Double?>, val upper: List<Double?>, val lower: List<Double?>)

    /** Bollinger Bands: SMA(period) ± k × population standard deviation. Default 20, 2. */
    fun bollinger(values: List<Double>, period: Int = 20, k: Double = 2.0): Bollinger {
        val mid = sma(values, period)
        val up = MutableList<Double?>(values.size) { null }
        val lo = MutableList<Double?>(values.size) { null }
        for (i in values.indices) {
            val m = mid[i] ?: continue
            var sq = 0.0
            for (j in i - period + 1..i) sq += (values[j] - m) * (values[j] - m)
            val sd = sqrt(sq / period)
            up[i] = m + k * sd
            lo[i] = m - k * sd
        }
        return Bollinger(mid, up, lo)
    }
}

/** All indicators required by the analysis screen, computed in one pass. */
data class IndicatorSet(
    val ema20: List<Double?>,
    val ema50: List<Double?>,
    val ema200: List<Double?>,
    val rsi14: List<Double?>,
    val macd: Indicators.Macd,
    val bollinger: Indicators.Bollinger,
) {
    companion object {
        fun from(closes: List<Double>) = IndicatorSet(
            ema20 = Indicators.ema(closes, 20),
            ema50 = Indicators.ema(closes, 50),
            ema200 = Indicators.ema(closes, 200),
            rsi14 = Indicators.rsi(closes, 14),
            macd = Indicators.macd(closes),
            bollinger = Indicators.bollinger(closes),
        )
    }
}
