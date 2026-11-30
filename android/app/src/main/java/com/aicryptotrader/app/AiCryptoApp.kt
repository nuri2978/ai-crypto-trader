package com.aicryptotrader.app

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import com.aicryptotrader.app.data.MarketRepository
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
}

class AiCryptoApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
