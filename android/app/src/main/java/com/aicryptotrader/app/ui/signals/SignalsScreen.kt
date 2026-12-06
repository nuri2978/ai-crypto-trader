package com.aicryptotrader.app.ui.signals

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicryptotrader.app.R
import com.aicryptotrader.app.data.settings.ExitPref
import com.aicryptotrader.app.domain.strategy.ExitSuggestion
import com.aicryptotrader.app.domain.strategy.StrategyId
import com.aicryptotrader.app.ui.components.LineSeries
import com.aicryptotrader.app.ui.components.SimpleLineChart
import com.aicryptotrader.app.domain.ml.ModelReport
import com.aicryptotrader.app.domain.ml.Signal
import com.aicryptotrader.app.ui.components.ChipRow
import com.aicryptotrader.app.ui.components.LabelValue
import com.aicryptotrader.app.ui.components.SectionCard
import com.aicryptotrader.app.ui.components.changeColor
import com.aicryptotrader.app.ui.components.errorText
import com.aicryptotrader.app.ui.dashboard.coinName
import com.aicryptotrader.app.ui.format.Fmt
import com.aicryptotrader.app.ui.theme.NumberStyle
import com.aicryptotrader.app.ui.theme.TradingTheme

@Composable
fun signalLabel(s: Signal): Pair<String, Color> = when (s) {
    Signal.BUY -> stringResource(R.string.signal_buy) to TradingTheme.colors.up
    Signal.SELL -> stringResource(R.string.signal_sell) to TradingTheme.colors.down
    Signal.HOLD -> stringResource(R.string.signal_hold) to TradingTheme.colors.neutral
}

@Composable
private fun SignalBadge(s: Signal, modifier: Modifier = Modifier) {
    val (label, color) = signalLabel(s)
    Box(modifier.clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = 0.16f)).padding(horizontal = 10.dp, vertical = 4.dp)) {
        Text(label, color = color, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
fun SignalsScreen(viewModel: SignalsViewModel, contentPadding: PaddingValues) {
    val models by viewModel.models.collectAsStateWithLifecycle()
    val states by viewModel.states.collectAsStateWithLifecycle()
    val events by viewModel.events.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val held by viewModel.held.collectAsStateWithLifecycle()
    val waiting by viewModel.waiting.collectAsStateWithLifecycle()

    Column(
        Modifier.fillMaxSize().padding(contentPadding).verticalScroll(rememberScrollState()).padding(12.dp).testTag("signals_screen"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionCard(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.signals_title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(stringResource(R.string.signals_intro), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.training_period), style = MaterialTheme.typography.labelLarge)
            val periods = listOf(6 to R.string.months_6, 12 to R.string.years_1, 24 to R.string.years_2, 36 to R.string.years_3)
            val labels = periods.map { stringResource(it.second) }
            val current = periods.indexOfFirst { it.first == (settings?.trainingMonths ?: 24) }.coerceAtLeast(0)
            ChipRow(labels, labels[current], { l -> viewModel.setTrainingMonths(periods[labels.indexOf(l)].first) }, tagPrefix = "period_")
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = viewModel::trainAll, enabled = ui.training.isEmpty(), modifier = Modifier.testTag("train_all")) {
                    Text(stringResource(R.string.train_all))
                }
                OutlinedButton(onClick = viewModel::checkNow, enabled = !ui.checking && models.isNotEmpty(), modifier = Modifier.testTag("check_now")) {
                    Text(stringResource(if (ui.checking) R.string.checking else R.string.check_now))
                }
            }
            ui.checkError?.let { Text(errorText(it), color = TradingTheme.colors.down, style = MaterialTheme.typography.bodySmall) }
        }

        viewModel.symbols.forEach { symbol ->
            CoinSignalCard(
                symbol = symbol,
                report = models[symbol],
                preview = ui.previews[symbol],
                override = settings?.strategyOverrides?.get(symbol),
                progress = ui.training[symbol],
                error = ui.trainErrors[symbol]?.let { errorText(it) },
                onTrain = { viewModel.train(symbol) },
                onStrategy = { viewModel.setStrategy(symbol, it) },
                onApplyExit = { tp, sl, tr -> viewModel.applyExit(symbol, tp, sl, tr) },
                appliedExit = settings?.exitFor(symbol),
                botHolds = symbol in held,
                waitingBuyAt = waiting[symbol]?.let { it.triggerPrice * (1 + it.percent / 100) },
                autoTrade = settings?.autoTrade ?: false,
            )
        }

        SectionCard(Modifier.fillMaxWidth().testTag("signal_history")) {
            Text(stringResource(R.string.signal_history), style = MaterialTheme.typography.titleSmall)
            if (events.isEmpty()) {
                Text(stringResource(R.string.no_signals_yet), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            events.forEach { e ->
                val sig = runCatching { Signal.valueOf(e.signal) }.getOrDefault(Signal.HOLD)
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    SignalBadge(sig)
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        val title = runCatching { StrategyId.valueOf(e.strategy).title }.getOrDefault(e.strategy)
                        Text(e.symbol + " · " + title, style = MaterialTheme.typography.bodyMedium)
                        Text(Fmt.dateTime(e.createdAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (e.reason.isNotBlank()) {
                            Text(e.reason.lines().take(2).joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(Fmt.usd(e.price), style = MaterialTheme.typography.bodyMedium.merge(NumberStyle))
                        Text("p=" + Fmt.number(e.probability * 100, 0) + "%", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        Text(stringResource(R.string.signals_disclaimer), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun CoinSignalCard(
    symbol: String,
    report: ModelReport?,
    preview: StrategyPreview?,
    override: String?,
    progress: Float?,
    error: String?,
    onTrain: () -> Unit,
    onStrategy: (StrategyId?) -> Unit,
    onApplyExit: (Double, Double, Double) -> Unit,
    appliedExit: ExitPref?,
    botHolds: Boolean,
    waitingBuyAt: Double?,
    autoTrade: Boolean,
) {
    val base = symbol.substringBefore('/')
    val colors = TradingTheme.colors
    SectionCard(Modifier.fillMaxWidth().testTag("signal_card_$base")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(coinName(base), style = MaterialTheme.typography.titleMedium)
                Text(symbol + " · 1s" + (preview?.let { " · " + it.strategy.title } ?: ""), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (report != null && preview != null) {
                Column(horizontalAlignment = Alignment.End) {
                    val (label, color) = if (preview.long) stringResource(R.string.stance_long) to colors.up else stringResource(R.string.stance_flat) to colors.neutral
                    Box(
                        Modifier.clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = 0.16f)).padding(horizontal = 10.dp, vertical = 4.dp)
                            .testTag("signal_badge_$base"),
                    ) { Text(label, color = color, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge) }
                    Text(stringResource(R.string.prob_up, Fmt.number(preview.probability * 100, 1)), style = MaterialTheme.typography.labelSmall.merge(NumberStyle))
                }
            }
        }
        if (report != null && preview != null) {
            val (text, col) = when {
                botHolds -> stringResource(R.string.bot_holds, base) to colors.up
                waitingBuyAt != null && autoTrade -> stringResource(R.string.bot_confirm_waiting, Fmt.price(waitingBuyAt)) to colors.warning
                !autoTrade -> stringResource(R.string.bot_auto_off) to colors.warning
                preview.long -> stringResource(R.string.bot_will_buy) to colors.neutral
                else -> stringResource(R.string.bot_waiting) to colors.neutral
            }
            Text(text, color = col, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp).testTag("bot_status_$base"))
        }
        if (progress != null) {
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.training_progress, (progress * 100).toInt()), style = MaterialTheme.typography.bodySmall)
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().testTag("train_progress_$base"))
        }
        error?.let { Text(it, color = colors.down, style = MaterialTheme.typography.bodySmall) }

        if (report == null) {
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.no_model), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            // ---- why ----
            if (preview != null && preview.reasons.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Column(Modifier.testTag("reasons_$base")) {
                    Text(stringResource(R.string.why_now), style = MaterialTheme.typography.labelLarge)
                    preview.reasons.forEach { r ->
                        val c = when { r.direction > 0 -> colors.up; r.direction < 0 -> colors.down; else -> colors.neutral }
                        Text((if (r.direction > 0) "▲ " else if (r.direction < 0) "▼ " else "• ") + r.text, color = c, style = MaterialTheme.typography.bodySmall.merge(NumberStyle))
                    }
                }
            }

            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            if (report.strategies.isEmpty()) {
                Text(stringResource(R.string.retrain_for_comparison), style = MaterialTheme.typography.bodySmall, color = colors.warning)
            } else {
                StrategyComparison(report, preview?.strategy ?: report.selected, override, onStrategy)
                report.exit?.let { ex -> ExitSuggestionView(ex, appliedExit, onApplyExit, base) }
            }

            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text(stringResource(R.string.ml_model_stats), style = MaterialTheme.typography.labelLarge)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                LabelValue(stringResource(R.string.test_accuracy), Fmt.number(report.testAccuracyPct, 1) + "%")
                LabelValue(stringResource(R.string.baseline), Fmt.number(report.baselineAccuracyPct, 1) + "%")
                LabelValue("AUC", Fmt.number(report.testAuc, 3))
            }
            val bt = report.backtest
            val weak = bt.strategyReturnPct <= bt.buyHoldReturnPct || report.testAccuracyPct <= report.baselineAccuracyPct + 1 || report.testAuc < 0.53
            Text(
                stringResource(if (weak) R.string.model_weak else R.string.model_ok),
                style = MaterialTheme.typography.bodySmall,
                color = if (weak) colors.warning else colors.up,
                modifier = Modifier.padding(top = 4.dp).testTag("model_verdict_$base"),
            )
            Text(
                stringResource(
                    R.string.model_meta, report.exchange, Fmt.dateTime(report.historyFrom), Fmt.dateTime(report.historyTo),
                    report.trainRows, report.testRows, Fmt.dateTime(report.trainedAt),
                ),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            if (report.testFrom > 0) {
                Text(
                    stringResource(R.string.periods, Fmt.dateTime(report.validationFrom), Fmt.dateTime(report.testFrom)),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        OutlinedButton(onClick = onTrain, enabled = progress == null, modifier = Modifier.testTag("train_$base")) {
            Text(stringResource(if (report == null) R.string.train else R.string.retrain))
        }
    }
}

@Composable
private fun StrategyComparison(report: ModelReport, active: StrategyId, override: String?, onStrategy: (StrategyId?) -> Unit) {
    val colors = TradingTheme.colors
    val bh = report.strategies.firstOrNull { it.id == StrategyId.BUY_HOLD }?.test?.returnPct
    Text(stringResource(R.string.strategy_comparison), style = MaterialTheme.typography.titleSmall)
    Text(stringResource(R.string.strategy_comparison_desc), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Text(stringResource(R.string.col_strategy), style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(2.2f))
        Text(stringResource(R.string.col_test), style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
        Text("Sharpe", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(0.8f))
        Text(stringResource(R.string.col_trades), style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(0.8f))
        Text(stringResource(R.string.col_dd), style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(0.9f))
    }
    report.strategies.sortedByDescending { it.test.returnPct }.forEach { r ->
        val isActive = r.id == active
        val beats = bh != null && r.id != StrategyId.BUY_HOLD && r.test.returnPct > bh
        Row(
            Modifier.fillMaxWidth()
                .background(if (isActive) colors.neutral.copy(alpha = 0.12f) else Color.Transparent, RoundedCornerShape(4.dp))
                .padding(vertical = 3.dp)
                .testTag("strategy_row_${r.id.name}"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                (if (r.id == report.selected) "★ " else "") + r.id.title,
                style = MaterialTheme.typography.labelMedium, fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier.weight(2.2f),
            )
            Text(Fmt.percent(r.test.returnPct), color = if (beats) colors.up else changeColor(r.test.returnPct), style = MaterialTheme.typography.labelMedium.merge(NumberStyle), modifier = Modifier.weight(1f))
            Text(Fmt.number(r.test.sharpe, 2), style = MaterialTheme.typography.labelMedium.merge(NumberStyle), modifier = Modifier.weight(0.8f))
            Text(r.test.trades.toString(), style = MaterialTheme.typography.labelMedium.merge(NumberStyle), modifier = Modifier.weight(0.8f))
            Text("−%" + Fmt.number(r.test.maxDrawdownPct, 0), style = MaterialTheme.typography.labelMedium.merge(NumberStyle), modifier = Modifier.weight(0.9f))
        }
    }
    // Test-period equity curves: bot strategy vs ML vs buy & hold.
    val curves = listOfNotNull(
        report.strategies.firstOrNull { it.id == active }?.let { LineSeries(it.test.equityCurve, colors.up, 2f) },
        report.strategies.firstOrNull { it.id == StrategyId.ML && active != StrategyId.ML }?.let { LineSeries(it.test.equityCurve, colors.ema200, 1.5f) },
        report.strategies.firstOrNull { it.id == StrategyId.BUY_HOLD }?.let { LineSeries(it.test.equityCurve, colors.axisText, 1.5f) },
    )
    if (curves.isNotEmpty()) {
        Spacer(Modifier.height(6.dp))
        SimpleLineChart(curves, Modifier.fillMaxWidth().height(120.dp), baseline = 1.0, label = { Fmt.percent((it - 1) * 100) })
        Text(stringResource(R.string.curve_legend, active.title), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Spacer(Modifier.height(6.dp))
    Text(stringResource(R.string.bot_strategy), style = MaterialTheme.typography.labelLarge)
    val auto = stringResource(R.string.strategy_auto, report.selected.title)
    val options = listOf(auto) + StrategyId.entries.filter { it.selectable }.map { it.title }
    val current = override?.let { o -> runCatching { StrategyId.valueOf(o).title }.getOrNull() } ?: auto
    ChipRow(options, current, { label -> onStrategy(StrategyId.entries.firstOrNull { it.title == label }) }, tagPrefix = "strat_${report.symbol.substringBefore('/')}_")
    Text(StrategyId.entries.first { it == active }.description, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ExitSuggestionView(ex: ExitSuggestion, applied: ExitPref?, onApply: (Double, Double, Double) -> Unit, base: String) {
    val colors = TradingTheme.colors
    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    Column(Modifier.testTag("exit_suggestion_$base")) {
        Text(stringResource(R.string.exit_suggestion_title), style = MaterialTheme.typography.titleSmall)
        val tp = if (ex.takeProfitPct > 0) "+%" + Fmt.number(ex.takeProfitPct, 0) else stringResource(R.string.none)
        val sl = if (ex.stopLossPct > 0) "−%" + Fmt.number(ex.stopLossPct, 0) else stringResource(R.string.none)
        val trail = if (ex.takeProfitPct > 0 && ex.trailPct > 0) " · " + stringResource(R.string.trail_short, Fmt.number(ex.trailPct, 0)) else ""
        Text(stringResource(R.string.exit_suggestion, tp, sl) + trail, style = MaterialTheme.typography.bodyMedium.merge(NumberStyle), fontWeight = FontWeight.SemiBold)
        val better = ex.test.returnPct > ex.testWithoutExits.returnPct
        Text(
            stringResource(R.string.exit_suggestion_result, Fmt.percent(ex.test.returnPct), Fmt.percent(ex.testWithoutExits.returnPct), ex.test.trades, Fmt.number(ex.test.winRatePct, 0)),
            style = MaterialTheme.typography.labelSmall.merge(NumberStyle), color = if (better) colors.up else colors.warning,
        )
        ex.testImmediate?.let { imm ->
            val wins = ex.test.returnPct > imm.returnPct
            Text(
                stringResource(
                    R.string.exit_vs_immediate,
                    if (ex.confirmPct > 0) "%" + Fmt.number(ex.confirmPct, 1) else stringResource(R.string.off_short),
                    Fmt.percent(ex.test.returnPct), Fmt.percent(imm.returnPct),
                ),
                style = MaterialTheme.typography.labelSmall.merge(NumberStyle), color = if (wins) colors.up else colors.warning,
                modifier = Modifier.testTag("exit_vs_immediate_$base"),
            )
        }
        val isApplied = applied != null && applied.takeProfitPct == ex.takeProfitPct.takeIf { it > 0 } &&
            applied.stopLossPct == ex.stopLossPct.takeIf { it > 0 } && (ex.takeProfitPct <= 0 || applied.effectiveTrail == ex.trailPct)
        TextButton(onClick = { onApply(ex.takeProfitPct, ex.stopLossPct, ex.trailPct) }, enabled = !isApplied, modifier = Modifier.testTag("apply_exit_$base")) {
            Text(stringResource(if (isApplied) R.string.exit_applied else R.string.apply_exit))
        }
    }
}
