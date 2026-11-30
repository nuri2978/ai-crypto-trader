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
import com.aicryptotrader.app.data.local.SignalStateEntity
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
                state = states[symbol],
                progress = ui.training[symbol],
                error = ui.trainErrors[symbol]?.let { errorText(it) },
                onTrain = { viewModel.train(symbol) },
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
                        Text(e.symbol, style = MaterialTheme.typography.bodyMedium)
                        Text(Fmt.dateTime(e.createdAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
    state: SignalStateEntity?,
    progress: Float?,
    error: String?,
    onTrain: () -> Unit,
) {
    val base = symbol.substringBefore('/')
    SectionCard(Modifier.fillMaxWidth().testTag("signal_card_$base")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(coinName(base), style = MaterialTheme.typography.titleMedium)
                Text(symbol + " · 1s", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (report != null && state != null) {
                Column(horizontalAlignment = Alignment.End) {
                    SignalBadge(runCatching { Signal.valueOf(state.signal) }.getOrDefault(Signal.HOLD), Modifier.testTag("signal_badge_$base"))
                    Text(
                        stringResource(R.string.prob_up, Fmt.number(state.probability * 100, 1)),
                        style = MaterialTheme.typography.labelSmall.merge(NumberStyle),
                    )
                }
            }
        }
        if (progress != null) {
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.training_progress, (progress * 100).toInt()), style = MaterialTheme.typography.bodySmall)
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().testTag("train_progress_$base"))
        }
        error?.let { Text(it, color = TradingTheme.colors.down, style = MaterialTheme.typography.bodySmall) }

        if (report == null) {
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.no_model), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            val bt = report.backtest
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                LabelValue(stringResource(R.string.test_accuracy), Fmt.number(report.testAccuracyPct, 1) + "%")
                LabelValue(stringResource(R.string.baseline), Fmt.number(report.baselineAccuracyPct, 1) + "%")
                LabelValue("AUC", Fmt.number(report.testAuc, 3))
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                LabelValue(stringResource(R.string.bt_strategy), Fmt.percent(bt.strategyReturnPct), valueColor = changeColor(bt.strategyReturnPct))
                LabelValue(stringResource(R.string.bt_buyhold), Fmt.percent(bt.buyHoldReturnPct), valueColor = changeColor(bt.buyHoldReturnPct))
                LabelValue(stringResource(R.string.bt_trades), "${bt.trades} · %${Fmt.number(bt.winRatePct, 0)}")
            }
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.bt_drawdown, Fmt.number(bt.maxDrawdownPct, 1), Fmt.number(bt.exposurePct, 0)),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val weak = bt.strategyReturnPct <= bt.buyHoldReturnPct || report.testAccuracyPct <= report.baselineAccuracyPct + 1 || report.testAuc < 0.53
            Text(
                stringResource(if (weak) R.string.model_weak else R.string.model_ok),
                style = MaterialTheme.typography.bodySmall,
                color = if (weak) TradingTheme.colors.warning else TradingTheme.colors.up,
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
        }
        Spacer(Modifier.height(6.dp))
        OutlinedButton(onClick = onTrain, enabled = progress == null, modifier = Modifier.testTag("train_$base")) {
            Text(stringResource(if (report == null) R.string.train else R.string.retrain))
        }
    }
}
