package com.aicryptotrader.app.ui.signals

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aicryptotrader.app.data.MarketRepository
import com.aicryptotrader.app.data.SignalRepository
import com.aicryptotrader.app.data.local.SignalEventEntity
import com.aicryptotrader.app.data.local.SignalStateEntity
import com.aicryptotrader.app.data.settings.AppSettings
import com.aicryptotrader.app.data.settings.ExitPref
import com.aicryptotrader.app.data.settings.SettingsRepository
import com.aicryptotrader.app.domain.strategy.Reason
import com.aicryptotrader.app.domain.strategy.StrategyId
import com.aicryptotrader.app.domain.ml.ModelReport
import com.aicryptotrader.app.domain.model.AppError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Live stance of a symbol's bot strategy with its explanation. */
data class StrategyPreview(val strategy: StrategyId, val long: Boolean, val probability: Double, val reasons: List<Reason>)

data class SignalsUi(
    val previews: Map<String, StrategyPreview> = emptyMap(),
    /** symbol → training progress 0..1 while training. */
    val training: Map<String, Float> = emptyMap(),
    val trainErrors: Map<String, AppError> = emptyMap(),
    val checking: Boolean = false,
    val checkError: AppError? = null,
    val lastCheckNewEvents: Int? = null,
)

class SignalsViewModel(
    private val signals: SignalRepository,
    private val settingsRepo: SettingsRepository,
    portfolio: com.aicryptotrader.app.data.PortfolioRepository,
    orders: com.aicryptotrader.app.data.OrderRepository? = null,
) : ViewModel() {
    /** symbol → open entry-confirmation wait (bot waits for the turn up before buying). */
    val waiting: StateFlow<Map<String, com.aicryptotrader.app.data.local.PendingOrderEntity>> =
        (orders?.orders() ?: kotlinx.coroutines.flow.flowOf(emptyList())).map { l ->
            l.filter { it.status == com.aicryptotrader.app.data.OrderRepository.OPEN && it.type == com.aicryptotrader.app.data.OrderType.CONFIRM_BUY.name }
                .associateBy { it.symbol }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    /** Symbols the virtual portfolio currently holds. */
    val held: StateFlow<Set<String>> = portfolio.positions.map { l -> l.map { it.symbol }.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())
    val symbols = MarketRepository.DEFAULT_SYMBOLS
    val models: StateFlow<Map<String, ModelReport>> = signals.models.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    val states: StateFlow<Map<String, SignalStateEntity>> = signals.states.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    val events: StateFlow<List<SignalEventEntity>> = signals.events(50).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val settings: StateFlow<AppSettings?> = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _ui = MutableStateFlow(SignalsUi())
    val ui: StateFlow<SignalsUi> = _ui.asStateFlow()

    init {
        // Evaluate once when the screen opens (the background worker does it every 15 min).
        viewModelScope.launch { if (signals.models.first().isNotEmpty()) checkNow() }
    }

    fun setStrategy(symbol: String, id: StrategyId?) = viewModelScope.launch {
        settingsRepo.setStrategyOverride(symbol, id?.name)
        refreshPreviews()
    }

    fun applyExit(symbol: String, tp: Double, sl: Double, trail: Double = 0.0) = viewModelScope.launch {
        settingsRepo.setExit(symbol, ExitPref(tp.takeIf { it > 0 }, sl.takeIf { it > 0 }, trail.coerceAtLeast(0.0)))
    }

    /** Recomputes each trained symbol's current stance and reasons (no notifications). */
    fun refreshPreviews() = viewModelScope.launch {
        val s = settingsRepo.current()
        signals.models.first().values.forEach { r ->
            val id = signals.strategyFor(r, s)
            try {
                val (long, p, reasons) = signals.preview(r, id)
                _ui.update { it.copy(previews = it.previews + (r.symbol to StrategyPreview(id, long, p, reasons))) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    fun setTrainingMonths(m: Int) = viewModelScope.launch { settingsRepo.setTrainingMonths(m) }

    fun train(symbol: String) {
        if (symbol in _ui.value.training) return
        _ui.update { it.copy(training = it.training + (symbol to 0f), trainErrors = it.trainErrors - symbol) }
        viewModelScope.launch {
            try {
                signals.train(symbol) { p -> _ui.update { it.copy(training = it.training + (symbol to p)) } }
                _ui.update { it.copy(training = it.training - symbol) }
                checkNow()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val err = if (e is IllegalArgumentException) AppError.NoData else MarketRepository.mapError(e)
                _ui.update { it.copy(training = it.training - symbol, trainErrors = it.trainErrors + (symbol to err)) }
            }
        }
    }

    fun trainAll() = symbols.forEach(::train)

    fun checkNow() {
        if (_ui.value.checking) return
        _ui.update { it.copy(checking = true, checkError = null) }
        viewModelScope.launch {
            try {
                val n = signals.checkAll().size
                _ui.update { it.copy(checking = false, lastCheckNewEvents = n) }
                refreshPreviews()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(checking = false, checkError = MarketRepository.mapError(e)) }
            }
        }
    }
}
