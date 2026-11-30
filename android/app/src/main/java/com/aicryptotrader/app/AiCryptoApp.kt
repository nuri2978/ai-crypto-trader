package com.aicryptotrader.app

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import com.aicryptotrader.app.data.MarketRepository
import com.aicryptotrader.app.data.engine.LocalMarketEngine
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
    /** Binance hosts used by the on-device engine; replaceable in tests. */
    @Volatile var binanceBaseUrls: List<String> = LocalMarketEngine.DEFAULT_BASE_URLS
    val engine = LocalMarketEngine(database.engineCandleDao(), MarketApiFactory.defaultClient(), { binanceBaseUrls })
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
