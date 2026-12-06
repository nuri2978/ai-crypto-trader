package com.aicryptotrader.app.domain.strategy

import com.aicryptotrader.app.domain.indicators.IndicatorSet
import com.aicryptotrader.app.domain.ml.Features
import com.aicryptotrader.app.domain.ml.LogisticModel
import com.aicryptotrader.app.domain.model.Candle
import com.aicryptotrader.app.ui.format.Fmt
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Long-only trading strategies. Each turns closed candles into a position series
 * (1 = in the market after the close of bar i, 0 = flat). Rule strategies need no
 * training; [ML] uses the trained logistic model with entry/exit thresholds.
 */
enum class StrategyId(val title: String, val description: String) {
    ML("AI modeli", "Lojistik regresyon olasılığı AL eşiğini geçince girer, SAT eşiğinin altına inince çıkar"),
    EMA_CROSS("EMA 20/50 kesişimi", "EMA 20, EMA 50'nin üstündeyken pozisyonda kalır"),
    EMA_TREND("EMA kesişimi + trend filtresi", "EMA 20 > EMA 50 ve fiyat EMA 200'ün üstündeyken pozisyonda kalır"),
    MACD("MACD", "MACD çizgisi sinyal çizgisinin üstündeyken pozisyonda kalır"),
    RSI_REVERSION("RSI dönüşü", "RSI 30'un altına inince alır, 55'in üstüne çıkınca satar"),
    BOLLINGER_REVERSION("Bollinger dönüşü", "Fiyat alt bandın altına inince alır, orta banda dönünce satar"),
    TREND("Trend takibi (EMA 200)", "Fiyat EMA 200'ün üstündeyken pozisyonda kalır"),
    BUY_HOLD("Al ve tut", "Karşılaştırma ölçütü: dönem başında alır, sonuna kadar tutar");

    val selectable: Boolean get() = this != BUY_HOLD
}

/** Everything a strategy needs, computed once per candle series. */
class StrategyContext(
    val candles: List<Candle>,
    val ind: IndicatorSet,
    val features: List<DoubleArray?>,
    val model: LogisticModel?,
    val buyTh: Double,
    val sellTh: Double,
) {
    val probs: List<Double?> by lazy { features.map { f -> if (f != null && model != null) model.predict(f) else null } }

    companion object {
        fun of(candles: List<Candle>, model: LogisticModel?, buyTh: Double, sellTh: Double) =
            StrategyContext(candles, IndicatorSet.from(candles.map { it.close }), Features.build(candles), model, buyTh, sellTh)
    }
}

object Strategies {

    /** Position after the close of each bar (stateful strategies remember entries). */
    fun positions(id: StrategyId, c: StrategyContext): IntArray {
        val n = c.candles.size
        val out = IntArray(n)
        val ind = c.ind
        var pos = 0
        for (i in 0 until n) {
            val close = c.candles[i].close
            pos = when (id) {
                StrategyId.BUY_HOLD -> 1
                StrategyId.ML -> {
                    val p = c.probs[i]
                    when {
                        p == null -> 0
                        pos == 0 && p >= c.buyTh -> 1
                        pos == 1 && p <= c.sellTh -> 0
                        else -> pos
                    }
                }
                StrategyId.EMA_CROSS -> both(ind.ema20[i], ind.ema50[i]) { a, b -> a > b }
                StrategyId.EMA_TREND -> {
                    val e200 = ind.ema200[i]
                    if (e200 == null) 0 else both(ind.ema20[i], ind.ema50[i]) { a, b -> a > b && close > e200 }
                }
                StrategyId.MACD -> both(ind.macd.macd[i], ind.macd.signal[i]) { a, b -> a > b }
                StrategyId.TREND -> ind.ema200[i]?.let { if (close > it) 1 else 0 } ?: 0
                StrategyId.RSI_REVERSION -> {
                    val r = ind.rsi14[i]
                    when {
                        r == null -> 0
                        pos == 0 && r < 30 -> 1
                        pos == 1 && r > 55 -> 0
                        else -> pos
                    }
                }
                StrategyId.BOLLINGER_REVERSION -> {
                    val lo = ind.bollinger.lower[i]; val mid = ind.bollinger.middle[i]
                    when {
                        lo == null || mid == null -> 0
                        pos == 0 && close < lo -> 1
                        pos == 1 && close >= mid -> 0
                        else -> pos
                    }
                }
            }
            out[i] = pos
        }
        return out
    }

    private inline fun both(a: Double?, b: Double?, cond: (Double, Double) -> Boolean) =
        if (a != null && b != null && cond(a, b)) 1 else 0

    /**
     * Why the strategy holds its current stance at the last bar: short Turkish phrases
     * with the actual indicator values. For [StrategyId.ML] the three features that
     * pushed the probability most (weight × standardised value) are listed.
     */
    fun explain(id: StrategyId, c: StrategyContext): List<Reason> {
        val i = c.candles.lastIndex
        val ind = c.ind
        val close = c.candles[i].close
        fun p(v: Double?) = v?.let { Fmt.price(it) } ?: "—"
        return when (id) {
            StrategyId.ML -> {
                val f = c.features[i] ?: return emptyList()
                val m = c.model ?: return emptyList()
                val prob = c.probs[i] ?: return emptyList()
                listOf(Reason("Yükseliş olasılığı %${Fmt.number(prob * 100, 1)} (AL ≥ %${Fmt.number(c.buyTh * 100, 1)}, SAT ≤ %${Fmt.number(c.sellTh * 100, 1)})", if (prob >= c.buyTh) 1 else if (prob <= c.sellTh) -1 else 0)) +
                    f.indices.map { k -> k to m.weights[k] * (f[k] - m.mean[k]) / m.std[k] }
                        .sortedByDescending { abs(it.second) }.take(3)
                        .map { (k, contrib) -> Reason("${FEATURE_LABELS[k]}: ${featureValue(k, f[k])} → ${if (contrib > 0) "yükseliş" else "düşüş"} yönünde", if (contrib > 0) 1 else -1) }
            }
            StrategyId.EMA_CROSS -> listOf(cmp("EMA 20", ind.ema20[i], "EMA 50", ind.ema50[i]))
            StrategyId.EMA_TREND -> listOf(cmp("EMA 20", ind.ema20[i], "EMA 50", ind.ema50[i]), cmp("Fiyat", close, "EMA 200", ind.ema200[i]))
            StrategyId.MACD -> listOf(cmp("MACD", ind.macd.macd[i], "sinyal", ind.macd.signal[i], decimals = 4))
            StrategyId.TREND -> listOf(cmp("Fiyat", close, "EMA 200", ind.ema200[i]))
            StrategyId.RSI_REVERSION -> {
                val r = ind.rsi14[i]
                listOf(Reason("RSI (14) ${r?.let { Fmt.number(it, 1) } ?: "—"} (alım < 30, satış > 55)", if (r != null && r < 30) 1 else if (r != null && r > 55) -1 else 0))
            }
            StrategyId.BOLLINGER_REVERSION -> listOf(
                Reason("Fiyat ${p(close)} · alt bant ${p(ind.bollinger.lower[i])} · orta bant ${p(ind.bollinger.middle[i])}",
                    when {
                        ind.bollinger.lower[i]?.let { close < it } == true -> 1
                        ind.bollinger.middle[i]?.let { close >= it } == true -> -1
                        else -> 0
                    }),
            )
            StrategyId.BUY_HOLD -> emptyList()
        }
    }

    private fun cmp(a: String, av: Double?, b: String, bv: Double?, decimals: Int? = null): Reason {
        fun f(v: Double?) = v?.let { if (decimals != null) Fmt.number(it, decimals) else Fmt.price(it) } ?: "—"
        val dir = if (av != null && bv != null) (if (av > bv) 1 else -1) else 0
        return Reason("$a ${f(av)} ${if (dir > 0) ">" else if (dir < 0) "<" else "?"} $b ${f(bv)}", dir)
    }

    private val FEATURE_LABELS = listOf(
        "RSI (14)", "MACD histogramı", "EMA 20'ye uzaklık", "EMA 50'ye uzaklık", "EMA 200'e uzaklık",
        "Bollinger %B", "1 saatlik getiri", "4 saatlik getiri", "24 saatlik getiri", "Hacim (z-skoru)", "24 saatlik oynaklık",
    )

    private fun featureValue(k: Int, v: Double): String = when (k) {
        0 -> Fmt.number((v + 0.5) * 100, 1)
        5 -> "%" + Fmt.number((v + 0.5) * 100, 0)
        9 -> Fmt.number(v, 2)
        1 -> Fmt.number(v, 3) + "%"
        else -> Fmt.percent(v)
    }

    // ---------------- evaluation ----------------

    const val FEE = 0.001
    private const val HOURS_PER_YEAR = 24.0 * 365.0

    /**
     * Simulates [pos] on bars [from, to): the position decided at the close of bar i earns the
     * return of bar i+1; 0.1 % fee per side; every strategy starts flat and is closed at the end.
     *
     * Optional exits in **net** percent after both fees ([takeProfitPct], [stopLossPct], 0 = off)
     * are checked inside each bar with its high/low (stop first when both are touched — the
     * pessimistic assumption) and fill at the level, or at the open if the bar gaps through it.
     * After such an exit the strategy must turn flat before it may enter again.
     */
    /** Longest wait (bars) for an entry confirmation before the signal is given up. */
    const val MAX_CONFIRM_BARS = 48

    /**
     * Backtest of [pos] over [from, to) with 0.1 % fee per side.
     *  - [takeProfitPct] / [stopLossPct]: net exits (0 = off), checked intrabar, stop first.
     *  - [trailPct] > 0: reaching the take-profit does not sell; from then on the highest price
     *    is tracked and the position is sold once the price falls [trailPct] % below that peak.
     *  - [confirmPct] > 0: a BUY signal does not buy at once; the lowest price since the signal is
     *    tracked and the buy happens at the close of the first later bar that is [confirmPct] %
     *    above that low (the turn up). The wait ends after [MAX_CONFIRM_BARS] bars or when the
     *    strategy leaves the market.
     */
    fun evaluate(
        id: StrategyId, candles: List<Candle>, pos: IntArray, from: Int, to: Int,
        takeProfitPct: Double = 0.0, stopLossPct: Double = 0.0, curvePoints: Int = 120,
        trailPct: Double = 0.0, confirmPct: Double = 0.0,
    ): StrategyMetrics {
        var equity = 1.0
        var peak = 1.0
        var maxDd = 0.0
        var held = 0
        var armed = true
        var entryPx = 0.0
        var entryEquity = 1.0
        var trades = 0
        var wins = 0
        var grossWin = 0.0
        var grossLoss = 0.0
        var barsIn = 0
        var trailing = false
        var trailPeak = 0.0
        var pending = false
        var pendLow = 0.0
        var pendStart = 0
        val rets = DoubleArray(to - from)
        val curve = ArrayList<Double>()
        val every = max(1, (to - from) / curvePoints)
        val k = (1 - FEE) * (1 - FEE)
        fun closeTrade() {
            equity *= (1 - FEE)
            trades++
            val r = equity / entryEquity - 1
            if (r > 0) { wins++; grossWin += r } else grossLoss -= r
            held = 0
            trailing = false
        }
        for (i in from until to) {
            val before = equity
            val c = candles[i]
            var forcedExit = false
            if (held == 1) {
                barsIn++
                val prev = candles[i - 1].close
                var exitPx: Double? = null
                if (trailing) {
                    val stop = trailPeak * (1 - trailPct / 100)
                    when {
                        c.open <= stop -> exitPx = c.open
                        c.low <= stop -> exitPx = stop
                        else -> trailPeak = max(trailPeak, c.high)
                    }
                } else {
                    if (stopLossPct > 0) {
                        val sl = entryPx * (1 - stopLossPct / 100) / k
                        if (c.low <= sl) exitPx = minOf(c.open, sl)
                    }
                    if (exitPx == null && takeProfitPct > 0) {
                        val tp = entryPx * (1 + takeProfitPct / 100) / k
                        if (c.high >= tp) {
                            if (trailPct > 0) {
                                // Target reached: keep riding the move, sell when it turns down.
                                trailing = true
                                trailPeak = c.high
                                if (c.close <= trailPeak * (1 - trailPct / 100)) exitPx = c.close
                            } else {
                                exitPx = maxOf(c.open, tp)
                            }
                        }
                    }
                }
                if (exitPx != null) {
                    equity *= exitPx / prev
                    closeTrade()
                    armed = false
                    forcedExit = true
                } else {
                    equity *= c.close / prev
                }
            }
            if (!forcedExit) {
                if (!armed && pos[i] == 0) armed = true
                var want = when {
                    i == to - 1 -> 0
                    id == StrategyId.BUY_HOLD -> 1
                    !armed -> 0
                    else -> pos[i]
                }
                if (want == 1 && held == 0 && confirmPct > 0 && id != StrategyId.BUY_HOLD) {
                    if (!pending) {
                        pending = true; pendLow = c.close; pendStart = i; want = 0
                    } else if (i - pendStart > MAX_CONFIRM_BARS) {
                        pending = false; armed = false; want = 0
                    } else {
                        pendLow = minOf(pendLow, c.low)
                        if (c.close >= pendLow * (1 + confirmPct / 100)) pending = false else want = 0
                    }
                } else if (want == 0) {
                    pending = false
                }
                if (want != held) {
                    if (want == 1) {
                        entryEquity = equity
                        equity *= (1 - FEE)
                        entryPx = c.close
                        held = 1
                        trailing = false
                    } else {
                        closeTrade()
                    }
                }
            }
            rets[i - from] = equity / before - 1
            peak = max(peak, equity)
            maxDd = max(maxDd, (peak - equity) / peak)
            if ((i - from) % every == 0 || i == to - 1) curve += equity
        }
        val mean = rets.average()
        val sd = sqrt(rets.sumOf { (it - mean) * (it - mean) } / rets.size)
        return StrategyMetrics(
            returnPct = (equity - 1) * 100,
            trades = trades,
            winRatePct = if (trades > 0) wins * 100.0 / trades else 0.0,
            maxDrawdownPct = maxDd * 100,
            sharpe = if (sd > 0) mean / sd * sqrt(HOURS_PER_YEAR) else 0.0,
            profitFactor = if (grossLoss > 0) grossWin / grossLoss else if (grossWin > 0) 99.0 else 0.0,
            exposurePct = barsIn * 100.0 / (to - from),
            equityCurve = curve,
        )
    }
}

data class Reason(val text: String, /** +1 bullish, -1 bearish, 0 neutral. */ val direction: Int)

@Serializable
data class StrategyMetrics(
    val returnPct: Double,
    val trades: Int,
    val winRatePct: Double,
    val maxDrawdownPct: Double,
    val sharpe: Double,
    val profitFactor: Double,
    val exposurePct: Double,
    val equityCurve: List<Double> = emptyList(),
)

/** Suggested take-profit / stop-loss (net %, 0 = none) for the bot's strategy, chosen on validation. */
@Serializable
data class ExitSuggestion(
    val takeProfitPct: Double,
    val stopLossPct: Double,
    val validation: StrategyMetrics,
    val test: StrategyMetrics,
    /** The same strategy without TP/SL on the test period, for comparison. */
    val testWithoutExits: StrategyMetrics,
    /** V1.3: trailing distance (%) once the take-profit is reached (0 = sell at the target). */
    val trailPct: Double = 0.0,
    /** V1.3: entry confirmation used in all of these backtests (0 = buy on the signal). */
    val confirmPct: Double = 0.0,
    /** V1.3: the plain strategy on the test period — buy on the signal, no TP/SL/trailing. */
    val testImmediate: StrategyMetrics? = null,
)

@Serializable
data class StrategyResult(
    val id: StrategyId,
    /** Period used to choose the bot's strategy. */
    val validation: StrategyMetrics,
    /** Most recent, never-used period: the honest result. */
    val test: StrategyMetrics,
)
