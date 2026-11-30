package com.aicryptotrader.app.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicryptotrader.app.R
import com.aicryptotrader.app.domain.model.Timeframe
import com.aicryptotrader.app.ui.components.CandlestickChart
import com.aicryptotrader.app.ui.components.ChangeBadge
import com.aicryptotrader.app.ui.components.ChartViewport
import com.aicryptotrader.app.ui.components.ConnectionBanner
import com.aicryptotrader.app.ui.components.LabelValue
import com.aicryptotrader.app.ui.components.SectionCard
import com.aicryptotrader.app.ui.components.StaleBanner
import com.aicryptotrader.app.ui.components.TimeframeSelector
import com.aicryptotrader.app.ui.components.changeColor
import com.aicryptotrader.app.ui.components.errorText
import com.aicryptotrader.app.ui.format.Fmt
import com.aicryptotrader.app.ui.theme.NumberStyle

@Composable
fun CoinDetailScreen(
    viewModel: CoinDetailViewModel,
    onOpenAnalysis: (String) -> Unit,
    contentPadding: PaddingValues,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val connection by viewModel.connection.collectAsStateWithLifecycle()
    val viewport = remember(state.timeframe) { ChartViewport() }
    val candles = state.series?.candles.orEmpty()
    val ticker = state.ticker

    Column(
        Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ConnectionBanner(connection, onRetry = viewModel::refresh)
        state.series?.takeIf { it.fromCache }?.let { StaleBanner(it.fetchedAt) }

        // Price header
        Row(verticalAlignment = Alignment.Bottom) {
            val price = ticker?.lastPrice ?: candles.lastOrNull()?.close
            Text(
                price?.let { Fmt.usd(it) } ?: "—",
                style = MaterialTheme.typography.headlineMedium.merge(NumberStyle),
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("detail_price"),
            )
            Spacer(Modifier.width(10.dp))
            if (ticker != null) {
                Column {
                    ChangeBadge(ticker.changePct24h)
                    Text(
                        Fmt.signedPrice(ticker.change24h, ticker.lastPrice) + " · " + stringResource(R.string.change_24h_short),
                        style = MaterialTheme.typography.labelSmall.merge(NumberStyle),
                        color = changeColor(ticker.change24h),
                    )
                }
            }
        }

        TimeframeSelector(state.timeframe, viewModel::setTimeframe)

        SectionCard(Modifier.fillMaxWidth()) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val chartHeight = if (maxWidth > 600.dp) 420.dp else 320.dp
                Box(Modifier.fillMaxWidth().height(chartHeight), contentAlignment = Alignment.Center) {
                    when {
                        candles.isNotEmpty() -> CandlestickChart(
                            candles = candles,
                            viewport = viewport,
                            modifier = Modifier.fillMaxSize(),
                            selectedIndex = state.selectedIndex,
                            onSelect = viewModel::select,
                            intraday = state.timeframe != Timeframe.D1,
                        )
                        state.loading -> CircularProgressIndicator()
                        else -> Text(state.error?.let { errorText(it) } ?: stringResource(R.string.err_no_data))
                    }
                }
            }
            Text(
                stringResource(R.string.chart_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
        }

        val idx = state.selectedIndex ?: candles.lastIndex
        candles.getOrNull(idx)?.let { c ->
            SectionCard(Modifier.fillMaxWidth().testTag("ohlcv_card")) {
                Text(
                    stringResource(R.string.candle_title, state.timeframe.code, Fmt.dateTime(c.time)),
                    style = MaterialTheme.typography.titleSmall,
                )
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    LabelValue(stringResource(R.string.open), Fmt.price(c.open))
                    LabelValue(stringResource(R.string.high), Fmt.price(c.high))
                    LabelValue(stringResource(R.string.low), Fmt.price(c.low))
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    LabelValue(stringResource(R.string.close), Fmt.price(c.close), valueColor = changeColor(c.close - c.open))
                    LabelValue(stringResource(R.string.volume), Fmt.compact(c.volume))
                    LabelValue(stringResource(R.string.candle_change), Fmt.percent((c.close - c.open) / c.open * 100), valueColor = changeColor(c.close - c.open))
                }
            }
        }

        FilledTonalButton(onClick = { onOpenAnalysis(state.symbol) }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.AutoMirrored.Filled.ShowChart, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.open_analysis))
        }
    }
}
