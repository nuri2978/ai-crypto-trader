package com.aicryptotrader.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicryptotrader.app.domain.model.Candle
import com.aicryptotrader.app.ui.format.Fmt
import com.aicryptotrader.app.ui.theme.TradingTheme
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Zoom / pan state shared by the price chart and the indicator panes so they
 * stay aligned. [endOffset] = how many candles the view is scrolled back from
 * the newest candle.
 */
@Stable
class ChartViewport(initialVisible: Float = 80f) {
    var visibleCount by mutableFloatStateOf(initialVisible)
        private set
    var endOffset by mutableFloatStateOf(0f)
        private set

    fun range(total: Int): IntRange {
        if (total == 0) return IntRange.EMPTY
        val visible = visibleCount.coerceIn(min(MIN_VISIBLE.toFloat(), total.toFloat()), total.toFloat())
        val end = (total - endOffset).coerceIn(visible, total.toFloat())
        val start = floor(end - visible).toInt().coerceAtLeast(0)
        return start until end.roundToInt().coerceAtMost(total)
    }

    fun zoom(factor: Float, total: Int) {
        if (total == 0 || factor <= 0f) return
        val maxVisible = min(total, MAX_VISIBLE).toFloat()
        visibleCount = (visibleCount / factor).coerceIn(min(MIN_VISIBLE.toFloat(), maxVisible), maxVisible)
        clampOffset(total)
    }

    fun pan(candles: Float, total: Int) {
        endOffset += candles
        clampOffset(total)
    }

    fun reset() {
        visibleCount = 80f
        endOffset = 0f
    }

    private fun clampOffset(total: Int) {
        endOffset = endOffset.coerceIn(0f, max(0f, total - visibleCount))
    }

    companion object {
        const val MIN_VISIBLE = 10
        const val MAX_VISIBLE = 400
    }
}

data class LineSeries(val values: List<Double?>, val color: Color, val width: Float = 1.5f)

private val AxisWidth = 60.dp
private val TimeAxisHeight = 18.dp

/** Draws the zoom/pan gesture handling common to all charts. */
private fun Modifier.chartGestures(viewport: ChartViewport, total: () -> Int, plotWidthPx: () -> Float, onTapIndex: ((Int) -> Unit)?) =
    this
        .pointerInput(viewport) {
            detectTransformGestures { _, pan, zoom, _ ->
                val n = total()
                if (zoom != 1f) viewport.zoom(zoom, n)
                val candleW = plotWidthPx() / viewport.visibleCount
                if (candleW > 0f && pan.x != 0f) viewport.pan(pan.x / candleW, n)
            }
        }
        .pointerInput(viewport, onTapIndex) {
            detectTapGestures(
                onDoubleTap = { viewport.reset() },
                onTap = { pos ->
                    val n = total()
                    val r = viewport.range(n)
                    if (onTapIndex != null && !r.isEmpty() && pos.x < plotWidthPx()) {
                        val slot = plotWidthPx() / viewport.visibleCount
                        val idx = r.first + (pos.x / slot).toInt()
                        onTapIndex(idx.coerceIn(r.first, r.last))
                    }
                },
            )
        }

@Composable
fun CandlestickChart(
    candles: List<Candle>,
    viewport: ChartViewport,
    modifier: Modifier = Modifier,
    overlays: List<LineSeries> = emptyList(),
    band: Pair<List<Double?>, List<Double?>>? = null,
    bandColor: Color = TradingTheme.colors.bollinger,
    selectedIndex: Int? = null,
    onSelect: ((Int) -> Unit)? = null,
    intraday: Boolean = true,
    /** Horizontal reference lines (e.g. average cost, take-profit, stop-loss). */
    priceLines: List<Pair<Double, Color>> = emptyList(),
) {
    val colors = TradingTheme.colors
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(color = colors.axisText, fontSize = 10.sp)
    val currentCandles by rememberUpdatedState(candles)
    var plotWidth by remember { mutableFloatStateOf(1f) }

    Canvas(
        modifier
            .testTag("candle_chart")
            .semantics { contentDescription = "Mum grafiği, ${candles.size} mum" }
            .chartGestures(viewport, { currentCandles.size }, { plotWidth }, onSelect),
    ) {
        val axisW = AxisWidth.toPx()
        val timeH = TimeAxisHeight.toPx()
        plotWidth = size.width - axisW
        val plotH = size.height - timeH
        val range = viewport.range(candles.size)
        if (range.isEmpty() || plotWidth <= 0f || plotH <= 0f) return@Canvas

        // Price range from visible candles + visible overlays.
        var lo = Double.MAX_VALUE
        var hi = -Double.MAX_VALUE
        for (i in range) {
            lo = min(lo, candles[i].low); hi = max(hi, candles[i].high)
            overlays.forEach { s -> s.values.getOrNull(i)?.let { lo = min(lo, it); hi = max(hi, it) } }
            band?.let { (u, l) -> u.getOrNull(i)?.let { hi = max(hi, it) }; l.getOrNull(i)?.let { lo = min(lo, it) } }
        }
        priceLines.forEach { (v, _) -> lo = min(lo, v); hi = max(hi, v) }
        if (hi <= lo) { hi = lo * 1.001 + 1e-9; lo *= 0.999 }
        val pad = (hi - lo) * 0.06
        lo -= pad; hi += pad
        val volumeH = plotH * 0.18f
        val priceH = plotH - volumeH
        fun y(p: Double) = (priceH * (1 - (p - lo) / (hi - lo))).toFloat()

        val slot = plotWidth / viewport.visibleCount
        val bodyW = max(1f, slot * 0.7f)
        fun x(i: Int) = (i - range.first) * slot + slot / 2

        drawPriceGrid(lo, hi, priceH, plotWidth, measurer, labelStyle, colors.grid)

        // Bollinger band fill + lines
        band?.let { (upper, lower) ->
            val fill = Path()
            var started = false
            for (i in range) { val u = upper.getOrNull(i) ?: continue; if (!started) { fill.moveTo(x(i), y(u)); started = true } else fill.lineTo(x(i), y(u)) }
            for (i in range.reversed()) { val l = lower.getOrNull(i) ?: continue; fill.lineTo(x(i), y(l)) }
            if (started) { fill.close(); drawPath(fill, bandColor.copy(alpha = 0.08f)) }
            drawSeries(upper, range, ::x, ::y, bandColor.copy(alpha = 0.7f), 1f)
            drawSeries(lower, range, ::x, ::y, bandColor.copy(alpha = 0.7f), 1f)
        }

        // Volume
        val maxVol = range.maxOf { candles[it].volume }.takeIf { it > 0 } ?: 1.0
        for (i in range) {
            val c = candles[i]
            val vh = (c.volume / maxVol * volumeH * 0.9).toFloat()
            val col = (if (c.close >= c.open) colors.up else colors.down).copy(alpha = 0.3f)
            drawRect(col, Offset(x(i) - bodyW / 2, plotH - vh), Size(bodyW, vh))
        }

        // Candles
        for (i in range) {
            val c = candles[i]
            val col = if (c.close >= c.open) colors.up else colors.down
            val cx = x(i)
            drawLine(col, Offset(cx, y(c.high)), Offset(cx, y(c.low)), strokeWidth = max(1f, slot * 0.1f))
            val top = y(max(c.open, c.close)); val bottom = y(min(c.open, c.close))
            drawRect(col, Offset(cx - bodyW / 2, top), Size(bodyW, max(1f, bottom - top)))
        }

        overlays.forEach { drawSeries(it.values, range, ::x, ::y, it.color, it.width) }

        priceLines.forEach { (v, col) ->
            val yy = y(v)
            drawLine(col, Offset(0f, yy), Offset(plotWidth, yy), 1.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f)))
            val t = measurer.measure(Fmt.price(v), labelStyle.copy(color = col))
            drawText(t, topLeft = Offset(plotWidth + 6f, (yy - t.size.height / 2f).clampSafe(0f, priceH - t.size.height)))
        }

        // Last close marker
        val last = candles[range.last]
        val ly = y(last.close).clampSafe(0f, priceH)
        val lastCol = if (last.close >= last.open) colors.up else colors.down
        drawLine(lastCol, Offset(0f, ly), Offset(plotWidth, ly), 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
        val tag = measurer.measure(Fmt.price(last.close), labelStyle.copy(color = Color.White))
        drawRect(lastCol, Offset(plotWidth + 2f, ly - tag.size.height / 2f - 2f), Size(axisW - 2f, tag.size.height + 4f))
        drawText(tag, topLeft = Offset(plotWidth + 6f, ly - tag.size.height / 2f))

        // Selection crosshair
        selectedIndex?.takeIf { it in range }?.let { i ->
            drawLine(colors.axisText.copy(alpha = 0.6f), Offset(x(i), 0f), Offset(x(i), plotH), 1f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 4f)))
        }

        drawTimeAxis(candles.map { it.time }, range, ::x, plotH, measurer, labelStyle, intraday)
    }
}

@Composable
fun IndicatorChart(
    times: List<Long>,
    series: List<LineSeries>,
    viewport: ChartViewport,
    modifier: Modifier = Modifier,
    histogram: List<Double?>? = null,
    fixedRange: ClosedFloatingPointRange<Double>? = null,
    guides: List<Double> = emptyList(),
    decimals: Int = 2,
    tag: String = "indicator_chart",
) {
    val colors = TradingTheme.colors
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(color = colors.axisText, fontSize = 10.sp)
    val currentTimes by rememberUpdatedState(times)
    var plotWidth by remember { mutableFloatStateOf(1f) }

    Canvas(modifier.testTag(tag).chartGestures(viewport, { currentTimes.size }, { plotWidth }, null)) {
        val axisW = AxisWidth.toPx()
        plotWidth = size.width - axisW
        val plotH = size.height
        val range = viewport.range(times.size)
        if (range.isEmpty() || plotWidth <= 0f) return@Canvas

        var lo: Double
        var hi: Double
        if (fixedRange != null) {
            lo = fixedRange.start; hi = fixedRange.endInclusive
        } else {
            lo = Double.MAX_VALUE; hi = -Double.MAX_VALUE
            for (i in range) {
                series.forEach { s -> s.values.getOrNull(i)?.let { lo = min(lo, it); hi = max(hi, it) } }
                histogram?.getOrNull(i)?.let { lo = min(lo, it); hi = max(hi, it) }
            }
            if (lo == Double.MAX_VALUE) return@Canvas
            guides.forEach { lo = min(lo, it); hi = max(hi, it) }
            if (hi <= lo) { hi = lo + 1.0 }
            val pad = (hi - lo) * 0.08; lo -= pad; hi += pad
        }
        fun y(v: Double) = (plotH * (1 - (v - lo) / (hi - lo))).toFloat()
        val slot = plotWidth / viewport.visibleCount
        fun x(i: Int) = (i - range.first) * slot + slot / 2

        drawLine(colors.grid, Offset(0f, 0f), Offset(plotWidth, 0f), 1f)
        guides.forEach { g ->
            drawLine(colors.axisText.copy(alpha = 0.5f), Offset(0f, y(g)), Offset(plotWidth, y(g)), 1f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 5f)))
            val t = measurer.measure(Fmt.number(g, if (g % 1.0 == 0.0) 0 else decimals), labelStyle)
            drawText(t, topLeft = Offset(plotWidth + 6f, y(g) - t.size.height / 2f))
        }
        histogram?.let { h ->
            val bw = max(1f, slot * 0.6f)
            val zero = y(0.0)
            for (i in range) {
                val v = h.getOrNull(i) ?: continue
                val col = (if (v >= 0) colors.up else colors.down).copy(alpha = 0.6f)
                val yy = y(v)
                drawRect(col, Offset(x(i) - bw / 2, min(yy, zero)), Size(bw, kotlin.math.abs(zero - yy)))
            }
        }
        series.forEach { drawSeries(it.values, range, ::x, ::y, it.color, it.width) }
        // Latest value label of the first series
        series.firstOrNull()?.values?.getOrNull(range.last)?.let { v ->
            val t = measurer.measure(Fmt.number(v, decimals), labelStyle.copy(color = series.first().color))
            drawText(t, topLeft = Offset(plotWidth + 6f, (y(v) - t.size.height / 2f).clampSafe(0f, plotH - t.size.height)))
        }
    }
}

private fun DrawScope.drawSeries(
    values: List<Double?>, range: IntRange, x: (Int) -> Float, y: (Double) -> Float, color: Color, width: Float,
) {
    val path = Path()
    var started = false
    for (i in range) {
        val v = values.getOrNull(i)
        if (v == null) { started = false; continue }
        if (!started) { path.moveTo(x(i), y(v)); started = true } else path.lineTo(x(i), y(v))
    }
    drawPath(path, color, style = Stroke(width = width * density))
}

private fun DrawScope.drawPriceGrid(
    lo: Double, hi: Double, h: Float, w: Float, measurer: TextMeasurer, style: TextStyle, grid: Color,
) {
    val steps = 4
    for (k in 0..steps) {
        val p = lo + (hi - lo) * k / steps
        val yy = (h * (1 - (p - lo) / (hi - lo))).toFloat()
        drawLine(grid, Offset(0f, yy), Offset(w, yy), 1f)
        val t = measurer.measure(Fmt.price(p), style)
        drawText(t, topLeft = Offset(w + 6f, (yy - t.size.height / 2f).clampSafe(0f, h - t.size.height)))
    }
}

private fun DrawScope.drawTimeAxis(
    times: List<Long>, range: IntRange, x: (Int) -> Float, top: Float,
    measurer: TextMeasurer, style: TextStyle, intraday: Boolean,
) {
    val labels = 4
    val count = range.last - range.first + 1
    for (k in 0 until labels) {
        val i = range.first + (count - 1) * k / (labels - 1).coerceAtLeast(1)
        val t = measurer.measure(Fmt.axisTime(times[i], intraday), style)
        val xx = (x(i) - t.size.width / 2f).clampSafe(0f, size.width - t.size.width)
        drawText(t, topLeft = Offset(xx, top + 2f))
    }
}

private fun Float.clampSafe(lo: Float, hi: Float): Float = if (hi < lo) lo else coerceIn(lo, hi)

/**
 * Plain line chart without gestures (equity curves). All series share the y-axis;
 * x is the point index scaled to the width. [baseline] draws a dashed reference line.
 */
@Composable
fun SimpleLineChart(
    series: List<LineSeries>,
    modifier: Modifier = Modifier,
    baseline: Double? = null,
    label: (Double) -> String = { Fmt.number(it, 2) },
) {
    val colors = TradingTheme.colors
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(color = colors.axisText, fontSize = 10.sp)
    Canvas(modifier.testTag("line_chart")) {
        val all = series.flatMap { s -> s.values.filterNotNull() } + listOfNotNull(baseline)
        if (all.isEmpty()) return@Canvas
        var lo = all.min(); var hi = all.max()
        if (hi <= lo) { hi = lo + 1e-6; lo -= 1e-6 }
        val pad = (hi - lo) * 0.08; lo -= pad; hi += pad
        val axisW = AxisWidth.toPx()
        val w = size.width - axisW
        val h = size.height
        fun y(v: Double) = (h * (1 - (v - lo) / (hi - lo))).toFloat()
        for (k in 0..3) {
            val v = lo + (hi - lo) * k / 3
            drawLine(colors.grid, Offset(0f, y(v)), Offset(w, y(v)), 1f)
            val t = measurer.measure(label(v), labelStyle)
            drawText(t, topLeft = Offset(w + 6f, (y(v) - t.size.height / 2f).clampSafe(0f, h - t.size.height)))
        }
        baseline?.let { drawLine(colors.axisText.copy(alpha = 0.6f), Offset(0f, y(it)), Offset(w, y(it)), 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))) }
        series.forEach { s ->
            val n = s.values.size
            if (n < 2) return@forEach
            val path = Path()
            var started = false
            s.values.forEachIndexed { i, v ->
                if (v == null) { started = false; return@forEachIndexed }
                val xx = w * i / (n - 1).toFloat()
                if (!started) { path.moveTo(xx, y(v)); started = true } else path.lineTo(xx, y(v))
            }
            drawPath(path, s.color, style = Stroke(width = s.width * density))
        }
    }
}
