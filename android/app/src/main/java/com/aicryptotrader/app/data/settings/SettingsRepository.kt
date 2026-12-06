package com.aicryptotrader.app.data.settings

import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.aicryptotrader.app.data.engine.Exchange
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

enum class ThemeMode { DARK, LIGHT, SYSTEM }

/** How signal notifications are delivered. */
enum class NotifyMode { ON, SILENT, OFF }

/** Where market data comes from. */
enum class DataSourceMode {
    /** Built-in engine on the phone talks to public exchange APIs directly (all-in-one, default). */
    LOCAL,
    /** External FastAPI Market Data Engine on the local network. */
    REMOTE,
}

data class AppSettings(
    val host: String,
    val port: Int,
    val refreshSeconds: Int,
    val theme: ThemeMode,
    val source: DataSourceMode = DataSourceMode.LOCAL,
    /** null = automatic exchange selection. */
    val exchange: Exchange? = null,
    val backgroundEnabled: Boolean = true,
    val notifyMode: NotifyMode = NotifyMode.ON,
    /** Notifications muted until this time (ms); Long.MAX_VALUE = indefinitely; 0 = not muted. */
    val snoozeUntil: Long = 0L,
    val autoTrade: Boolean = false,
    /** Share of free virtual cash that an automatic BUY spends (%). */
    val autoTradePct: Int = 25,
    val trainingMonths: Int = 24,
    /** Per symbol: take-profit / stop-loss in net % applied after every bot (auto) buy. */
    val exits: Map<String, ExitPref> = emptyMap(),
    /** Per symbol: strategy the bot uses (StrategyId name); missing = the one chosen in training. */
    val strategyOverrides: Map<String, String> = emptyMap(),
    /**
     * Bot entry confirmation (%): after a BUY signal the bot waits for the price to turn up by
     * this much from its lowest point since the signal before buying. 0 = buy on the signal.
     */
    val entryConfirmPct: Double = DEFAULT_CONFIRM_PCT,
) {
    fun exitFor(symbol: String) = exits[symbol] ?: ExitPref.DEFAULT

    fun notificationsMuted(now: Long) = notifyMode == NotifyMode.OFF || snoozeUntil > now

    val baseUrl: String get() = BackendAddress.baseUrl(host, port)

    companion object {
        const val DEFAULT_PORT = 8000
        const val DEFAULT_LAN_HOST = "192.168.1.100"
        const val EMULATOR_HOST = "10.0.2.2"
        const val DEFAULT_REFRESH = 15
        val REFRESH_OPTIONS = listOf(5, 10, 15, 30, 60)
        const val DEFAULT_CONFIRM_PCT = 0.5
        val CONFIRM_OPTIONS = listOf(0.0, 0.5, 1.0, 2.0)
    }
}

/** Validation and URL building for user-entered backend addresses. */
object BackendAddress {
    private val ipv4 = Regex("""^((25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\.){3}(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)$""")
    private val hostname = Regex("""^(?=.{1,253}$)([a-zA-Z0-9]([a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?)(\.[a-zA-Z0-9]([a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?)*$""")

    /** Accepts an IPv4 address or host name; strips a pasted "http://" prefix and trailing slash. */
    fun normalizeHost(raw: String): String =
        raw.trim().removePrefix("http://").removePrefix("https://").trimEnd('/')

    fun isValidHost(raw: String): Boolean {
        val h = normalizeHost(raw)
        if (h.isEmpty()) return false
        val looksNumeric = h.all { it.isDigit() || it == '.' }
        return if (looksNumeric) ipv4.matches(h) else hostname.matches(h)
    }

    fun isValidPort(port: Int?): Boolean = port != null && port in 1..65535

    fun baseUrl(host: String, port: Int): String = "http://${normalizeHost(host)}:$port/"
}

class SettingsRepository(private val dataStore: DataStore<Preferences>) {
    private object Keys {
        val HOST = stringPreferencesKey("host")
        val PORT = intPreferencesKey("port")
        val REFRESH = intPreferencesKey("refresh_seconds")
        val THEME = stringPreferencesKey("theme")
        val SOURCE = stringPreferencesKey("source")
        val EXCHANGE = stringPreferencesKey("exchange")
        val BACKGROUND = booleanPreferencesKey("background")
        val NOTIFY = stringPreferencesKey("notify_mode")
        val SNOOZE = longPreferencesKey("snooze_until")
        val AUTO_TRADE = booleanPreferencesKey("auto_trade")
        val AUTO_PCT = intPreferencesKey("auto_trade_pct")
        val TRAIN_MONTHS = intPreferencesKey("training_months")
        val EXITS = stringPreferencesKey("exit_prefs")
        val STRATEGIES = stringPreferencesKey("strategy_overrides")
        val CONFIRM = stringPreferencesKey("entry_confirm_pct")
    }

    private val defaultHost: String = if (isEmulator()) AppSettings.EMULATOR_HOST else AppSettings.DEFAULT_LAN_HOST

    val settings: Flow<AppSettings> = dataStore.data.map { p ->
        AppSettings(
            host = p[Keys.HOST] ?: defaultHost,
            port = p[Keys.PORT] ?: AppSettings.DEFAULT_PORT,
            refreshSeconds = p[Keys.REFRESH] ?: AppSettings.DEFAULT_REFRESH,
            theme = p[Keys.THEME]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.DARK,
            source = p[Keys.SOURCE]?.let { runCatching { DataSourceMode.valueOf(it) }.getOrNull() } ?: DataSourceMode.LOCAL,
            exchange = p[Keys.EXCHANGE]?.let { runCatching { Exchange.valueOf(it) }.getOrNull() },
            backgroundEnabled = p[Keys.BACKGROUND] ?: true,
            notifyMode = p[Keys.NOTIFY]?.let { runCatching { NotifyMode.valueOf(it) }.getOrNull() } ?: NotifyMode.ON,
            snoozeUntil = p[Keys.SNOOZE] ?: 0L,
            autoTrade = p[Keys.AUTO_TRADE] ?: false,
            autoTradePct = p[Keys.AUTO_PCT] ?: 25,
            trainingMonths = p[Keys.TRAIN_MONTHS] ?: 24,
            exits = ExitPref.decode(p[Keys.EXITS]),
            strategyOverrides = p[Keys.STRATEGIES].orEmpty().split(';').mapNotNull { e ->
                e.split('=').takeIf { it.size == 2 }?.let { it[0] to it[1] }
            }.toMap(),
            entryConfirmPct = p[Keys.CONFIRM]?.toDoubleOrNull() ?: AppSettings.DEFAULT_CONFIRM_PCT,
        )
    }.distinctUntilChanged()

    suspend fun current(): AppSettings = settings.first()

    suspend fun setBackend(host: String, port: Int) {
        require(BackendAddress.isValidHost(host) && BackendAddress.isValidPort(port))
        dataStore.edit {
            it[Keys.HOST] = BackendAddress.normalizeHost(host)
            it[Keys.PORT] = port
        }
    }

    suspend fun setRefreshSeconds(sec: Int) {
        dataStore.edit { it[Keys.REFRESH] = sec.coerceIn(5, 300) }
    }

    suspend fun setBackground(enabled: Boolean) { dataStore.edit { it[Keys.BACKGROUND] = enabled } }
    suspend fun setNotifyMode(mode: NotifyMode) { dataStore.edit { it[Keys.NOTIFY] = mode.name } }
    suspend fun setSnoozeUntil(ms: Long) { dataStore.edit { it[Keys.SNOOZE] = ms } }
    suspend fun setAutoTrade(enabled: Boolean, pct: Int) {
        dataStore.edit { it[Keys.AUTO_TRADE] = enabled; it[Keys.AUTO_PCT] = pct.coerceIn(5, 100) }
    }
    suspend fun setExit(symbol: String, pref: ExitPref) {
        dataStore.edit { p -> p[Keys.EXITS] = ExitPref.encode(ExitPref.decode(p[Keys.EXITS]) + (symbol to pref)) }
    }

    /** null = use the strategy chosen during training. */
    suspend fun setStrategyOverride(symbol: String, strategy: String?) {
        dataStore.edit { p ->
            val m = p[Keys.STRATEGIES].orEmpty().split(';').mapNotNull { e -> e.split('=').takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap().toMutableMap()
            if (strategy == null) m.remove(symbol) else m[symbol] = strategy
            p[Keys.STRATEGIES] = m.entries.joinToString(";") { "${it.key}=${it.value}" }
        }
    }

    suspend fun setEntryConfirm(pct: Double) { dataStore.edit { it[Keys.CONFIRM] = pct.coerceIn(0.0, 10.0).toString() } }

    suspend fun setTrainingMonths(months: Int) { dataStore.edit { it[Keys.TRAIN_MONTHS] = months.coerceIn(3, 36) } }

    /** null = automatic. */
    suspend fun setExchange(exchange: Exchange?) {
        dataStore.edit { if (exchange == null) it.remove(Keys.EXCHANGE) else it[Keys.EXCHANGE] = exchange.name }
    }

    suspend fun setSource(mode: DataSourceMode) {
        dataStore.edit { it[Keys.SOURCE] = mode.name }
    }

    suspend fun setTheme(mode: ThemeMode) {
        dataStore.edit { it[Keys.THEME] = mode.name }
    }

    private fun isEmulator(): Boolean =
        Build.FINGERPRINT.startsWith("generic") ||
            Build.FINGERPRINT.contains("emulator") ||
            Build.MODEL.contains("Emulator") ||
            Build.MODEL.contains("Android SDK built for") ||
            Build.PRODUCT.contains("sdk_gphone") ||
            Build.HARDWARE.contains("ranchu") ||
            Build.HARDWARE.contains("goldfish")
}

/**
 * Take-profit / stop-loss in net percent after fees; null = not used.
 * [trailPct]: once the take-profit is reached, sell only after the price falls this many % from
 * its peak (null = [DEFAULT_TRAIL_PCT], 0 = sell right at the target).
 */
data class ExitPref(val takeProfitPct: Double?, val stopLossPct: Double?, val trailPct: Double? = null) {
    val effectiveTrail: Double get() = trailPct ?: DEFAULT_TRAIL_PCT

    companion object {
        val DEFAULT = ExitPref(null, null)
        const val DEFAULT_TRAIL_PCT = 1.0
        val TRAIL_OPTIONS = listOf(0.0, 1.0, 2.0, 3.0)

        fun encode(m: Map<String, ExitPref>) =
            m.entries.joinToString(";") { (k, v) -> "$k=${v.takeProfitPct ?: ""}:${v.stopLossPct ?: ""}:${v.trailPct ?: ""}" }

        fun decode(s: String?): Map<String, ExitPref> = s.orEmpty().split(';').mapNotNull { e ->
            val kv = e.split('=')
            if (kv.size != 2) return@mapNotNull null
            val parts = kv[1].split(':')
            kv[0] to ExitPref(parts.getOrNull(0)?.toDoubleOrNull(), parts.getOrNull(1)?.toDoubleOrNull(), parts.getOrNull(2)?.toDoubleOrNull())
        }.toMap()
    }
}
