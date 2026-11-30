package com.aicryptotrader.app.ui.analysis

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicryptotrader.app.R
import com.aicryptotrader.app.domain.indicators.IndicatorSet
import com.aicryptotrader.app.domain.model.Timeframe
import com.aicryptotrader.app.ui.components.CandlestickChart
import com.aicryptotrader.app.ui.components.ChartViewport
import com.aicryptotrader.app.ui.components.ChipRow
import com.aicryptotrader.app.ui.components.ConnectionBanner
import com.aicryptotrader.app.ui.components.IndicatorChart
import com.aicryptotrader.app.ui.components.LineSeries
import com.aicryptotrader.app.ui.components.SectionCard
import com.aicryptotrader.app.ui.components.StaleBanner
import com.aicryptotrader.app.ui.components.StatusDot
import com.aicryptotrader.app.ui.components.TimeframeSelector
import com.aicryptotrader.app.ui.components.errorText
import com.aicryptotrader.app.ui.format.Fmt
import com.aicryptotrader.app.ui.theme.NumberStyle
import com.aicryptotrader.app.ui.theme.TradingTheme

@Composable
fun AnalysisScreen(viewModel: AnalysisViewModel, contentPadding: PaddingValues) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val connection by viewModel.connection.collectAsStateWithLifecycle()
    val symbols by viewModel.symbols.collectAsStateWithLifecycle()
    val colors = TradingTheme.colors
    val viewport = remember(state.symbol, state.timeframe) { ChartViewport() }
    val candles = state.series?.candles.orEmpty()
    val ind = state.indicators
    val times = remember(candles) { candles.map { it.time } }

    Column(
        Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .verticalScroll(rememberScrollState())
            .padding(12.dp)
            .testTag("analysis_screen"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ConnectionBanner(connection, onRetry = viewModel::refresh)
        state.series?.takeIf { it.fromCache }?.let { StaleBanner(it.fetchedAt) }
        ChipRow(symbols, state.symbol, viewModel::setSymbol, tagPrefix = "sym_")
        TimeframeSelector(state.timeframe, viewModel::setTimeframe)

        if (candles.isEmpty() || ind == null) {
            Box(Modifier.fillMaxWidth().height(240.dp), contentAlignment = Alignment.Center) {
                if (state.loading) CircularProgressIndicator()
                else Text(state.error?.let { errorText(it) } ?: stringResource(R.string.err_no_data))
            }
            return@Column
        }

        SummaryCard(ind, candles.last().close)

        // Price + EMA + Bollinger
        SectionCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.price_chart), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                FilterChip(state.showEma, onClick = viewModel::toggleEma, label = { Text("EMA") }, modifier = Modifier.testTag("toggle_ema"))
                Spacer(Modifier.width(6.dp))
                FilterChip(state.showBollinger, onClick = viewModel::toggleBollinger, label = { Text("BB") }, modifier = Modifier.testTag("toggle_bb"))
            }
            Legend(
                buildList {
                    if (state.showEma) {
                        add("EMA 20" to colors.ema20); add("EMA 50" to colors.ema50); add("EMA 200" to colors.ema200)
                    }
                    if (state.showBollinger) add("BB (20, 2)" to colors.bollinger)
                },
            )
            CandlestickChart(
                candles = candles,
                viewport = viewport,
                modifier = Modifier.fillMaxWidth().height(300.dp),
                overlays = if (state.showEma) listOf(
                    LineSeries(ind.ema20, colors.ema20),
                    LineSeries(ind.ema50, colors.ema50),
                    LineSeries(ind.ema200, colors.ema200),
                ) else emptyList(),
                band = if (state.showBollinger) ind.bollinger.upper to ind.bollinger.lower else null,
                intraday = state.timeframe != Timeframe.D1,
            )
        }

        SectionCard(Modifier.fillMaxWidth()) {
            Text("RSI (14)", style = MaterialTheme.typography.titleSmall)
            IndicatorChart(
                times = times,
                series = listOf(LineSeries(ind.rsi14, colors.neutral)),
                viewport = viewport,
                modifier = Modifier.fillMaxWidth().height(120.dp),
                fixedRange = 0.0..100.0,
                guides = listOf(30.0, 70.0),
                tag = "rsi_chart",
            )
        }

        SectionCard(Modifier.fillMaxWidth()) {
            Text("MACD (12, 26, 9)", style = MaterialTheme.typography.titleSmall)
            Legend(listOf("MACD" to colors.neutral, stringResource(R.string.signal) to colors.warning))
            IndicatorChart(
                times = times,
                series = listOf(LineSeries(ind.macd.macd, colors.neutral), LineSeries(ind.macd.signal, colors.warning)),
                histogram = ind.macd.histogram,
                viewport = viewport,
                modifier = Modifier.fillMaxWidth().height(140.dp),
                guides = listOf(0.0),
                decimals = if (candles.last().close >= 100) 2 else 4,
                tag = "macd_chart",
            )
        }

        Text(
            stringResource(R.string.analysis_disclaimer),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Legend(items: List<Pair<String, Color>>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(vertical = 4.dp)) {
        items.forEach { (label, color) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(color, Modifier.size(8.dp))
                Spacer(Modifier.width(4.dp))
                Text(label, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun SummaryCard(ind: IndicatorSet, price: Double) {
    val c = TradingTheme.colors
    val rsi = ind.rsi14.lastOrNull()
    val macd = ind.macd.macd.lastOrNull()
    val signal = ind.macd.signal.lastOrNull()
    val hist = ind.macd.histogram.lastOrNull()
    val ema20 = ind.ema20.lastOrNull()
    val ema50 = ind.ema50.lastOrNull()
    val ema200 = ind.ema200.lastOrNull()
    val up = ind.bollinger.upper.lastOrNull()
    val mid = ind.bollinger.middle.lastOrNull()
    val lo = ind.bollinger.lower.lastOrNull()

    SectionCard(Modifier.fillMaxWidth().testTag("indicator_summary")) {
        Text(stringResource(R.string.indicator_summary), style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(6.dp))
        SummaryRow(
            "RSI (14)", rsi?.let { Fmt.number(it) },
            when {
                rsi == null -> null
                rsi >= 70 -> stringResource(R.string.rsi_overbought) to c.down
                rsi <= 30 -> stringResource(R.string.rsi_oversold) to c.up
                else -> stringResource(R.string.neutral) to c.neutral
            },
        )
        SummaryRow(
            "MACD", if (macd != null && signal != null) "${Fmt.number(macd, 4)} / ${Fmt.number(signal, 4)}" else null,
            hist?.let { if (it >= 0) stringResource(R.string.momentum_up) to c.up else stringResource(R.string.momentum_down) to c.down },
        )
        SummaryRow("EMA 20", ema20?.let { Fmt.price(it) }, ema20?.let { aboveBelow(price, it) })
        SummaryRow("EMA 50", ema50?.let { Fmt.price(it) }, ema50?.let { aboveBelow(price, it) })
        SummaryRow("EMA 200", ema200?.let { Fmt.price(it) }, ema200?.let { aboveBelow(price, it) })
        SummaryRow(
            stringResource(R.string.bollinger),
            if (up != null && mid != null && lo != null) "${Fmt.price(lo)} · ${Fmt.price(mid)} · ${Fmt.price(up)}" else null,
            if (up != null && lo != null && up > lo) {
                val pctB = (price - lo) / (up - lo) * 100
                "%B ${Fmt.number(pctB, 0)}" to when {
                    pctB >= 100 -> c.down
                    pctB <= 0 -> c.up
                    else -> c.neutral
                }
            } else null,
        )
    }
}

@Composable
private fun aboveBelow(price: Double, level: Double): Pair<String, Color> =
    if (price >= level) stringResource(R.string.price_above) to TradingTheme.colors.up
    else stringResource(R.string.price_below) to TradingTheme.colors.down

@Composable
private fun SummaryRow(label: String, value: String?, verdict: Pair<String, Color>?) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(92.dp))
        Text(
            value ?: stringResource(R.string.not_enough_data),
            style = MaterialTheme.typography.bodySmall.merge(NumberStyle),
            modifier = Modifier.weight(1f),
            fontWeight = FontWeight.Medium,
        )
        verdict?.let { (t, col) -> Text(t, style = MaterialTheme.typography.labelMedium, color = col) }
    }
}
