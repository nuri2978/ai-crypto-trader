package com.aicryptotrader.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aicryptotrader.app.R
import com.aicryptotrader.app.domain.model.AppError
import com.aicryptotrader.app.domain.model.ConnectionState
import com.aicryptotrader.app.domain.model.Timeframe
import com.aicryptotrader.app.ui.format.Fmt
import com.aicryptotrader.app.ui.theme.NumberStyle
import com.aicryptotrader.app.ui.theme.TradingTheme

@Composable
fun errorText(error: AppError): String = when (error) {
    AppError.Timeout -> stringResource(R.string.err_timeout)
    AppError.Unreachable -> stringResource(R.string.err_unreachable)
    AppError.InvalidUrl -> stringResource(R.string.err_invalid_url)
    is AppError.Http -> if (error.code == 451 || error.code == 403) stringResource(R.string.err_region, error.code)
        else stringResource(R.string.err_http, error.code)
    AppError.InvalidResponse -> stringResource(R.string.err_invalid_response)
    AppError.NoData -> stringResource(R.string.err_no_data)
    is AppError.Unknown -> stringResource(R.string.err_unknown, error.message ?: "-")
}

@Composable
fun changeColor(value: Double): Color = when {
    value > 0 -> TradingTheme.colors.up
    value < 0 -> TradingTheme.colors.down
    else -> TradingTheme.colors.neutral
}

@Composable
fun ChangeBadge(pct: Double, modifier: Modifier = Modifier) {
    val c = changeColor(pct)
    Box(
        modifier
            .clip(RoundedCornerShape(6.dp))
            .background(c.copy(alpha = 0.15f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(Fmt.percent(pct), color = c, style = MaterialTheme.typography.labelLarge.merge(NumberStyle), fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun StatusDot(color: Color, modifier: Modifier = Modifier) {
    Box(modifier.size(8.dp).clip(CircleShape).background(color))
}

@Composable
fun SectionCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(14.dp), content = content)
    }
}

@Composable
fun LabelValue(label: String, value: String, modifier: Modifier = Modifier, valueColor: Color = Color.Unspecified) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium.merge(NumberStyle), color = valueColor, fontWeight = FontWeight.Medium)
    }
}

/** Shown when the backend is unreachable; tells the user when the next retry happens. */
@Composable
fun ConnectionBanner(state: ConnectionState, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    if (state !is ConnectionState.Disconnected) return
    val red = TradingTheme.colors.down
    Row(
        modifier
            .fillMaxWidth()
            .testTag("connection_banner")
            .clip(RoundedCornerShape(10.dp))
            .background(red.copy(alpha = 0.14f))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.CloudOff, contentDescription = null, tint = red, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.backend_disconnected), color = red, style = MaterialTheme.typography.labelLarge)
            val detail = errorText(state.error) +
                (state.retryInSec?.let { " · " + stringResource(R.string.retry_in, it) } ?: "")
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = onRetry) { Text(stringResource(R.string.retry_now)) }
    }
}

/** Shown when the visible data is from the cache or flagged stale by the backend. */
@Composable
fun StaleBanner(fetchedAt: Long, modifier: Modifier = Modifier) {
    val warn = TradingTheme.colors.warning
    Row(
        modifier
            .fillMaxWidth()
            .testTag("stale_banner")
            .clip(RoundedCornerShape(10.dp))
            .background(warn.copy(alpha = 0.12f))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.History, contentDescription = null, tint = warn, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            stringResource(R.string.stale_data, Fmt.dateTime(fetchedAt), Fmt.ago(fetchedAt)),
            style = MaterialTheme.typography.bodySmall,
            color = warn,
        )
    }
}

@Composable
fun TimeframeSelector(selected: Timeframe, onSelect: (Timeframe) -> Unit, modifier: Modifier = Modifier) {
    ChipRow(Timeframe.entries.map { it.code }, selected.code, { code -> Timeframe.fromCode(code)?.let(onSelect) }, modifier, "tf_")
}

@Composable
fun ChipRow(options: List<String>, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier, tagPrefix: String = "chip_") {
    Row(
        modifier.testTag(tagPrefix + "row").horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        options.forEach { opt ->
            FilterChip(
                selected = opt == selected,
                onClick = { onSelect(opt) },
                label = { Text(opt) },
                modifier = Modifier.testTag(tagPrefix + opt),
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                    selectedLabelColor = MaterialTheme.colorScheme.primary,
                ),
            )
        }
    }
}
