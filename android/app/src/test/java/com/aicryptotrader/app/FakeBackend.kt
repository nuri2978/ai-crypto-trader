package com.aicryptotrader.app

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import java.util.Collections
import kotlin.math.sin

/** MockWebServer that speaks the backend's /api/v1 contract. Can be switched "offline". */
class FakeBackend {
    val server = MockWebServer()
    @Volatile var online = true
    val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private val base = mapOf("BTC/USDT" to 95000.0, "ETH/USDT" to 3400.0, "SOL/USDT" to 180.0)
    private val tfMs = mapOf("1m" to 60_000L, "5m" to 300_000L, "15m" to 900_000L, "1h" to 3_600_000L, "4h" to 14_400_000L, "1d" to 86_400_000L)

    fun start(): FakeBackend {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                requests += path
                if (!online) return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)
                return when {
                    path.startsWith("/api/v1/health") -> json(health())
                    path.startsWith("/api/v1/tickers") -> json(tickers())
                    path.startsWith("/api/v1/candles") -> {
                        val url = request.requestUrl!!
                        json(candles(url.queryParameter("symbol")!!, url.queryParameter("timeframe")!!, url.queryParameter("limit")!!.toInt()))
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        return this
    }

    val host: String get() = server.hostName
    val port: Int get() = server.port

    fun shutdown() = server.shutdown()

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    private fun health() = """{"status":"ok","version":"1.0.0","server_time":${System.currentTimeMillis()},
        "server_time_iso":"x","database":"ok","exchange":"binance","exchange_ok":true,"engine_running":true,
        "last_sync":null,"symbols":["BTC/USDT","ETH/USDT","SOL/USDT"]}"""

    private fun tickers(): String {
        val now = System.currentTimeMillis()
        val items = base.entries.mapIndexed { i, (sym, p) ->
            val pct = listOf(2.5, -1.25, 0.4)[i]
            val open = p / (1 + pct / 100)
            """{"symbol":"$sym","last_price":$p,"open_24h":$open,"high_24h":${p * 1.02},"low_24h":${open * 0.98},
               "change_24h":${p - open},"change_pct_24h":$pct,"volume_24h":12345.6,"last_candle_close_time":${now - 30_000},"is_stale":false}"""
        }
        return """{"server_time":$now,"market_trend":"bullish","tickers":[${items.joinToString(",")}]}"""
    }

    private fun candles(symbol: String, tf: String, limit: Int): String {
        val step = tfMs.getValue(tf)
        val p0 = base.getValue(symbol)
        val now = System.currentTimeMillis()
        val lastOpen = now - now % step - step
        val rows = (0 until limit).map { k ->
            val t = lastOpen - (limit - 1 - k) * step
            val o = p0 * (1 + 0.02 * sin(k / 9.0))
            val c = p0 * (1 + 0.02 * sin((k + 1) / 9.0))
            """{"t":$t,"o":$o,"h":${maxOf(o, c) * 1.002},"l":${minOf(o, c) * 0.998},"c":$c,"v":${10 + k % 7}}"""
        }
        return """{"symbol":"$symbol","timeframe":"$tf","server_time":$now,"candles":[${rows.joinToString(",")}]}"""
    }
}
