package com.aicryptotrader.app.ui

import android.os.Looper
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aicryptotrader.app.AiCryptoApp
import com.aicryptotrader.app.FakeBackend
import com.aicryptotrader.app.MainActivity
import com.aicryptotrader.app.data.settings.DataSourceMode
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class AppUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    private lateinit var backend: FakeBackend
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun setUp() {
        backend = FakeBackend().start()
        val app = ApplicationProvider.getApplicationContext<AiCryptoApp>()
        app.container.exchangeBaseUrlOverride = backend.baseUrl
        runBlocking {
            app.container.settingsRepository.setBackend(backend.host, backend.port)
            // Most UI tests use the external-backend mode (predictable prices); local mode is tested separately below.
            app.container.settingsRepository.setSource(DataSourceMode.REMOTE)
        }
    }

    @After fun tearDown() {
        scenario?.close()
        backend.shutdown()
    }

    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitCoin("BTC")
    }

    /** Coin cards live in a lazy grid; on short screens they must be scrolled into composition. */
    private fun waitCoin(base: String, timeoutMs: Long = 30_000) {
        waitTag("dashboard_list", timeoutMs)
        compose.waitUntil(timeoutMs) {
            runCatching { compose.onNodeWithTag("dashboard_list").performScrollToNode(hasTestTag("coin_$base")) }.isSuccess
        }
    }

    /** Chip rows scroll horizontally inside a vertically scrolling screen: bring the row, then the chip, into view. */
    private fun clickChip(prefix: String, value: String) {
        backend.mark("click $prefix$value")
        compose.onNodeWithTag(prefix + "row").performScrollTo()
        compose.onNodeWithTag(prefix + value).performScrollTo().performClick()
        compose.waitForIdle()
    }

    /**
     * Waits for [cond] while also letting the (paused) Robolectric main-looper clock advance
     * in 50 ms steps, so coroutine delays in the app run as they would on a device. Fails if the
     * app needed more than [maxAppDelayMs] of simulated time, or [timeoutMs] of real time.
     */
    private fun waitOrDump(what: String, timeoutMs: Long = 40_000, maxAppDelayMs: Long = 5_000, cond: () -> Boolean) {
        val looper = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        var simulated = 0L
        while (true) {
            compose.waitForIdle()
            if (cond()) break
            if (System.nanoTime() > deadline || simulated > maxAppDelayMs) {
                val texts = compose.onAllNodes(hasText("", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
                    .flatMap { n -> n.config.getOrNull(SemanticsProperties.Text)?.map { t -> t.text }.orEmpty() }
                backend.mark("timeout $what (simulated ${simulated}ms)")
                throw AssertionError("Timeout waiting for $what after ${simulated}ms simulated\nlog=${backend.log.takeLast(30).joinToString("\n")}\nscreen=${texts.take(60)}")
            }
            Thread.sleep(10)
            if (!cond()) { looper.idleFor(50, TimeUnit.MILLISECONDS); simulated += 50 }
        }
        if (simulated > 0) backend.mark("$what needed ${simulated}ms simulated app time")
    }

    private fun scrollDashboardTop() {
        runCatching { compose.onNodeWithTag("dashboard_list").performScrollToIndex(0) }
        compose.waitForIdle()
    }

    /** Waits for a node at the top of the dashboard (banners), scrolling up while waiting. */
    private fun waitTopTag(tag: String, timeoutMs: Long = 15_000) =
        waitOrDump("top tag $tag", timeoutMs) {
            runCatching { compose.onNodeWithTag("dashboard_list").performScrollToIndex(0) }
            compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
        }

    private fun waitTag(tag: String, timeoutMs: Long = 30_000) =
        compose.waitUntil(timeoutMs) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    private fun waitText(text: String, timeoutMs: Long = 15_000) =
        compose.waitUntil(timeoutMs) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    @Test fun appStartsAndDashboardShowsLivePrices() {
        launch()
        compose.onNodeWithText("$95.000,00").assertIsDisplayed()
        compose.onNodeWithText("Bitcoin").assertIsDisplayed()
        compose.onNodeWithText("+2,50%").assertIsDisplayed()
        scrollDashboardTop()
        compose.onNodeWithText("Bağlı").assertIsDisplayed()
        compose.onNodeWithText("Yükseliş").assertIsDisplayed()
        compose.onNodeWithTag("last_update").assertIsDisplayed()
        waitCoin("SOL")
    }

    @Test fun coinDetailChartZoomPanAndTimeframes() {
        launch()
        waitCoin("ETH")
        compose.onNodeWithTag("coin_ETH").performClick()
        waitTag("candle_chart")
        compose.onNodeWithTag("ohlcv_card").performScrollTo().assertIsDisplayed()
        val chart = compose.onNodeWithTag("candle_chart")
        chart.performTouchInput { pinch(center - Offset(40f, 0f), center - Offset(150f, 0f), center + Offset(40f, 0f), center + Offset(150f, 0f)) }
        chart.performTouchInput { swipeRight() }
        chart.performTouchInput { swipeLeft() }
        for (tf in listOf("1m", "5m", "15m", "4h", "1d", "1h")) {
            clickChip("tf_", tf)
            waitOrDump("candles ETH $tf") { backend.requests.any { it.contains("ETH") && it.contains("timeframe=$tf") } }
            waitTag("candle_chart")
        }
        compose.onNodeWithTag("back").performClick()
        waitCoin("BTC")
    }

    @Test fun technicalAnalysisScreenShowsIndicators() {
        launch()
        compose.onNodeWithTag("nav_analysis").performClick()
        waitTag("indicator_summary")
        compose.onNodeWithText("RSI (14)", useUnmergedTree = true)
        compose.onNodeWithTag("rsi_chart").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("macd_chart").performScrollTo().assertIsDisplayed()
        clickChip("sym_", "SOL/USDT")
        waitOrDump("analysis SOL") { backend.requests.any { it.contains("SOL") && it.contains("limit=500") } }
        waitTag("indicator_summary")
    }

    @Test fun connectionLossShowsErrorAndAutoReconnects() {
        launch()
        backend.online = false
        // Let the periodic refresh (15 s default) fire.
        shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.SECONDS)
        waitTopTag("connection_banner")
        compose.onNodeWithText("Veri kaynağına bağlanılamıyor").assertIsDisplayed()
        waitTopTag("stale_banner") // cached prices remain visible with last update time
        waitCoin("BTC")

        backend.online = true
        // Automatic back-off retry (2 s) reconnects without user action.
        repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS); compose.waitForIdle() }
        compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("connection_banner")).fetchSemanticsNodes().isEmpty() }
        scrollDashboardTop()
        waitText("Bağlı")
        compose.onNodeWithText("Bağlı").assertIsDisplayed()
    }

    @Test fun manualRetryAfterDisconnect() {
        backend.online = false
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitTopTag("connection_banner")
        backend.online = true
        compose.onNodeWithText("Yeniden dene").performClick()
        waitCoin("BTC")
    }

    @Test fun settingsValidationAndConnectionTest() {
        launch()
        compose.onNodeWithTag("nav_settings").performClick()
        waitTag("host_field")
        compose.onNodeWithTag("host_field").performTextReplacement("300.1.1.1")
        waitText("Geçerli bir IPv4")
        compose.onNodeWithTag("host_field").performTextReplacement(backend.host)
        compose.onNodeWithTag("port_field").performTextReplacement(backend.port.toString())
        compose.onNodeWithTag("test_button").performScrollTo().performClick()
        waitTag("test_result_ok")
        compose.onNodeWithTag("port_field").performTextReplacement("1")
        compose.onNodeWithTag("test_button").performScrollTo().performClick()
        waitTag("test_result_fail")
        compose.onNodeWithTag("theme_LIGHT").performScrollTo().performClick()
        clickChip("refresh_", "30 sn")
    }

    private fun useLocalEngine() = runBlocking {
        ApplicationProvider.getApplicationContext<AiCryptoApp>().container.settingsRepository.setSource(DataSourceMode.LOCAL)
    }

    @Test fun allInOneModeRunsEngineOnPhone() {
        useLocalEngine()
        launch()
        assertTrue(backend.requests.none { it.startsWith("/api/v1/tickers") || it.startsWith("/api/v1/health") }) // no external backend involved
        assertTrue(backend.klineRequests().any { it.contains("bar=1m") })
        scrollDashboardTop()
        compose.onNodeWithText("Telefon · OKX").assertIsDisplayed()
        compose.onNodeWithText("Bağlı").assertIsDisplayed()
        waitCoin("ETH")
        compose.onNodeWithTag("coin_ETH").performClick()
        waitTag("candle_chart")
        // Automatic mode → OKX first (bar codes: 5m, 4H, 1Dutc)
        for ((tf, bar) in listOf("5m" to "bar=5m", "4h" to "bar=4H", "1d" to "bar=1Dutc")) {
            clickChip("tf_", tf)
            waitOrDump("kline ETH $tf") { backend.klineRequests().any { it.contains("ETH-USDT") && it.contains(bar) } }
            waitTag("candle_chart")
        }
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("nav_analysis").performClick()
        waitTag("indicator_summary", 20_000)
    }

    @Test fun allInOneModeReconnectsAfterInternetLoss() {
        useLocalEngine()
        launch()
        backend.online = false
        shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.SECONDS)
        waitTopTag("connection_banner")
        waitTopTag("stale_banner")
        backend.online = true
        compose.onNodeWithText("Yeniden dene").performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("connection_banner")).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun settingsSwitchesDataSource() {
        launch()
        compose.onNodeWithTag("nav_settings").performClick()
        waitTag("host_field")
        compose.onNodeWithTag("source_LOCAL").performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("host_field")).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("test_exchange_button").performScrollTo().performClick()
        waitTag("test_result_ok")
        // Pick KuCoin explicitly: the connection test must now use KuCoin's API.
        clickChip("ex_", "KuCoin")
        compose.onNodeWithTag("test_exchange_button").performScrollTo().performClick()
        waitText("KuCoin erişilebilir")
        assertTrue(backend.requests.any { it.startsWith("/api/v1/market/candles") })
        compose.onNodeWithTag("source_REMOTE").performClick()
        waitTag("host_field")
    }

    @Test fun aiSignalsTrainOnHistoryAndShowSignal() {
        runBlocking {
            val s = ApplicationProvider.getApplicationContext<AiCryptoApp>().container.settingsRepository
            s.setSource(DataSourceMode.LOCAL)
            s.setExchange(com.aicryptotrader.app.data.engine.Exchange.GATE)
            s.setTrainingMonths(6)
        }
        launch()
        compose.onNodeWithTag("nav_signals").performClick()
        waitTag("signal_card_BTC")
        compose.onNodeWithTag("train_BTC").performScrollTo().performClick()
        waitOrDump("model trained", timeoutMs = 90_000, maxAppDelayMs = 20_000) {
            compose.onAllNodes(hasTestTag("model_verdict_BTC")).fetchSemanticsNodes().isNotEmpty()
        }
        waitOrDump("signal evaluated", timeoutMs = 60_000, maxAppDelayMs = 20_000) {
            compose.onAllNodes(hasTestTag("signal_badge_BTC")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("signal_badge_BTC").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("strategy_row_BUY_HOLD").performScrollTo().assertIsDisplayed()
        waitTag("reasons_BTC")
        if (compose.onAllNodes(hasTestTag("apply_exit_BTC")).fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithTag("apply_exit_BTC").performScrollTo().performClick()
        }
    }

    @Test fun virtualPortfolioOrderBookPreviewTpSlAndLimitOrders() {
        launch()
        compose.onNodeWithTag("nav_portfolio").performClick()
        waitTag("portfolio_summary")
        waitText("$95.000,00")
        waitTag("spread")                       // live order book loaded
        waitTag("order_preview")                // fill estimate from the book
        compose.onNodeWithTag("amount_field").performScrollTo().performTextReplacement("1000")
        clickChip("tp_", "+5")
        clickChip("sl_", "−3")
        waitTag("exit_prices")
        waitTag("trail_desc")                   // default: follow the peak 1 % after the target
        clickChip("trail_", "%2,0")
        compose.onNodeWithTag("use_for_bot").performScrollTo().performClick()
        compose.onNodeWithTag("submit_order").performScrollTo().performClick()
        waitTag("order_done")
        waitTag("position_BTC")
        waitTag("order_row_TAKE_PROFIT")
        waitTag("order_row_STOP_LOSS")
        waitText("+%5,0")                        // bot exits saved for BTC
        waitText("tepeden −%2")                  // with trailing
        waitTag("trail_state")
        waitTag("confirm_desc")                  // bot entry confirmation setting
        // sell everything → TP/SL are cancelled with the position
        compose.onNodeWithTag("side_SELL").performScrollTo().performClick()
        clickChip("sellpct_", "100%")
        compose.onNodeWithTag("submit_order").performScrollTo().performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("position_BTC")).fetchSemanticsNodes().isEmpty() }
        waitTag("perf_stats")
        // limit buy order, then cancel it
        compose.onNodeWithTag("side_BUY").performScrollTo().performClick()
        compose.onNodeWithTag("mode_LIMIT").performScrollTo().performClick()
        compose.onNodeWithTag("limit_price_field").performScrollTo().performTextReplacement("80000")
        compose.onNodeWithTag("submit_order").performScrollTo().performClick()
        waitTag("order_placed")
        compose.onNodeWithTag("cancel_LIMIT_BUY").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("cancel_LIMIT_BUY")).fetchSemanticsNodes().isEmpty() }
        // insufficient cash is rejected
        compose.onNodeWithTag("mode_MARKET").performScrollTo().performClick()
        compose.onNodeWithTag("amount_field").performScrollTo().performTextReplacement("999999")
        compose.onNodeWithTag("submit_order").performScrollTo().performClick()
        waitTag("order_rejected")
        compose.onNodeWithTag("reset_button").performScrollTo().performClick()
        compose.onNodeWithTag("reset_balance_field").performScrollTo().performTextReplacement("5000")
        compose.onNodeWithTag("reset_confirm").performScrollTo().performClick()
        waitText("5.000,00 USDT")
    }

    @Test fun notificationsCanBeSilencedAndSnoozed() {
        launch()
        compose.onNodeWithTag("nav_settings").performClick()
        waitTag("notification_settings")
        compose.onNodeWithTag("notify_SILENT").performScrollTo().performClick()
        compose.onNodeWithTag("snooze_8").performScrollTo().performClick()
        waitTag("muted_status")
        compose.onNodeWithTag("unsnooze").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("muted_status")).fetchSemanticsNodes().isEmpty() }
        val s = runBlocking { ApplicationProvider.getApplicationContext<AiCryptoApp>().container.settingsRepository.current() }
        assertTrue(s.notifyMode == com.aicryptotrader.app.data.settings.NotifyMode.SILENT && s.snoozeUntil == 0L)
        compose.onNodeWithTag("background_switch").performScrollTo().assertIsOn().performClick()
        waitOrDump("switch off") { compose.onNodeWithTag("background_switch").fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState) == ToggleableState.Off }
        waitOrDump("background setting saved") {
            runBlocking { !ApplicationProvider.getApplicationContext<AiCryptoApp>().container.settingsRepository.current().backgroundEnabled }
        }
    }

    @Config(qualifiers = "w320dp-h568dp")
    @Test fun smallPhone() = smokeAllScreens()

    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    @Test fun largePhone() = smokeAllScreens()

    @Config(qualifiers = "w891dp-h411dp-land")
    @Test fun phoneLandscape() = smokeAllScreens(expectRail = true)

    @Config(qualifiers = "w800dp-h1280dp-xlarge")
    @Test fun tablet() = smokeAllScreens(expectRail = true)

    private fun smokeAllScreens(expectRail: Boolean = false) {
        launch()
        if (expectRail) compose.onNodeWithTag("nav_rail").assertIsDisplayed()
        compose.onNodeWithTag("coin_BTC").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("coin_BTC").performClick()
        waitTag("candle_chart")
        compose.onNodeWithTag("back").performClick()
        waitCoin("BTC")
        compose.onNodeWithTag("nav_analysis").performClick()
        waitTag("indicator_summary")
        compose.onNodeWithTag("nav_settings").performClick()
        waitTag("settings_screen")
        compose.onNodeWithTag("nav_dashboard").performClick()
        waitCoin("BTC")
        assertTrue(backend.requests.isNotEmpty())
    }
}
