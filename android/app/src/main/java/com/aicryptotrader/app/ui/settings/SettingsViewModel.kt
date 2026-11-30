package com.aicryptotrader.app.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aicryptotrader.app.data.ApiException
import com.aicryptotrader.app.data.MarketRepository
import com.aicryptotrader.app.data.engine.Exchange
import com.aicryptotrader.app.data.settings.AppSettings
import com.aicryptotrader.app.data.settings.BackendAddress
import com.aicryptotrader.app.data.settings.DataSourceMode
import com.aicryptotrader.app.data.settings.NotifyMode
import com.aicryptotrader.app.data.settings.SettingsRepository
import com.aicryptotrader.app.data.settings.ThemeMode
import com.aicryptotrader.app.domain.model.AppError
import com.aicryptotrader.app.domain.model.HealthInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface TestResult {
    data object Idle : TestResult
    data object Running : TestResult
    data class Success(val info: HealthInfo) : TestResult
    data class Failure(val error: AppError) : TestResult
}

data class SettingsForm(
    val host: String = "",
    val port: String = "",
    val loaded: Boolean = false,
    val test: TestResult = TestResult.Idle,
    val saved: Boolean = false,
) {
    val hostValid get() = BackendAddress.isValidHost(host)
    val portValid get() = BackendAddress.isValidPort(port.toIntOrNull())
    val valid get() = hostValid && portValid
}

class SettingsViewModel(
    private val settingsRepo: SettingsRepository,
    private val repo: MarketRepository,
) : ViewModel() {
    val settings: StateFlow<AppSettings?> =
        settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _form = MutableStateFlow(SettingsForm())
    val form: StateFlow<SettingsForm> = _form.asStateFlow()

    init {
        viewModelScope.launch {
            val s = settingsRepo.current()
            _form.update { it.copy(host = s.host, port = s.port.toString(), loaded = true) }
        }
    }

    fun onHost(v: String) = _form.update { it.copy(host = v.trim(), test = TestResult.Idle, saved = false) }
    fun onPort(v: String) = _form.update { it.copy(port = v.filter(Char::isDigit).take(5), test = TestResult.Idle, saved = false) }

    fun useEmulatorAddress() = _form.update {
        it.copy(host = AppSettings.EMULATOR_HOST, port = AppSettings.DEFAULT_PORT.toString(), test = TestResult.Idle, saved = false)
    }

    fun testConnection() {
        val f = _form.value
        val local = settings.value?.source != DataSourceMode.REMOTE
        if (!local && !f.valid) return
        _form.update { it.copy(test = TestResult.Running) }
        viewModelScope.launch {
            val r = if (local) repo.testExchange() else repo.testConnection(BackendAddress.baseUrl(f.host, f.port.toInt()))
            _form.update {
                it.copy(
                    test = r.fold(
                        onSuccess = { info -> TestResult.Success(info) },
                        onFailure = { e -> TestResult.Failure((e as? ApiException)?.error ?: AppError.Unknown(e.javaClass.simpleName)) },
                    ),
                )
            }
        }
    }

    fun save() {
        val f = _form.value
        if (!f.valid) return
        viewModelScope.launch {
            settingsRepo.setBackend(f.host, f.port.toInt())
            _form.update { it.copy(host = BackendAddress.normalizeHost(f.host), saved = true) }
        }
    }

    fun setRefresh(sec: Int) = viewModelScope.launch { settingsRepo.setRefreshSeconds(sec) }
    fun setBackground(enabled: Boolean) = viewModelScope.launch { settingsRepo.setBackground(enabled) }
    fun setNotifyMode(mode: NotifyMode) = viewModelScope.launch { settingsRepo.setNotifyMode(mode) }
    /** hours = null → until turned back on. */
    fun snooze(hours: Int?) = viewModelScope.launch {
        settingsRepo.setSnoozeUntil(if (hours == null) Long.MAX_VALUE else System.currentTimeMillis() + hours * 3_600_000L)
    }
    fun unsnooze() = viewModelScope.launch { settingsRepo.setSnoozeUntil(0L) }

    fun setExchange(exchange: Exchange?) = viewModelScope.launch {
        _form.update { it.copy(test = TestResult.Idle) }
        settingsRepo.setExchange(exchange)
    }

    fun setSource(mode: DataSourceMode) = viewModelScope.launch {
        _form.update { it.copy(test = TestResult.Idle) }
        settingsRepo.setSource(mode)
    }

    fun setTheme(mode: ThemeMode) = viewModelScope.launch { settingsRepo.setTheme(mode) }
}
