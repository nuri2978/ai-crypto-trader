package com.aicryptotrader.app.ui.portfolio

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import com.aicryptotrader.app.data.OrderRepository
import com.aicryptotrader.app.data.OrderType
import com.aicryptotrader.app.data.PortfolioRepository
import com.aicryptotrader.app.data.engine.OrderBook
import com.aicryptotrader.app.data.local.PendingOrderEntity
import com.aicryptotrader.app.data.local.PositionEntity
import com.aicryptotrader.app.ui.components.CandlestickChart
import com.aicryptotrader.app.ui.components.ChangeBadge
import com.aicryptotrader.app.ui.components.ChartViewport
import com.aicryptotrader.app.data.settings.ExitPref
import com.aicryptotrader.app.data.settings.AppSettings
import com.aicryptotrader.app.ui.components.ChipRow
import com.aicryptotrader.app.ui.components.LabelValue
import com.aicryptotrader.app.ui.components.LineSeries
import com.aicryptotrader.app.ui.components.SectionCard
import com.aicryptotrader.app.ui.components.SimpleLineChart
import com.aicryptotrader.app.ui.components.changeColor
import com.aicryptotrader.app.ui.components.errorText
import com.aicryptotrader.app.ui.dashboard.coinName
import com.aicryptotrader.app.ui.format.Fmt
import com.aicryptotrader.app.ui.theme.NumberStyle
import com.aicryptotrader.app.ui.theme.TradingTheme

private fun signed(v: Double) = (if (v >= 0) "+" else "") + Fmt.number(v)

@Composable
private fun orderTypeLabel(type: String) = stringResource(
    when (type) {
        OrderType.LIMIT_BUY.name -> R.string.order_limit_buy
        OrderType.LIMIT_SELL.name -> R.string.order_limit_sell
        OrderType.STOP_LOSS.name -> R.string.order_stop_loss
        OrderType.CONFIRM_BUY.name -> R.string.order_confirm_buy
        else -> R.string.order_take_profit
    },
)

/** "Kapalı" for 0, otherwise "%1" style chip labels. */
@Composable
private fun pctChip(v: Double) = if (v <= 0) stringResource(R.string.off_short) else "%" + Fmt.number(v, 1)

@Composable
fun PortfolioScreen(viewModel: PortfolioViewModel, contentPadding: PaddingValues) {
    val wallet by viewModel.wallet.collectAsStateWithLifecycle()
    val positions by viewModel.positions.collectAsStateWithLifecycle()
    val trades by viewModel.trades.collectAsStateWithLifecycle()
    val orders by viewModel.orderList.collectAsStateWithLifecycle()
    val snapshots by viewModel.snapshots.collectAsStateWithLifecycle()
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val colors = TradingTheme.colors

    val prices = ui.tickers.mapValues { it.value.lastPrice }
    val cash = wallet?.cash ?: 0.0
    val initial = wallet?.initialBalance ?: PortfolioRepository.DEFAULT_BALANCE
    val positionsValue = positions.sumOf { p -> p.quantity * (prices[p.symbol] ?: p.avgPrice) }
    val total = cash + positionsValue
    val pnl = total - initial
    val openOrders = orders.filter { it.status == OrderRepository.OPEN }
    val position = positions.firstOrNull { it.symbol == ui.selected }

    Column(
        Modifier.fillMaxSize().padding(contentPadding).verticalScroll(rememberScrollState()).padding(12.dp).testTag("portfolio_screen"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // ---------------- summary + performance ----------------
        SectionCard(Modifier.fillMaxWidth().testTag("portfolio_summary")) {
            Text(stringResource(R.string.virtual_portfolio), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.virtual_note), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            Text(Fmt.number(total) + " USDT", style = MaterialTheme.typography.headlineSmall.merge(NumberStyle), fontWeight = FontWeight.Bold, modifier = Modifier.testTag("total_value"))
            Text(signed(pnl) + " USDT (" + Fmt.percent(pnl / initial * 100) + ")", color = changeColor(pnl), style = MaterialTheme.typography.bodyMedium.merge(NumberStyle))
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                LabelValue(stringResource(R.string.cash), Fmt.number(cash), Modifier.testTag("cash_value"))
                LabelValue(stringResource(R.string.in_positions), Fmt.number(positionsValue))
                LabelValue(stringResource(R.string.initial_balance), Fmt.number(initial))
            }
            if (snapshots.size >= 2) {
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.equity_curve), style = MaterialTheme.typography.labelLarge)
                SimpleLineChart(
                    listOf(LineSeries(snapshots.map { it.value } + total, if (total >= initial) colors.up else colors.down, 2f)),
                    Modifier.fillMaxWidth().height(110.dp), baseline = initial, label = { Fmt.number(it, 0) },
                )
            }
            stats?.takeIf { it.trades > 0 }?.let { st ->
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth().testTag("perf_stats"), horizontalArrangement = Arrangement.SpaceBetween) {
                    LabelValue(stringResource(R.string.realized_pnl), signed(st.realizedPnl), valueColor = changeColor(st.realizedPnl))
                    LabelValue(stringResource(R.string.fees_paid), Fmt.number(st.feesPaid))
                    LabelValue(stringResource(R.string.win_rate), "%" + Fmt.number(st.winRatePct, 0) + " · " + st.closedTrades)
                }
                if (st.best != null && st.worst != null) {
                    Text(
                        stringResource(R.string.best_worst, signed(st.best), signed(st.worst)),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            ResetPanel(viewModel)
        }

        // ---------------- market: chart + order book ----------------
        SectionCard(Modifier.fillMaxWidth().testTag("market_card")) {
            ChipRow(viewModel.symbols, ui.selected, viewModel::select, tagPrefix = "pf_")
            val t = ui.tickers[ui.selected]
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                Text(
                    stringResource(R.string.market_price, t?.let { Fmt.usd(it.lastPrice) } ?: "—"),
                    style = MaterialTheme.typography.titleMedium.merge(NumberStyle), modifier = Modifier.weight(1f),
                )
                t?.let { ChangeBadge(it.changePct24h) }
            }
            t?.let {
                Text(
                    stringResource(R.string.range_24h, Fmt.price(it.low24h), Fmt.price(it.high24h), Fmt.compact(it.volume24h) + " " + it.base),
                    style = MaterialTheme.typography.labelSmall.merge(NumberStyle), color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ui.priceError?.let { Text(errorText(it), color = colors.down, style = MaterialTheme.typography.bodySmall) }
            if (ui.candles.isNotEmpty()) {
                val viewport = remember(ui.selected) { ChartViewport(72f) }
                val lines = buildList {
                    position?.let { add(it.avgPrice to colors.neutral) }
                    openOrders.filter { it.symbol == ui.selected }.forEach { o ->
                        val linePx = when {
                            o.type == OrderType.CONFIRM_BUY.name -> o.triggerPrice * (1 + o.percent / 100)
                            o.type == OrderType.TAKE_PROFIT.name && o.peak > 0 -> OrderRepository.trailStop(o.peak, o.trailPct)
                            else -> o.triggerPrice
                        }
                        add(
                            linePx to when (o.type) {
                                OrderType.TAKE_PROFIT.name -> colors.up
                                OrderType.STOP_LOSS.name -> colors.down
                                else -> colors.warning
                            },
                        )
                    }
                }
                CandlestickChart(ui.candles, viewport, Modifier.fillMaxWidth().height(210.dp), priceLines = lines)
                Text(stringResource(R.string.chart_legend_lines), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            OrderBookView(ui.book, ui.bookExchange?.displayName, ui.bookError?.let { errorText(it) })
        }

        // ---------------- order ticket ----------------
        OrderTicket(viewModel, ui, position, cash)

        // ---------------- open / recent orders ----------------
        SectionCard(Modifier.fillMaxWidth().testTag("orders_card")) {
            Text(stringResource(R.string.orders_title), style = MaterialTheme.typography.titleMedium)
            if (orders.isEmpty()) Text(stringResource(R.string.no_orders), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            orders.take(15).forEach { o -> OrderRow(o, prices[o.symbol], onCancel = { viewModel.cancelOrder(o.id) }) }
        }

        // ---------------- positions ----------------
        SectionCard(Modifier.fillMaxWidth().testTag("positions_card")) {
            Text(stringResource(R.string.positions), style = MaterialTheme.typography.titleMedium)
            if (positions.isEmpty()) Text(stringResource(R.string.no_positions), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            positions.forEachIndexed { i, p ->
                if (i > 0) HorizontalDivider()
                PositionDetail(p, prices[p.symbol], total, openOrders.filter { it.symbol == p.symbol })
            }
        }

        // ---------------- bot ----------------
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
            val confirm = settings?.entryConfirmPct ?: AppSettings.DEFAULT_CONFIRM_PCT
            Text(stringResource(R.string.confirm_title), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 6.dp))
            val confirmLabels = AppSettings.CONFIRM_OPTIONS.associateBy { pctChip(it) }
            ChipRow(confirmLabels.keys.toList(), pctChip(confirm), { l -> confirmLabels[l]?.let(viewModel::setEntryConfirm) }, tagPrefix = "confirm_")
            Text(
                if (confirm > 0) stringResource(R.string.confirm_desc, Fmt.number(confirm, 1)) else stringResource(R.string.confirm_off_desc),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("confirm_desc"),
            )
            Spacer(Modifier.height(4.dp))
            viewModel.symbols.forEach { s ->
                val e = settings?.exitFor(s)
                Text(
                    stringResource(
                        R.string.bot_exits_line, s,
                        e?.takeProfitPct?.let { "+%" + Fmt.number(it, 1) } ?: "—",
                        e?.stopLossPct?.let { "−%" + Fmt.number(it, 1) } ?: "—",
                    ) + if (e != null && e.takeProfitPct != null && e.effectiveTrail > 0) " · " + stringResource(R.string.trail_short, Fmt.number(e.effectiveTrail, 1)) else "",
                    style = MaterialTheme.typography.labelSmall.merge(NumberStyle), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("bot_exit_${s.substringBefore('/')}"),
                )
            }
        }

        // ---------------- history ----------------
        SectionCard(Modifier.fillMaxWidth().testTag("trade_history")) {
            Text(stringResource(R.string.trade_history), style = MaterialTheme.typography.titleMedium)
            if (trades.isEmpty()) Text(stringResource(R.string.no_trades), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            trades.forEachIndexed { i, t ->
                if (i > 0) HorizontalDivider()
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        val src = when (t.source) {
                            "AUTO" -> " · " + stringResource(R.string.auto_short)
                            "ORDER" -> " · " + stringResource(R.string.order_short)
                            else -> ""
                        }
                        Text(
                            stringResource(if (t.side == "BUY") R.string.side_buy else R.string.side_sell) + " · " + t.symbol + src,
                            color = if (t.side == "BUY") colors.up else colors.down, style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(Fmt.dateTime(t.time), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(Fmt.number(t.quantity, 6) + " @ " + Fmt.price(t.price), style = MaterialTheme.typography.labelMedium.merge(NumberStyle))
                        Text(Fmt.number(t.quantity * t.price) + " USDT", style = MaterialTheme.typography.labelSmall.merge(NumberStyle))
                        if (t.side == "SELL") {
                            Text(signed(t.realizedPnl) + " USDT", color = changeColor(t.realizedPnl), style = MaterialTheme.typography.labelSmall.merge(NumberStyle))
                        } else {
                            Text(stringResource(R.string.fee_short, Fmt.number(t.fee)), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.ResetPanel(viewModel: PortfolioViewModel) {
    var show by remember { mutableStateOf(false) }
    TextButton(onClick = { show = !show }, modifier = Modifier.testTag("reset_button")) { Text(stringResource(R.string.reset_portfolio)) }
    if (show) {
        var balance by remember { mutableStateOf("10000") }
        val value = balance.replace(',', '.').toDoubleOrNull()
        Text(stringResource(R.string.reset_warning), style = MaterialTheme.typography.bodySmall, color = TradingTheme.colors.warning)
        OutlinedTextField(
            value = balance, onValueChange = { balance = it.filter { c -> c.isDigit() || c == '.' || c == ',' }.take(12) },
            label = { Text(stringResource(R.string.start_balance)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth().testTag("reset_balance_field"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = value != null && value >= PortfolioRepository.MIN_ORDER_USDT,
                onClick = { viewModel.reset(value!!); show = false },
                modifier = Modifier.testTag("reset_confirm"),
            ) { Text(stringResource(R.string.reset)) }
            TextButton(onClick = { show = false }) { Text(stringResource(R.string.cancel)) }
        }
    }
}

@Composable
private fun BookLevelRow(price: Double, qty: Double, maxNotional: Double, color: Color) {
    val frac = (qty * price / maxNotional).toFloat().coerceIn(0.001f, 1f)
    Box(Modifier.fillMaxWidth().height(20.dp)) {
        Row(Modifier.fillMaxSize()) {
            if (frac < 1f) Spacer(Modifier.weight(1f - frac))
            Box(Modifier.weight(frac).fillMaxHeight().background(color.copy(alpha = 0.14f)))
        }
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Text(Fmt.price(price), color = color, style = MaterialTheme.typography.labelMedium.merge(NumberStyle), modifier = Modifier.weight(1f))
            Text(Fmt.number(qty, 4), style = MaterialTheme.typography.labelMedium.merge(NumberStyle), modifier = Modifier.weight(1f))
            Text(Fmt.compact(qty * price), style = MaterialTheme.typography.labelMedium.merge(NumberStyle))
        }
    }
}

/** Top 8 asks (lowest nearest the middle) and bids with relative depth bars. */
@Composable
private fun ColumnScope.OrderBookView(book: OrderBook?, exchange: String?, error: String?) {
    val colors = TradingTheme.colors
    Text(
        stringResource(R.string.order_book) + (exchange?.let { " · $it" } ?: ""),
        style = MaterialTheme.typography.titleSmall, modifier = Modifier.testTag("order_book"),
    )
    if (book == null) {
        Text(error ?: stringResource(R.string.loading_book), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val asks = book.asks.take(8)
    val bids = book.bids.take(8)
    val maxNotional = (asks + bids).maxOfOrNull { it.quantity * it.price } ?: 1.0
    Row(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.book_price), style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
        Text(stringResource(R.string.book_qty), style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
        Text("USDT", style = MaterialTheme.typography.labelSmall)
    }
    asks.reversed().forEach { BookLevelRow(it.price, it.quantity, maxNotional, colors.down) }
    Text(
        stringResource(R.string.spread, book.spreadPct?.let { Fmt.number(it, 4) } ?: "—", book.mid?.let { Fmt.price(it) } ?: "—"),
        style = MaterialTheme.typography.labelSmall.merge(NumberStyle), color = colors.neutral,
        modifier = Modifier.padding(vertical = 2.dp).testTag("spread"),
    )
    bids.forEach { BookLevelRow(it.price, it.quantity, maxNotional, colors.up) }
}

@Composable
private fun OrderTicket(viewModel: PortfolioViewModel, ui: PortfolioUi, position: PositionEntity?, cash: Double) {
    val colors = TradingTheme.colors
    val base = ui.selected.substringBefore('/')
    SectionCard(Modifier.fillMaxWidth().testTag("order_ticket")) {
        Text(stringResource(R.string.new_order), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf(Side.BUY to R.string.side_buy, Side.SELL to R.string.side_sell).forEachIndexed { i, (s, l) ->
                SegmentedButton(
                    selected = ui.side == s, onClick = { viewModel.setSide(s) },
                    shape = SegmentedButtonDefaults.itemShape(i, 2), modifier = Modifier.testTag("side_${s.name}"),
                ) { Text(stringResource(l)) }
            }
        }
        Spacer(Modifier.height(4.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf(OrderMode.MARKET to R.string.mode_market, OrderMode.LIMIT to R.string.mode_limit).forEachIndexed { i, (m, l) ->
                SegmentedButton(
                    selected = ui.mode == m, onClick = { viewModel.setMode(m) },
                    shape = SegmentedButtonDefaults.itemShape(i, 2), modifier = Modifier.testTag("mode_${m.name}"),
                ) { Text(stringResource(l)) }
            }
        }
        Spacer(Modifier.height(6.dp))
        if (ui.mode == OrderMode.LIMIT) {
            OutlinedTextField(
                value = ui.limitPrice, onValueChange = viewModel::setLimitPrice,
                label = { Text(stringResource(if (ui.side == Side.BUY) R.string.limit_buy_price else R.string.limit_sell_price)) },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth().testTag("limit_price_field"),
            )
        }
        if (ui.side == Side.BUY) {
            OutlinedTextField(
                value = ui.amount, onValueChange = viewModel::setAmount, label = { Text(stringResource(R.string.amount_usdt)) },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth().testTag("amount_field"),
            )
            ChipRow(listOf("10%", "25%", "50%", "100%"), "", { viewModel.setAmountPct(it.removeSuffix("%").toInt()) }, tagPrefix = "amt_")
        } else {
            Text(
                position?.let { stringResource(R.string.you_hold, Fmt.number(it.quantity, 6), base) } ?: stringResource(R.string.reject_position),
                style = MaterialTheme.typography.bodySmall,
            )
            ChipRow(
                listOf("25%", "50%", "75%", "100%"), "${(ui.sellFraction * 100).toInt()}%",
                { viewModel.setSellFraction(it.removeSuffix("%").toDouble() / 100) }, tagPrefix = "sellpct_",
            )
        }

        OrderPreview(viewModel, ui, position, cash)

        // ---- take-profit / stop-loss in net % ----
        if ((ui.mode == OrderMode.MARKET && ui.side == Side.BUY) || position != null) {
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text(stringResource(R.string.exit_title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.exit_desc), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = ui.takeProfitPct, onValueChange = viewModel::setTakeProfit, label = { Text(stringResource(R.string.take_profit_pct)) },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f).testTag("tp_field"),
                )
                OutlinedTextField(
                    value = ui.stopLossPct, onValueChange = viewModel::setStopLoss, label = { Text(stringResource(R.string.stop_loss_pct)) },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f).testTag("sl_field"),
                )
            }
            ChipRow(listOf("+2", "+3", "+5", "+10", "+15"), "", { viewModel.setTakeProfit(it.removePrefix("+")) }, tagPrefix = "tp_")
            ChipRow(listOf("−2", "−3", "−5", "−10"), "", { viewModel.setStopLoss(it.removePrefix("−")) }, tagPrefix = "sl_")
            if (ui.tpValue != null) {
                Text(stringResource(R.string.trail_title), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp))
                val trailLabels = ExitPref.TRAIL_OPTIONS.associateBy { pctChip(it) }
                ChipRow(trailLabels.keys.toList(), pctChip(ui.trailPct), { l -> trailLabels[l]?.let(viewModel::setTrail) }, tagPrefix = "trail_")
                Text(
                    if (ui.trailPct > 0) stringResource(R.string.trail_desc, Fmt.number(ui.trailPct, 1)) else stringResource(R.string.trail_off_desc),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("trail_desc"),
                )
            }
            val cost = position?.avgPrice
                ?: (viewModel.estimate(ui.copy(side = Side.BUY), null)?.avgPrice ?: ui.price)?.let { it / (1 - PortfolioRepository.FEE_RATE) }
            if (cost != null && (ui.tpValue != null || ui.slValue != null)) {
                val parts = listOfNotNull(
                    ui.tpValue?.let { stringResource(R.string.tp_at, Fmt.usd(OrderRepository.takeProfitPrice(cost, it))) },
                    ui.slValue?.let { stringResource(R.string.sl_at, Fmt.usd(OrderRepository.stopLossPrice(cost, it))) },
                )
                Text(
                    parts.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall.merge(NumberStyle), color = colors.neutral, modifier = Modifier.testTag("exit_prices"),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = ui.useForBot, onCheckedChange = viewModel::setUseForBot, modifier = Modifier.testTag("use_for_bot"))
                Text(stringResource(R.string.use_for_bot, base), style = MaterialTheme.typography.bodySmall)
            }
            if (position != null) {
                OutlinedButton(onClick = viewModel::saveProtection, modifier = Modifier.fillMaxWidth().testTag("save_protection")) {
                    Text(stringResource(R.string.save_protection))
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        val buy = ui.side == Side.BUY
        Button(
            onClick = viewModel::submit,
            enabled = ui.price != null && (buy || position != null),
            colors = ButtonDefaults.buttonColors(containerColor = if (buy) colors.up else colors.down),
            modifier = Modifier.fillMaxWidth().testTag("submit_order"),
        ) {
            Text(
                when {
                    ui.mode == OrderMode.LIMIT -> stringResource(if (buy) R.string.place_limit_buy else R.string.place_limit_sell, base)
                    buy -> stringResource(R.string.buy_coin, base)
                    else -> stringResource(R.string.sell_coin, base)
                },
            )
        }
        OrderFeedbackText(ui)
    }
}

@Composable
private fun OrderPreview(viewModel: PortfolioViewModel, ui: PortfolioUi, position: PositionEntity?, cash: Double) {
    val base = ui.selected.substringBefore('/')
    val fee = PortfolioRepository.FEE_RATE
    val lines = mutableListOf<String>()
    if (ui.mode == OrderMode.LIMIT) {
        val px = ui.limitValue
        if (px != null) {
            if (ui.side == Side.BUY) {
                ui.amountValue?.let { a -> lines += stringResource(R.string.pv_limit_buy, Fmt.number(a * (1 - fee) / px, 6), base, Fmt.usd(px)) }
            } else {
                position?.let { p -> lines += stringResource(R.string.pv_limit_sell, Fmt.number(p.quantity * ui.sellFraction, 6), base, Fmt.usd(px)) }
            }
            ui.price?.let { lines += stringResource(R.string.pv_distance, Fmt.percent((px / it - 1) * 100)) }
        }
    } else {
        val est = viewModel.estimate(ui, position)
        if (ui.side == Side.BUY) {
            val a = ui.amountValue
            val px = est?.avgPrice ?: ui.price
            if (a != null && px != null) {
                lines += stringResource(R.string.pv_qty, Fmt.number(a * (1 - fee) / px, 6), base, Fmt.usd(px))
                lines += stringResource(R.string.pv_fee_cash, Fmt.number(a * fee), Fmt.number(cash - a))
                lines += stringResource(R.string.pv_breakeven, Fmt.usd(PortfolioRepository.breakEven(px / (1 - fee))))
            }
        } else if (position != null) {
            val q = position.quantity * ui.sellFraction
            val px = est?.avgPrice ?: ui.price
            if (px != null) {
                val proceeds = q * px * (1 - fee)
                val pnl = proceeds - q * position.avgPrice
                lines += stringResource(R.string.pv_sell, Fmt.number(q, 6), base, Fmt.usd(px), Fmt.number(proceeds))
                lines += stringResource(R.string.pv_pnl, signed(pnl), Fmt.percent(pnl / (q * position.avgPrice) * 100))
            }
        }
        if (est != null) {
            lines += stringResource(R.string.pv_slippage, Fmt.number(est.slippagePct, 3)) +
                if (!est.complete) " " + stringResource(R.string.pv_thin_book) else ""
        }
    }
    if (lines.isNotEmpty()) {
        Column(Modifier.padding(top = 6.dp).testTag("order_preview")) {
            lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall.merge(NumberStyle), color = TradingTheme.colors.neutral) }
        }
    }
}

@Composable
private fun OrderFeedbackText(ui: PortfolioUi) {
    val colors = TradingTheme.colors
    when (val f = ui.feedback) {
        is OrderFeedback.Done -> Text(
            stringResource(
                if (f.trade.side == "BUY") R.string.order_bought else R.string.order_sold,
                Fmt.number(f.trade.quantity, 6), f.trade.symbol.substringBefore('/'), Fmt.usd(f.trade.price), Fmt.number(f.trade.fee, 2),
            ) + if (f.protectionSet) " " + stringResource(R.string.protection_added) else "",
            color = colors.neutral, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("order_done"),
        )
        is OrderFeedback.Placed -> Text(
            stringResource(R.string.order_placed, orderTypeLabel(f.type.name), Fmt.usd(f.price)),
            color = colors.neutral, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("order_placed"),
        )
        is OrderFeedback.ProtectionSaved -> Text(
            stringResource(R.string.protection_saved),
            color = colors.neutral, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("protection_saved"),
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

@Composable
private fun OrderRow(o: PendingOrderEntity, price: Double?, onCancel: () -> Unit) {
    val colors = TradingTheme.colors
    val open = o.status == OrderRepository.OPEN
    val confirm = o.type == OrderType.CONFIRM_BUY.name
    val pctText = when {
        confirm -> " (" + stringResource(R.string.confirm_bounce, Fmt.number(o.percent, 1)) + ")"
        o.percent > 0 -> " (" + (if (o.type == OrderType.STOP_LOSS.name) "−" else "+") + "%" + Fmt.number(o.percent, 1) + ")"
        else -> ""
    } + if (o.type == OrderType.TAKE_PROFIT.name && o.trailPct > 0) " · " + stringResource(R.string.trail_short, Fmt.number(o.trailPct, 1)) else ""
    // What price the order is waiting for right now.
    val target = when {
        confirm -> o.triggerPrice * (1 + o.percent / 100)
        o.type == OrderType.TAKE_PROFIT.name && o.peak > 0 -> OrderRepository.trailStop(o.peak, o.trailPct)
        else -> o.triggerPrice
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("order_row_${o.type}"), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                orderTypeLabel(o.type) + " · " + o.symbol + pctText,
                style = MaterialTheme.typography.bodyMedium,
                color = if (o.type == OrderType.STOP_LOSS.name || o.type == OrderType.LIMIT_SELL.name) colors.down else colors.up,
            )
            val status = stringResource(
                when (o.status) {
                    OrderRepository.OPEN -> R.string.status_open
                    OrderRepository.FILLED -> R.string.status_filled
                    OrderRepository.CANCELLED -> R.string.status_cancelled
                    else -> R.string.status_failed
                },
            )
            Text(status + " · " + Fmt.dateTime(if (open) o.createdAt else o.closedAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (open && confirm) {
                Text(
                    stringResource(R.string.confirm_state, Fmt.price(o.triggerPrice), Fmt.price(target)),
                    style = MaterialTheme.typography.labelSmall.merge(NumberStyle), color = colors.neutral, modifier = Modifier.testTag("confirm_state"),
                )
            }
            if (open && o.type == OrderType.TAKE_PROFIT.name && o.trailPct > 0) {
                Text(
                    if (o.peak > 0) stringResource(R.string.trail_active, Fmt.price(o.peak), Fmt.price(target))
                    else stringResource(R.string.trail_pending, Fmt.number(o.trailPct, 1)),
                    style = MaterialTheme.typography.labelSmall.merge(NumberStyle), color = colors.neutral, modifier = Modifier.testTag("trail_state"),
                )
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(Fmt.usd(target), style = MaterialTheme.typography.bodyMedium.merge(NumberStyle))
            if (open && price != null) {
                Text(stringResource(R.string.distance, Fmt.percent((target / price - 1) * 100)), style = MaterialTheme.typography.labelSmall.merge(NumberStyle))
            }
        }
        if (open) TextButton(onClick = onCancel, modifier = Modifier.testTag("cancel_${o.type}")) { Text(stringResource(R.string.cancel)) }
    }
}

@Composable
private fun PositionDetail(p: PositionEntity, price: Double?, total: Double, orders: List<PendingOrderEntity>) {
    val base = p.symbol.substringBefore('/')
    val value = p.quantity * (price ?: p.avgPrice)
    val cost = p.quantity * p.avgPrice
    val upnl = price?.let { p.quantity * it * (1 - PortfolioRepository.FEE_RATE) - cost }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("position_$base")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(coinName(base) + " · " + Fmt.number(p.quantity, 6) + " " + base, style = MaterialTheme.typography.bodyMedium)
                if (p.openedAt > 0) {
                    Text(
                        stringResource(R.string.held_for, Fmt.duration(System.currentTimeMillis() - p.openedAt), Fmt.dateTime(p.openedAt)),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(Fmt.number(value) + " USDT", style = MaterialTheme.typography.bodyMedium.merge(NumberStyle))
                upnl?.let {
                    Text(signed(it) + " (" + Fmt.percent(it / cost * 100) + ")", color = changeColor(it), style = MaterialTheme.typography.labelSmall.merge(NumberStyle))
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            LabelValue(stringResource(R.string.avg_cost_label), Fmt.price(p.avgPrice))
            LabelValue(stringResource(R.string.breakeven), Fmt.price(PortfolioRepository.breakEven(p.avgPrice)))
            LabelValue(stringResource(R.string.share), "%" + Fmt.number(if (total > 0) value / total * 100 else 0.0, 1))
        }
        fun exitText(o: PendingOrderEntity?): String = o?.let {
            Fmt.price(it.triggerPrice) + (price?.let { pr -> " (" + Fmt.percent((it.triggerPrice / pr - 1) * 100) + ")" } ?: "")
        } ?: "—"
        Text(
            stringResource(
                R.string.position_exits,
                exitText(orders.firstOrNull { it.type == OrderType.TAKE_PROFIT.name }),
                exitText(orders.firstOrNull { it.type == OrderType.STOP_LOSS.name }),
            ),
            style = MaterialTheme.typography.labelSmall.merge(NumberStyle), color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp).testTag("position_exits_$base"),
        )
    }
}
