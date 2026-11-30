package com.aicryptotrader.app.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.Switch
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.aicryptotrader.app.data.settings.NotifyMode
import com.aicryptotrader.app.ui.format.Fmt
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
import com.aicryptotrader.app.data.engine.Exchange
import com.aicryptotrader.app.data.settings.AppSettings
import com.aicryptotrader.app.data.settings.BackendAddress
import com.aicryptotrader.app.data.settings.DataSourceMode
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
        val source = settings?.source ?: DataSourceMode.LOCAL
        SectionCard(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.data_source), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            val sources = listOf(DataSourceMode.LOCAL to R.string.source_local, DataSourceMode.REMOTE to R.string.source_remote)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                sources.forEachIndexed { i, (mode, label) ->
                    SegmentedButton(
                        selected = source == mode,
                        onClick = { viewModel.setSource(mode) },
                        shape = SegmentedButtonDefaults.itemShape(i, sources.size),
                        modifier = Modifier.testTag("source_${mode.name}"),
                    ) { Text(stringResource(label)) }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(if (source == DataSourceMode.LOCAL) R.string.source_local_desc else R.string.source_remote_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (source == DataSourceMode.LOCAL) {
                Spacer(Modifier.height(10.dp))
                Text(stringResource(R.string.exchange), style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(4.dp))
                val auto = stringResource(R.string.exchange_auto)
                val options = listOf(auto) + Exchange.entries.map { it.displayName }
                ChipRow(
                    options,
                    settings?.exchange?.displayName ?: auto,
                    { label -> viewModel.setExchange(Exchange.entries.firstOrNull { it.displayName == label }) },
                    tagPrefix = "ex_",
                )
                Text(
                    stringResource(R.string.exchange_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = viewModel::testConnection, enabled = form.test != TestResult.Running, modifier = Modifier.testTag("test_exchange_button")) {
                    Text(stringResource(R.string.test_exchange))
                }
                TestResultView(form.test)
            }
        }

        if (source == DataSourceMode.REMOTE) SectionCard(Modifier.fillMaxWidth()) {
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
            TestResultView(form.test)
            if (form.saved) Text(stringResource(R.string.saved), color = colors.neutral, style = MaterialTheme.typography.bodySmall)
        }

        NotificationSettingsCard(settings, viewModel)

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

@Composable
private fun TestResultView(test: TestResult) {
    val colors = TradingTheme.colors
    when (test) {
        TestResult.Idle -> Unit
        TestResult.Running -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.testing))
        }
        is TestResult.Success -> Text(
            if (test.info.version == "on-device") stringResource(R.string.test_exchange_ok, test.info.latencyMs, test.info.exchange)
            else stringResource(
                R.string.test_ok, test.info.latencyMs, test.info.version,
                if (test.info.databaseOk) "OK" else stringResource(R.string.error_short),
                test.info.exchange, test.info.symbols.joinToString(", "),
            ),
            color = colors.up,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("test_result_ok"),
        )
        is TestResult.Failure -> Text(
            stringResource(R.string.test_failed, errorText(test.error)),
            color = colors.down,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("test_result_fail"),
        )
    }
}

@Composable
private fun NotificationSettingsCard(settings: AppSettings?, viewModel: SettingsViewModel) {
    val context = LocalContext.current
    val colors = TradingTheme.colors
    var permissionGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permissionGranted = it }

    SectionCard(Modifier.fillMaxWidth().testTag("notification_settings")) {
        Text(stringResource(R.string.bg_and_notifications), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.background_check), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.background_check_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(
                checked = settings?.backgroundEnabled ?: true,
                onCheckedChange = viewModel::setBackground,
                modifier = Modifier.testTag("background_switch"),
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(stringResource(R.string.notifications), style = MaterialTheme.typography.labelLarge)
        val modes = listOf(NotifyMode.ON to R.string.notify_on, NotifyMode.SILENT to R.string.notify_silent, NotifyMode.OFF to R.string.notify_off)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            modes.forEachIndexed { i, (mode, label) ->
                SegmentedButton(
                    selected = (settings?.notifyMode ?: NotifyMode.ON) == mode,
                    onClick = {
                        viewModel.setNotifyMode(mode)
                        if (mode != NotifyMode.OFF && !permissionGranted && Build.VERSION.SDK_INT >= 33) {
                            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    shape = SegmentedButtonDefaults.itemShape(i, modes.size),
                    modifier = Modifier.testTag("notify_${mode.name}"),
                ) { Text(stringResource(label)) }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.mute_for), style = MaterialTheme.typography.labelLarge)
        val snooze = settings?.snoozeUntil ?: 0L
        val now = System.currentTimeMillis()
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { viewModel.snooze(1) }, modifier = Modifier.testTag("snooze_1")) { Text(stringResource(R.string.mute_1h)) }
            OutlinedButton(onClick = { viewModel.snooze(8) }, modifier = Modifier.testTag("snooze_8")) { Text(stringResource(R.string.mute_8h)) }
            OutlinedButton(onClick = { viewModel.snooze(null) }, modifier = Modifier.testTag("snooze_forever")) { Text(stringResource(R.string.mute_forever)) }
        }
        if (snooze > now) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (snooze == Long.MAX_VALUE) stringResource(R.string.muted_forever) else stringResource(R.string.muted_until, Fmt.dateTime(snooze)),
                    color = colors.warning, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).testTag("muted_status"),
                )
                TextButton(onClick = viewModel::unsnooze, modifier = Modifier.testTag("unsnooze")) { Text(stringResource(R.string.unmute)) }
            }
        }
        if (!permissionGranted && settings?.notifyMode != NotifyMode.OFF) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.notif_permission_missing), color = colors.down, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { if (Build.VERSION.SDK_INT >= 33) launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                    Text(stringResource(R.string.grant))
                }
            }
        }
    }
}
