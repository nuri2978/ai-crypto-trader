package com.aicryptotrader.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicryptotrader.app.BuildConfig
import com.aicryptotrader.app.R
import com.aicryptotrader.app.data.settings.AppSettings
import com.aicryptotrader.app.data.settings.BackendAddress
import com.aicryptotrader.app.data.settings.ThemeMode
import com.aicryptotrader.app.ui.components.ChipRow
import com.aicryptotrader.app.ui.components.SectionCard
import com.aicryptotrader.app.ui.components.errorText
import com.aicryptotrader.app.ui.theme.TradingTheme

@Composable
fun SettingsScreen(viewModel: SettingsViewModel, contentPadding: PaddingValues) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val form by viewModel.form.collectAsStateWithLifecycle()
    val colors = TradingTheme.colors

    Column(
        Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .verticalScroll(rememberScrollState())
            .padding(12.dp)
            .widthIn(max = 640.dp)
            .testTag("settings_screen"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionCard(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.backend_connection), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = form.host,
                onValueChange = viewModel::onHost,
                label = { Text(stringResource(R.string.backend_ip)) },
                placeholder = { Text(AppSettings.DEFAULT_LAN_HOST) },
                isError = form.loaded && !form.hostValid,
                supportingText = { if (form.loaded && !form.hostValid) Text(stringResource(R.string.invalid_host)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth().testTag("host_field"),
            )
            OutlinedTextField(
                value = form.port,
                onValueChange = viewModel::onPort,
                label = { Text(stringResource(R.string.backend_port)) },
                isError = form.loaded && !form.portValid,
                supportingText = { if (form.loaded && !form.portValid) Text(stringResource(R.string.invalid_port)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth().testTag("port_field"),
            )
            if (form.valid) {
                Text(
                    BackendAddress.baseUrl(form.host, form.port.toInt()),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = viewModel::useEmulatorAddress) { Text(stringResource(R.string.use_emulator)) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = viewModel::testConnection, enabled = form.valid && form.test != TestResult.Running, modifier = Modifier.testTag("test_button")) {
                    Text(stringResource(R.string.test_connection))
                }
                Button(onClick = viewModel::save, enabled = form.valid, modifier = Modifier.testTag("save_button")) {
                    Text(stringResource(R.string.save))
                }
            }
            when (val t = form.test) {
                TestResult.Idle -> Unit
                TestResult.Running -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.testing))
                }
                is TestResult.Success -> Text(
                    stringResource(
                        R.string.test_ok, t.info.latencyMs, t.info.version,
                        if (t.info.databaseOk) "OK" else stringResource(R.string.error_short),
                        t.info.exchange, t.info.symbols.joinToString(", "),
                    ),
                    color = colors.up,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("test_result_ok"),
                )
                is TestResult.Failure -> Text(
                    stringResource(R.string.test_failed, errorText(t.error)),
                    color = colors.down,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("test_result_fail"),
                )
            }
            if (form.saved) Text(stringResource(R.string.saved), color = colors.neutral, style = MaterialTheme.typography.bodySmall)
        }

        SectionCard(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.auto_refresh), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            val current = settings?.refreshSeconds ?: AppSettings.DEFAULT_REFRESH
            ChipRow(
                AppSettings.REFRESH_OPTIONS.map { "$it sn" },
                "$current sn",
                { label -> label.substringBefore(" ").toIntOrNull()?.let(viewModel::setRefresh) },
                tagPrefix = "refresh_",
            )
        }

        SectionCard(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.theme), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            val modes = listOf(ThemeMode.DARK to R.string.theme_dark, ThemeMode.LIGHT to R.string.theme_light, ThemeMode.SYSTEM to R.string.theme_system)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                modes.forEachIndexed { i, (mode, label) ->
                    SegmentedButton(
                        selected = (settings?.theme ?: ThemeMode.DARK) == mode,
                        onClick = { viewModel.setTheme(mode) },
                        shape = SegmentedButtonDefaults.itemShape(i, modes.size),
                        modifier = Modifier.testTag("theme_${mode.name}"),
                    ) { Text(stringResource(label)) }
                }
            }
        }

        SectionCard(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.about), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.about_version, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.bodyMedium)
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text(stringResource(R.string.about_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
