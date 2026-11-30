package com.aicryptotrader.app.ui.dashboard

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicryptotrader.app.R
import com.aicryptotrader.app.data.settings.DataSourceMode
import com.aicryptotrader.app.domain.model.ConnectionState
import com.aicryptotrader.app.domain.model.MarketTrend
import com.aicryptotrader.app.domain.model.Ticker
import com.aicryptotrader.app.ui.components.ChangeBadge
import com.aicryptotrader.app.ui.components.ConnectionBanner
import com.aicryptotrader.app.ui.components.LabelValue
import com.aicryptotrader.app.ui.components.SectionCard
import com.aicryptotrader.app.ui.components.StaleBanner
import com.aicryptotrader.app.ui.components.StatusDot
import com.aicryptotrader.app.ui.components.changeColor
import com.aicryptotrader.app.ui.components.errorText
import com.aicryptotrader.app.ui.format.Fmt
import com.aicryptotrader.app.ui.theme.NumberStyle
import com.aicryptotrader.app.ui.theme.TradingTheme

fun coinName(base: String): String = when (base) {
    "BTC" -> "Bitcoin"
    "ETH" -> "Ethereum"
    "SOL" -> "Solana"
    else -> base
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    viewModel: DashboardViewModel,
    onOpenCoin: (String) -> Unit,
    onOpenSettings: () -> Unit,
    contentPadding: PaddingValues,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val connection by viewModel.connection.collectAsStateWithLifecycle()
    val appSettings by viewModel.settings.collectAsStateWithLifecycle()
    val activeExchange by viewModel.activeExchange.collectAsStateWithLifecycle()
    val snapshot = state.snapshot

    PullToRefreshBox(
        isRefreshing = state.refreshing,
        onRefresh = viewModel::refresh,
        modifier = Modifier.fillMaxSize().padding(contentPadding),
    ) {
        if (state.loading && snapshot == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.testTag("loading"))
            }
            return@PullToRefreshBox
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(140.dp),
            modifier = Modifier.fillMaxSize().testTag("dashboard_list"),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                ConnectionBanner(connection, onRetry = viewModel::refresh)
            }
            if (snapshot != null && (snapshot.fromCache || snapshot.tickers.any { it.isStale })) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    StaleBanner(if (snapshot.fromCache) snapshot.fetchedAt else snapshot.tickers.minOf { it.lastCandleCloseTime })
                }
            }
            item {
                ConnectionCard(
                    connection,
                    if (appSettings?.source == DataSourceMode.REMOTE) appSettings?.let { "${it.host}:${it.port}" } ?: ""
                    else stringResource(R.string.source_local_short, (activeExchange ?: appSettings?.exchange)?.displayName ?: "…"),
                )
            }
            item {
                OverviewCard(stringResource(R.string.tracked_pairs), (snapshot?.tickers?.size ?: 0).toString(), TradingTheme.colors.neutral)
            }
            item { TrendCard(snapshot?.trend ?: MarketTrend.UNKNOWN) }
            item {
                OverviewCard(
                    stringResource(R.string.last_update),
                    snapshot?.let { Fmt.time(it.fetchedAt) } ?: "—",
                    MaterialTheme.colorScheme.onSurface,
                    snapshot?.let { Fmt.ago(it.fetchedAt) },
                    tag = "last_update",
                )
            }
            if (snapshot == null || snapshot.tickers.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    SectionCard {
                        Text(
                            state.error?.let { errorText(it) } ?: stringResource(R.string.err_no_data),
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = onOpenSettings, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                            Text(stringResource(R.string.open_settings))
                        }
                    }
                }
            } else {
                items(snapshot.tickers, key = { it.symbol }, span = { GridItemSpan(minOf(maxLineSpan, 2)) }) { t ->
                    CoinCard(t, onClick = { onOpenCoin(t.symbol) })
                }
            }
        }
    }
}

@Composable
private fun OverviewCard(title: String, value: String, color: Color, sub: String? = null, tag: String? = null) {
    SectionCard(Modifier.fillMaxWidth().then(if (tag != null) Modifier.testTag(tag) else Modifier)) {
        Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(4.dp))
        Text(value, style = MaterialTheme.typography.titleLarge.merge(NumberStyle), color = color, fontWeight = FontWeight.SemiBold)
        if (sub != null) Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ConnectionCard(connection: ConnectionState, sourceLabel: String) {
    val colors = TradingTheme.colors
    val (text, color) = when (connection) {
        is ConnectionState.Connected -> stringResource(R.string.conn_connected) to colors.up
        is ConnectionState.Disconnected -> stringResource(R.string.conn_disconnected) to colors.down
        ConnectionState.Connecting, ConnectionState.Unknown -> stringResource(R.string.conn_connecting) to colors.warning
    }
    SectionCard(Modifier.fillMaxWidth().testTag("connection_card")) {
        Text(stringResource(R.string.data_source), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(color)
            Spacer(Modifier.width(8.dp))
            Text(text, style = MaterialTheme.typography.titleMedium, color = color)
        }
        Text(sourceLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

@Composable
private fun TrendCard(trend: MarketTrend) {
    val c = TradingTheme.colors
    val (label, color) = when (trend) {
        MarketTrend.BULLISH -> stringResource(R.string.trend_bullish) to c.up
        MarketTrend.BEARISH -> stringResource(R.string.trend_bearish) to c.down
        MarketTrend.NEUTRAL -> stringResource(R.string.trend_neutral) to c.neutral
        MarketTrend.UNKNOWN -> "—" to c.neutral
    }
    OverviewCard(stringResource(R.string.market_status), label, color, tag = "trend_card")
}

@Composable
private fun CoinCard(t: Ticker, onClick: () -> Unit) {
    SectionCard(Modifier.fillMaxWidth().clickable(onClick = onClick).testTag("coin_${t.base}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(coinName(t.base), style = MaterialTheme.typography.titleMedium)
                Text(t.symbol, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    Fmt.usd(t.lastPrice),
                    style = MaterialTheme.typography.titleLarge.merge(NumberStyle),
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("price_${t.base}"),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        Fmt.signedPrice(t.change24h, t.lastPrice),
                        style = MaterialTheme.typography.bodySmall.merge(NumberStyle),
                        color = changeColor(t.change24h),
                    )
                    Spacer(Modifier.width(6.dp))
                    ChangeBadge(t.changePct24h)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            LabelValue(stringResource(R.string.high_24h), Fmt.price(t.high24h))
            LabelValue(stringResource(R.string.low_24h), Fmt.price(t.low24h))
            LabelValue(stringResource(R.string.volume_24h), Fmt.compact(t.volume24h) + " " + t.base)
        }
    }
}
