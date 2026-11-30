package com.aicryptotrader.app.ui.portfolio

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicryptotrader.app.R
import com.aicryptotrader.app.data.PortfolioRepository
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
fun PortfolioScreen(viewModel: PortfolioViewModel, contentPadding: PaddingValues) {
    val wallet by viewModel.wallet.collectAsStateWithLifecycle()
    val positions by viewModel.positions.collectAsStateWithLifecycle()
    val trades by viewModel.trades.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val colors = TradingTheme.colors
    var showReset by remember { mutableStateOf(false) }

    val cash = wallet?.cash ?: 0.0
    val initial = wallet?.initialBalance ?: PortfolioRepository.DEFAULT_BALANCE
    val positionsValue = positions.sumOf { p -> p.quantity * (ui.prices[p.symbol] ?: p.avgPrice) }
    val total = cash + positionsValue
    val pnl = total - initial

    Column(
        Modifier.fillMaxSize().padding(contentPadding).verticalScroll(rememberScrollState()).padding(12.dp).testTag("portfolio_screen"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionCard(Modifier.fillMaxWidth().testTag("portfolio_summary")) {
            Text(stringResource(R.string.virtual_portfolio), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.virtual_note), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            Text(
                Fmt.number(total) + " USDT",
                style = MaterialTheme.typography.headlineSmall.merge(NumberStyle), fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("total_value"),
            )
            Text(
                (if (pnl >= 0) "+" else "") + Fmt.number(pnl) + " USDT (" + Fmt.percent(pnl / initial * 100) + ")",
                color = changeColor(pnl), style = MaterialTheme.typography.bodyMedium.merge(NumberStyle),
            )
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                LabelValue(stringResource(R.string.cash), Fmt.number(cash), Modifier.testTag("cash_value"))
                LabelValue(stringResource(R.string.in_positions), Fmt.number(positionsValue))
                LabelValue(stringResource(R.string.initial_balance), Fmt.number(initial))
            }
            TextButton(onClick = { showReset = true }, modifier = Modifier.testTag("reset_button")) { Text(stringResource(R.string.reset_portfolio)) }
        }

        SectionCard(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.new_order), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            ChipRow(viewModel.symbols, ui.selected, viewModel::select, tagPrefix = "pf_")
            val price = ui.prices[ui.selected]
            Text(
                stringResource(R.string.market_price, price?.let { Fmt.usd(it) } ?: "—"),
                style = MaterialTheme.typography.bodyMedium.merge(NumberStyle), modifier = Modifier.padding(vertical = 6.dp),
            )
            ui.priceError?.let { Text(errorText(it), color = colors.down, style = MaterialTheme.typography.bodySmall) }
            OutlinedTextField(
                value = ui.amount,
                onValueChange = viewModel::setAmount,
                label = { Text(stringResource(R.string.amount_usdt)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth().testTag("amount_field"),
            )
            ChipRow(listOf("10%", "25%", "50%", "100%"), "", { viewModel.setAmountPct(it.removeSuffix("%").toInt()) }, tagPrefix = "amt_")
            Spacer(Modifier.height(6.dp))
            Button(
                onClick = viewModel::buy, enabled = price != null,
                colors = ButtonDefaults.buttonColors(containerColor = colors.up),
                modifier = Modifier.fillMaxWidth().testTag("buy_button"),
            ) { Text(stringResource(R.string.buy_coin, ui.selected.substringBefore('/'))) }
            val pos = positions.firstOrNull { it.symbol == ui.selected }
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                listOf(0.25 to "25%", 0.5 to "50%", 1.0 to "100%").forEach { (f, l) ->
                    OutlinedButton(
                        onClick = { viewModel.sell(f) }, enabled = price != null && pos != null,
                        modifier = Modifier.weight(1f).testTag("sell_${l.removeSuffix("%")}"),
                    ) { Text(stringResource(R.string.sell_pct, l), color = if (pos != null) colors.down else Color.Unspecified) }
                }
            }
            when (val f = ui.feedback) {
                is OrderFeedback.Done -> Text(
                    stringResource(
                        if (f.trade.side == "BUY") R.string.order_bought else R.string.order_sold,
                        Fmt.number(f.trade.quantity, 6), f.trade.symbol.substringBefore('/'), Fmt.usd(f.trade.price), Fmt.number(f.trade.fee, 2),
                    ),
                    color = colors.neutral, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("order_done"),
                )
                is OrderFeedback.Rejected -> Text(
                    stringResource(
                        when (f.reason) {
                            PortfolioRepository.Reason.INSUFFICIENT_CASH -> R.string.reject_cash
                            PortfolioRepository.Reason.NO_POSITION -> R.string.reject_position
                            PortfolioRepository.Reason.INVALID_PRICE -> R.string.reject_price
                            PortfolioRepository.Reason.INVALID_AMOUNT -> R.string.reject_amount
                        },
                    ),
                    color = colors.down, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("order_rejected"),
                )
                null -> Unit
            }
        }

        SectionCard(Modifier.fillMaxWidth().testTag("positions_card")) {
            Text(stringResource(R.string.positions), style = MaterialTheme.typography.titleMedium)
            if (positions.isEmpty()) Text(stringResource(R.string.no_positions), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            positions.forEach { p ->
                val now = ui.prices[p.symbol]
                val value = p.quantity * (now ?: p.avgPrice)
                val upnl = now?.let { (it - p.avgPrice) * p.quantity }
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("position_${p.symbol.substringBefore('/')}"), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(coinName(p.symbol.substringBefore('/')), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            Fmt.number(p.quantity, 6) + " · " + stringResource(R.string.avg_cost, Fmt.usd(p.avgPrice)),
                            style = MaterialTheme.typography.labelSmall.merge(NumberStyle), color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(Fmt.number(value) + " USDT", style = MaterialTheme.typography.bodyMedium.merge(NumberStyle))
                        upnl?.let {
                            Text(
                                (if (it >= 0) "+" else "") + Fmt.number(it) + " (" + Fmt.percent((now!! / p.avgPrice - 1) * 100) + ")",
                                color = changeColor(it), style = MaterialTheme.typography.labelSmall.merge(NumberStyle),
                            )
                        }
                    }
                }
            }
        }

        SectionCard(Modifier.fillMaxWidth()) {
            val auto = settings?.autoTrade ?: false
            val pct = settings?.autoTradePct ?: 25
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.auto_trade), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.auto_trade_desc, pct), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(8.dp))
                Switch(checked = auto, onCheckedChange = { viewModel.setAutoTrade(it, pct) }, modifier = Modifier.testTag("auto_trade_switch"))
            }
            if (auto) ChipRow(listOf("10%", "25%", "50%", "100%"), "$pct%", { viewModel.setAutoTrade(true, it.removeSuffix("%").toInt()) }, tagPrefix = "autopct_")
        }

        SectionCard(Modifier.fillMaxWidth().testTag("trade_history")) {
            Text(stringResource(R.string.trade_history), style = MaterialTheme.typography.titleMedium)
            if (trades.isEmpty()) Text(stringResource(R.string.no_trades), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            trades.forEachIndexed { i, t ->
                if (i > 0) HorizontalDivider()
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(if (t.side == "BUY") R.string.side_buy else R.string.side_sell) + " · " + t.symbol +
                                if (t.source == "AUTO") " · " + stringResource(R.string.auto_short) else "",
                            color = if (t.side == "BUY") colors.up else colors.down, style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(Fmt.dateTime(t.time), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(Fmt.number(t.quantity, 6) + " @ " + Fmt.price(t.price), style = MaterialTheme.typography.labelMedium.merge(NumberStyle))
                        if (t.side == "SELL") Text(
                            (if (t.realizedPnl >= 0) "+" else "") + Fmt.number(t.realizedPnl) + " USDT",
                            color = changeColor(t.realizedPnl), style = MaterialTheme.typography.labelSmall.merge(NumberStyle),
                        ) else Text(stringResource(R.string.fee_short, Fmt.number(t.fee)), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }

    if (showReset) {
        var balance by remember { mutableStateOf("10000") }
        val value = balance.replace(',', '.').toDoubleOrNull()
        AlertDialog(
            onDismissRequest = { showReset = false },
            title = { Text(stringResource(R.string.reset_portfolio)) },
            text = {
                Column {
                    Text(stringResource(R.string.reset_warning))
                    OutlinedTextField(
                        value = balance, onValueChange = { balance = it.filter { c -> c.isDigit() || c == '.' || c == ',' }.take(12) },
                        label = { Text(stringResource(R.string.start_balance)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.testTag("reset_balance_field"),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = value != null && value >= PortfolioRepository.MIN_ORDER_USDT,
                    onClick = { viewModel.reset(value!!); showReset = false },
                    modifier = Modifier.testTag("reset_confirm"),
                ) { Text(stringResource(R.string.reset)) }
            },
            dismissButton = { TextButton(onClick = { showReset = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
