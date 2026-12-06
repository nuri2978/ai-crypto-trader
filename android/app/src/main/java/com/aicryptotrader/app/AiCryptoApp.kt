package com.aicryptotrader.app

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import com.aicryptotrader.app.background.AndroidSignalNotifier
import com.aicryptotrader.app.background.SignalWorker
import com.aicryptotrader.app.data.MarketRepository
import com.aicryptotrader.app.data.OrderFill
import com.aicryptotrader.app.data.OrderFillListener
import com.aicryptotrader.app.data.OrderRepository
import com.aicryptotrader.app.data.settings.NotifyMode
import com.aicryptotrader.app.data.PortfolioRepository
import com.aicryptotrader.app.data.SignalEvent
import com.aicryptotrader.app.data.SignalNotifier
import com.aicryptotrader.app.data.SignalRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import com.aicryptotrader.app.data.engine.BinanceProvider
import com.aicryptotrader.app.data.engine.BybitProvider
import com.aicryptotrader.app.data.engine.GateProvider
import com.aicryptotrader.app.data.engine.HttpJson
import com.aicryptotrader.app.data.engine.KucoinProvider
import com.aicryptotrader.app.data.engine.LocalMarketEngine
import com.aicryptotrader.app.data.engine.OkxProvider
import com.aicryptotrader.app.data.local.AppDatabase
import com.aicryptotrader.app.data.remote.MarketApiFactory
import com.aicryptotrader.app.data.settings.SettingsRepository

/**
 * Manual dependency container. Future modules (signals, virtual portfolio,
 * alerts, other exchanges…) register their repositories here.
 */
class AppContainer(context: Context, inMemoryDb: Boolean = false) {
    val settingsRepository = SettingsRepository(
        PreferenceDataStoreFactory.create { context.preferencesDataStoreFile("settings") },
    )
    val apiFactory = MarketApiFactory()
    val database = AppDatabase.build(context, inMemoryDb)
    /** Test hook: when set, every exchange provider talks to this base URL instead of the real host. */
    @Volatile var exchangeBaseUrlOverride: String? = null
    private val http = HttpJson(MarketApiFactory.defaultClient())
    private fun base(real: String): () -> String = { exchangeBaseUrlOverride ?: real }

    /** Automatic mode tries the exchanges in this order. */
    val providers = listOf(
        OkxProvider(http, base("https://www.okx.com/")),
        BybitProvider(http, base("https://api.bybit.com/")),
        KucoinProvider(http, base("https://api.kucoin.com/")),
        GateProvider(http, base("https://api.gateio.ws/")),
        BinanceProvider(http, base("https://data-api.binance.vision/")),
    )
    val engine = LocalMarketEngine(database.engineCandleDao(), providers, { settingsRepository.current().exchange })
    val marketRepository = MarketRepository(settingsRepository, apiFactory, database, engine)
    val portfolioRepository = PortfolioRepository(database)
    /** Replaceable in tests to capture notifications. */
    @Volatile var notifier: SignalNotifier = AndroidSignalNotifier(context)
    val orderRepository = OrderRepository(database, portfolioRepository).also { repo ->
        portfolioRepository.afterBuy = { symbol -> repo.refreshPercentOrders(symbol) }
        repo.exitProvider = { symbol -> settingsRepository.current().exitFor(symbol) }
        portfolioRepository.afterSell = { symbol -> repo.cancelOrphans(symbol) }
        repo.listener = object : OrderFillListener {
            override suspend fun onFills(fills: List<OrderFill>) {
                val s = settingsRepository.current()
                if (!s.notificationsMuted(System.currentTimeMillis())) {
                    (notifier as? AndroidSignalNotifier)?.notifyOrders(fills, silent = s.notifyMode == NotifyMode.SILENT)
                    orderFillsForTests?.invoke(fills)
                }
            }
        }
    }
    /** Test hook: receives order fills that would be notified. */
    @Volatile var orderFillsForTests: ((List<OrderFill>) -> Unit)? = null
    val signalRepository = SignalRepository(
        database, engine, settingsRepository, portfolioRepository,
        object : SignalNotifier { override fun notify(event: SignalEvent, silent: Boolean) = notifier.notify(event, silent) },
        orders = orderRepository,
    )
}

class AiCryptoApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Whenever any screen loads fresh prices: trigger virtual orders, extend the equity curve.
        appScope.launch {
            container.marketRepository.latestPrices.collect { prices ->
                if (prices.isNotEmpty()) {
                    runCatching {
                        container.orderRepository.evaluate(prices)
                        container.portfolioRepository.snapshot(prices)
                    }
                }
            }
        }
        // Switching automatic trading on acts immediately instead of at the next 15-minute check.
        appScope.launch {
            container.settingsRepository.settings.map { it.autoTrade }.distinctUntilChanged().drop(1).collect { on ->
                if (on) runCatching { container.signalRepository.checkAll() }
            }
        }
        // Keep the background signal check in sync with the setting.
        appScope.launch {
            container.settingsRepository.settings.map { it.backgroundEnabled }.distinctUntilChanged().collect { enabled ->
                SignalWorker.schedule(this@AiCryptoApp, enabled)
            }
        }
    }

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
}
