package com.aicryptotrader.app.domain.ml

import com.aicryptotrader.app.domain.indicators.IndicatorSet
import com.aicryptotrader.app.domain.indicators.Indicators
import com.aicryptotrader.app.domain.strategy.ExitSuggestion
import com.aicryptotrader.app.domain.strategy.Strategies
import com.aicryptotrader.app.domain.strategy.StrategyContext
import com.aicryptotrader.app.domain.strategy.StrategyId
import com.aicryptotrader.app.domain.strategy.StrategyResult
import com.aicryptotrader.app.domain.model.Candle
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Features computed from closed candles only (no look-ahead): row i uses candles 0..i.
 * Rows are undefined (null) during the warm-up of the slowest indicator (EMA 200).
 */
object Features {
    val NAMES = listOf(
        "rsi14", "macd_hist", "dist_ema20", "dist_ema50", "dist_ema200", "bb_pctb",
        "ret_1", "ret_4", "ret_24", "vol_z", "volatility_24",
    )
    const val WARMUP = 200

    fun build(candles: List<Candle>): List<DoubleArray?> {
        val close = candles.map { it.close }
        val vol = candles.map { it.volume }
        val ema20 = Indicators.ema(close, 20)
        val ema50 = Indicators.ema(close, 50)
        val ema200 = Indicators.ema(close, 200)
        val rsi = Indicators.rsi(close, 14)
        val macd = Indicators.macd(close)
        val bb = Indicators.bollinger(close)
        val volSma = Indicators.sma(vol, 20)
        val rets = close.indices.map { i -> if (i == 0) 0.0 else (close[i] / close[i - 1] - 1) * 100 }
        return candles.indices.map { i ->
            if (i < WARMUP) return@map null
            val e20 = ema20[i]; val e50 = ema50[i]; val e200 = ema200[i]; val r = rsi[i]; val h = macd.histogram[i]
            val up = bb.upper[i]; val lo = bb.lower[i]; val vs = volSma[i]
            if (e20 == null || e50 == null || e200 == null || r == null || h == null || up == null || lo == null || vs == null) return@map null
            val c = close[i]
            val window = rets.subList(i - 23, i + 1)
            val mean = window.average()
            val sd = sqrt(window.sumOf { (it - mean) * (it - mean) } / window.size)
            var vSq = 0.0
            for (j in i - 19..i) vSq += (vol[j] - vs) * (vol[j] - vs)
            val vSd = sqrt(vSq / 20)
            doubleArrayOf(
                r / 100 - 0.5,
                h / c * 100,
                (c / e20 - 1) * 100,
                (c / e50 - 1) * 100,
                (c / e200 - 1) * 100,
                if (up > lo) (c - lo) / (up - lo) - 0.5 else 0.0,
                rets[i],
                (c / close[i - 4] - 1) * 100,
                (c / close[i - 24] - 1) * 100,
                if (vSd > 0) ((vol[i] - vs) / vSd).coerceIn(-5.0, 5.0) else 0.0,
                sd,
            )
        }
    }
}

/** Label: 1 when the close [horizon] bars later is more than [minMovePct] % above today's close. */
object Labels {
    fun build(candles: List<Candle>, horizon: Int, minMovePct: Double): List<Int?> =
        candles.indices.map { i ->
            if (i + horizon >= candles.size) null
            else if ((candles[i + horizon].close / candles[i].close - 1) * 100 > minMovePct) 1 else 0
        }
}

/** L2-regularised logistic regression trained with full-batch gradient descent (deterministic). */
@Serializable
data class LogisticModel(
    val weights: List<Double>,
    val bias: Double,
    val mean: List<Double>,
    val std: List<Double>,
) {
    fun predict(x: DoubleArray): Double {
        var z = bias
        for (k in x.indices) z += weights[k] * (x[k] - mean[k]) / std[k]
        return sigmoid(z)
    }

    companion object {
        fun sigmoid(z: Double) = 1.0 / (1.0 + exp(-z.coerceIn(-40.0, 40.0)))

        fun train(x: List<DoubleArray>, y: List<Int>, epochs: Int = 400, lr: Double = 0.3, l2: Double = 1e-3): LogisticModel {
            require(x.isNotEmpty() && x.size == y.size)
            val d = x[0].size
            val n = x.size
            val mean = DoubleArray(d) { k -> x.sumOf { it[k] } / n }
            val std = DoubleArray(d) { k -> sqrt(x.sumOf { (it[k] - mean[k]) * (it[k] - mean[k]) } / n).takeIf { s -> s > 1e-12 } ?: 1.0 }
            val xs = x.map { row -> DoubleArray(d) { k -> (row[k] - mean[k]) / std[k] } }
            val w = DoubleArray(d)
            var b = ln(max(1e-6, y.average()) / max(1e-6, 1 - y.average()))
            val gw = DoubleArray(d)
            repeat(epochs) {
                gw.fill(0.0)
                var gb = 0.0
                for (i in 0 until n) {
                    var z = b
                    val r = xs[i]
                    for (k in 0 until d) z += w[k] * r[k]
                    val err = sigmoid(z) - y[i]
                    for (k in 0 until d) gw[k] += err * r[k]
                    gb += err
                }
                for (k in 0 until d) w[k] -= lr * (gw[k] / n + l2 * w[k])
                b -= lr * gb / n
            }
            return LogisticModel(w.toList(), b, mean.toList(), std.toList())
        }
    }
}

@Serializable
data class BacktestResult(
    val strategyReturnPct: Double,
    val buyHoldReturnPct: Double,
    val trades: Int,
    val winRatePct: Double,
    val maxDrawdownPct: Double,
    val exposurePct: Double,
)

@Serializable
data class ModelReport(
    val symbol: String,
    val timeframe: String,
    val exchange: String,
    val trainedAt: Long,
    val historyFrom: Long,
    val historyTo: Long,
    val trainRows: Int,
    val testRows: Int,
    val horizonBars: Int,
    val testAccuracyPct: Double,
    val baselineAccuracyPct: Double,
    val testAuc: Double,
    val buyThreshold: Double,
    val sellThreshold: Double,
    val backtest: BacktestResult,
    val model: LogisticModel,
    // ---- V1.2 (defaults keep V1.1 reports readable) ----
    val validationRows: Int = 0,
    val validationFrom: Long = 0,
    val testFrom: Long = 0,
    val strategies: List<StrategyResult> = emptyList(),
    /** Strategy with the best validation Sharpe ratio; what the bot trades by default. */
    val selected: StrategyId = StrategyId.ML,
    val exit: ExitSuggestion? = null,
)

enum class Signal { BUY, SELL, HOLD }

object Trainer {
    const val HORIZON = 4          // predict 4 bars (4 h on 1h candles) ahead
    const val MIN_MOVE_PCT = 0.2   // must beat ~2× fees to count as "up"
    const val FEE = 0.001          // 0.1 % per side
    const val TEST_FRACTION = 0.2
    const val VALIDATION_FRACTION = 0.2
    val TP_GRID = listOf(0.0, 1.0, 2.0, 3.0, 5.0, 8.0, 10.0, 15.0)
    val SL_GRID = listOf(0.0, 1.0, 2.0, 3.0, 5.0, 8.0, 10.0)
    val TRAIL_GRID = listOf(0.0, 1.0, 2.0, 3.0)

    /**
     * Chronological three-way split — the model never sees later data:
     *  - oldest 60 %: fit the logistic model and its BUY/SELL thresholds (top/bottom 15 % of
     *    training probabilities);
     *  - next 20 % (validation): choose the bot's strategy (best Sharpe ratio among the ML model
     *    and the rule strategies) and its take-profit / stop-loss percentages;
     *  - newest 20 % (test): touched only once, to report honest results.
     * [HORIZON] rows are purged at each boundary so labels never peek across it.
     */
    fun train(symbol: String, exchange: String, timeframe: String, candles: List<Candle>, now: Long, confirmPct: Double = 0.0): ModelReport {
        require(candles.size >= Features.WARMUP + 500) { "not enough history (${candles.size})" }
        val feats = Features.build(candles)
        val labels = Labels.build(candles, HORIZON, MIN_MOVE_PCT)
        val idx = candles.indices.filter { feats[it] != null && labels[it] != null }
        val s1 = (idx.size * (1 - TEST_FRACTION - VALIDATION_FRACTION)).toInt()
        val s2 = (idx.size * (1 - TEST_FRACTION)).toInt()
        val trainIdx = idx.subList(0, max(0, s1 - HORIZON))
        val valIdx = idx.subList(s1, max(s1, s2 - HORIZON))
        val testIdx = idx.subList(s2, idx.size)
        val model = LogisticModel.train(trainIdx.map { feats[it]!! }, trainIdx.map { labels[it]!! })

        val trainP = trainIdx.map { model.predict(feats[it]!!) }.sorted()
        val buyTh = trainP[(trainP.size * 0.85).toInt().coerceAtMost(trainP.lastIndex)]
        val sellTh = trainP[(trainP.size * 0.15).toInt()]

        val testP = testIdx.map { model.predict(feats[it]!!) }
        val testY = testIdx.map { labels[it]!! }
        val acc = testP.zip(testY).count { (p, y) -> (p >= 0.5) == (y == 1) } * 100.0 / testY.size
        val base = max(testY.average(), 1 - testY.average()) * 100

        // ---- strategy comparison ----
        val ctx = StrategyContext(candles, IndicatorSet.from(candles.map { it.close }), feats, model, buyTh, sellTh)
        val vFrom = valIdx.first(); val vTo = valIdx.last() + 1
        val tFrom = testIdx.first(); val tTo = candles.size
        val positions = StrategyId.entries.associateWith { Strategies.positions(it, ctx) }
        val results = StrategyId.entries.map { id ->
            StrategyResult(
                id,
                Strategies.evaluate(id, candles, positions.getValue(id), vFrom, vTo, confirmPct = confirmPct),
                Strategies.evaluate(id, candles, positions.getValue(id), tFrom, tTo, confirmPct = confirmPct),
            )
        }
        val candidates = results.filter { it.id.selectable && it.validation.trades >= 3 }
        val selected = (candidates.maxByOrNull { it.validation.sharpe } ?: results.first { it.id == StrategyId.ML }).id

        // ---- take-profit / stop-loss grid for the selected strategy (validation only) ----
        val selPos = positions.getValue(selected)
        val grid = TP_GRID.flatMap { tp -> SL_GRID.flatMap { sl -> (if (tp > 0) TRAIL_GRID else listOf(0.0)).map { tr -> Triple(tp, sl, tr) } } }
            .map { (tp, sl, tr) -> Pair(Triple(tp, sl, tr), Strategies.evaluate(selected, candles, selPos, vFrom, vTo, tp, sl, trailPct = tr, confirmPct = confirmPct)) }
            .filter { it.second.trades >= 3 }
        val best = grid.maxByOrNull { it.second.sharpe }
        val exit = best?.let { (p, v) ->
            val (tp, sl, tr) = p
            ExitSuggestion(
                tp, sl, v,
                Strategies.evaluate(selected, candles, selPos, tFrom, tTo, tp, sl, trailPct = tr, confirmPct = confirmPct),
                results.first { it.id == selected }.test,
                trailPct = tr,
                confirmPct = confirmPct,
                testImmediate = Strategies.evaluate(selected, candles, selPos, tFrom, tTo),
            )
        }

        val ml = results.first { it.id == StrategyId.ML }.test
        val bh = results.first { it.id == StrategyId.BUY_HOLD }.test
        return ModelReport(
            symbol, timeframe, exchange, now, candles.first().time, candles.last().time,
            trainIdx.size, testIdx.size, HORIZON, acc, base, auc(testP, testY), buyTh, sellTh,
            BacktestResult(ml.returnPct, bh.returnPct, ml.trades, ml.winRatePct, ml.maxDrawdownPct, ml.exposurePct),
            model,
            validationRows = valIdx.size,
            validationFrom = candles[vFrom].time,
            testFrom = candles[tFrom].time,
            strategies = results,
            selected = selected,
            exit = exit,
        )
    }

    fun signalFor(p: Double, report: ModelReport): Signal = when {
        p >= report.buyThreshold -> Signal.BUY
        p <= report.sellThreshold -> Signal.SELL
        else -> Signal.HOLD
    }

    /**
     * Long-only simulation on the test period: enter at the close when p ≥ buyTh, exit when
     * p ≤ sellTh, 0.1 % fee per side. [probs] aligns with the first probs.size candles.
     */
    fun backtest(candles: List<Candle>, probs: List<Double>, buyTh: Double, sellTh: Double): BacktestResult {
        var equity = 1.0
        var peak = 1.0
        var maxDd = 0.0
        var inPos = false
        var entry = 0.0
        var trades = 0
        var wins = 0
        var barsIn = 0
        for (i in probs.indices) {
            val c = candles[i].close
            if (inPos && i > 0) equity *= c / candles[i - 1].close
            if (!inPos && probs[i] >= buyTh) {
                inPos = true; entry = c; equity *= (1 - FEE)
            } else if (inPos && probs[i] <= sellTh) {
                inPos = false; equity *= (1 - FEE); trades++
                if (c * (1 - FEE) * (1 - FEE) > entry) wins++
            }
            if (inPos) barsIn++
            peak = max(peak, equity)
            maxDd = max(maxDd, (peak - equity) / peak)
        }
        if (inPos) { // close at the end of the test period
            equity *= (1 - FEE); trades++
            if (candles[probs.lastIndex].close * (1 - FEE) * (1 - FEE) > entry) wins++
        }
        val bh = (candles[probs.lastIndex].close / candles[0].close * (1 - FEE) * (1 - FEE) - 1) * 100
        return BacktestResult(
            strategyReturnPct = (equity - 1) * 100,
            buyHoldReturnPct = bh,
            trades = trades,
            winRatePct = if (trades > 0) wins * 100.0 / trades else 0.0,
            maxDrawdownPct = maxDd * 100,
            exposurePct = barsIn * 100.0 / probs.size,
        )
    }

    /** Area under the ROC curve (rank-based, ties averaged). */
    fun auc(p: List<Double>, y: List<Int>): Double {
        val pos = y.count { it == 1 }
        val neg = y.size - pos
        if (pos == 0 || neg == 0) return 0.5
        val order = p.indices.sortedBy { p[it] }
        val ranks = DoubleArray(p.size)
        var i = 0
        while (i < order.size) {
            var j = i
            while (j + 1 < order.size && abs(p[order[j + 1]] - p[order[i]]) < 1e-15) j++
            val r = (i + j) / 2.0 + 1
            for (k in i..j) ranks[order[k]] = r
            i = j + 1
        }
        val sumPos = y.indices.filter { y[it] == 1 }.sumOf { ranks[it] }
        return (sumPos - pos * (pos + 1) / 2.0) / (pos.toDouble() * neg)
    }
}
