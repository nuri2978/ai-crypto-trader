package com.aicryptotrader.app

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Collections
import kotlin.math.sin

/**
 * MockWebServer that speaks the FastAPI backend's /api/v1 contract and the public kline
 * endpoints of OKX, Bybit, KuCoin, Gate.io and Binance — each in that exchange's own
 * JSON layout, all generated from one deterministic price function, and each including
 * the still-forming candle like the real APIs do. Can be switched "offline" or made to
 * reject a given exchange.
 */
class FakeBackend {
    val server = MockWebServer()
    @Volatile var online = true
    /** Path prefix → HTTP status to return instead of data (e.g. "/api/v5" to 403 blocks OKX). */
    val blocked: MutableMap<String, Int> = Collections.synchronizedMap(mutableMapOf())
    /** Exchange clock (sent in the Date header). */
    @Volatile var serverClock: () -> Long = System::currentTimeMillis
    val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val log: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val t0 = java.lang.System.nanoTime()
    fun mark(event: String) { log += "${(java.lang.System.nanoTime() - t0) / 1_000_000}ms MARK $event" }

    private val base = mapOf("BTC" to 95000.0, "ETH" to 3400.0, "SOL" to 180.0)
    private val tfMs = mapOf("1m" to 60_000L, "5m" to 300_000L, "15m" to 900_000L, "1h" to 3_600_000L, "4h" to 14_400_000L, "1d" to 86_400_000L)

    fun start(): FakeBackend {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                requests += path
                log += "${(java.lang.System.nanoTime() - t0) / 1_000_000}ms ${path.take(90)}"
                if (!online) return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)
                blocked.entries.firstOrNull { path.startsWith(it.key) }?.let { return MockResponse().setResponseCode(it.value).setBody("{}") }
                val q = request.requestUrl!!
                fun p(name: String) = q.queryParameter(name)!!
                return when {
                    path.startsWith("/api/v1/health") -> json(health())
                    path.startsWith("/api/v1/tickers") -> json(tickers())
                    path.startsWith("/api/v1/candles") -> json(backendCandles(p("symbol"), p("timeframe"), p("limit").toInt()))
                    path.startsWith("/api/v5/market/books") -> json(book("okx", p("instId").substringBefore("-")))
                    path.startsWith("/v5/market/orderbook") -> json(book("bybit", p("symbol").removeSuffix("USDT")))
                    path.startsWith("/api/v1/market/orderbook") -> json(book("kucoin", p("symbol").substringBefore("-")))
                    path.startsWith("/api/v4/spot/order_book") -> json(book("gate", p("currency_pair").substringBefore("_")))
                    path.startsWith("/api/v3/depth") -> json(book("binance", p("symbol").removeSuffix("USDT")))
                    path.startsWith("/api/v5/market/") -> json(okx(p("instId"), p("bar"), p("before").toLong(), p("after").toLong(), p("limit").toInt()))
                    path.startsWith("/v5/market/kline") -> json(bybit(p("symbol"), p("interval"), p("start").toLong(), p("end").toLong(), p("limit").toInt()))
                    path.startsWith("/api/v1/market/candles") -> json(kucoin(p("symbol"), p("type"), p("startAt").toLong(), p("endAt").toLong()))
                    path.startsWith("/api/v4/spot/candlesticks") -> json(gate(p("currency_pair"), p("interval"), p("from").toLong(), p("to").toLong()))
                    path.startsWith("/api/v3/klines") -> json(binance(p("symbol"), p("interval"), p("startTime").toLong(), p("endTime").toLong(), p("limit").toInt()))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        // MockWebServer does a reverse DNS lookup per request; a literal IPv4 keeps it fast on CI.
        server.start(java.net.InetAddress.getByName("127.0.0.1"), 0)
        return this
    }

    val host: String get() = server.hostName
    val port: Int get() = server.port
    val baseUrl: String get() = server.url("/").toString()

    fun shutdown() = server.shutdown()

    /** Requests to any exchange's kline endpoint. */
    fun klineRequests(): List<String> = requests.filter {
        it.startsWith("/api/v5/market/") || it.startsWith("/v5/market/kline") || it.startsWith("/api/v1/market/candles") ||
            it.startsWith("/api/v4/spot/candlesticks") || it.startsWith("/api/v3/klines")
    }

    private fun json(body: String) = MockResponse()
        .setHeader("Content-Type", "application/json")
        .setHeader("Date", DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochMilli(serverClock()).atOffset(ZoneOffset.UTC)))
        .setBody(body)

    // ---------- deterministic market ----------

    /** Price of [baseAsset] (BTC/ETH/SOL) at time t. */
    fun price(baseAsset: String, t: Long): Double {
        val x = t / 60_000.0
        return base.getValue(baseAsset) * (1 + 0.03 * sin(x / 720.0) + 0.01 * sin(x / 97.0) + 0.004 * sin(x / 13.0))
    }

    data class Row(val t: Long, val o: Double, val h: Double, val l: Double, val c: Double, val v: Double)

    /** Expected candle for an open time (closed candles: close = price at t + step). */
    fun row(baseAsset: String, t: Long, step: Long, now: Long = serverClock()): Row {
        val o = price(baseAsset, t)
        val c = price(baseAsset, minOf(t + step, now))
        return Row(t, o, maxOf(o, c) * 1.001, minOf(o, c) * 0.999, c, 12.5)
    }

    /** Candles with open time in [from, to], including the forming one, ascending. */
    private fun rows(baseAsset: String, step: Long, from: Long, to: Long): List<Row> {
        val now = serverClock()
        val formingOpen = now - now % step
        var t = from - Math.floorMod(from, step) + if (Math.floorMod(from, step) == 0L) 0L else step
        val out = mutableListOf<Row>()
        while (t <= minOf(to, formingOpen)) { out += row(baseAsset, t, step, now); t += step }
        return out
    }

    private fun okx(instId: String, bar: String, before: Long, after: Long, limit: Int): String {
        val step = mapOf("1m" to 60_000L, "5m" to 300_000L, "15m" to 900_000L, "1H" to 3_600_000L, "4H" to 14_400_000L, "1Dutc" to 86_400_000L).getValue(bar)
        val list = rows(instId.substringBefore("-"), step, before + 1, after - 1).takeLast(limit).reversed()
        val data = list.joinToString(",") { r -> """["${r.t}","${r.o}","${r.h}","${r.l}","${r.c}","${r.v}","${r.v * r.c}","${r.v * r.c}","1"]""" }
        return """{"code":"0","msg":"","data":[$data]}"""
    }

    private fun bybit(symbol: String, interval: String, start: Long, end: Long, limit: Int): String {
        val step = mapOf("1" to 60_000L, "5" to 300_000L, "15" to 900_000L, "60" to 3_600_000L, "240" to 14_400_000L, "D" to 86_400_000L).getValue(interval)
        val list = rows(symbol.removeSuffix("USDT"), step, start, end).takeLast(limit).reversed()
        val data = list.joinToString(",") { r -> """["${r.t}","${r.o}","${r.h}","${r.l}","${r.c}","${r.v}","${r.v * r.c}"]""" }
        return """{"retCode":0,"retMsg":"OK","result":{"category":"spot","symbol":"$symbol","list":[$data]},"time":${serverClock()}}"""
    }

    private fun kucoin(symbol: String, type: String, startAt: Long, endAt: Long): String {
        val step = mapOf("1min" to 60_000L, "5min" to 300_000L, "15min" to 900_000L, "1hour" to 3_600_000L, "4hour" to 14_400_000L, "1day" to 86_400_000L).getValue(type)
        val list = rows(symbol.substringBefore("-"), step, startAt * 1000, endAt * 1000 - 1).takeLast(1500).reversed()
        // KuCoin order: time(s), open, close, high, low, volume, turnover
        val data = list.joinToString(",") { r -> """["${r.t / 1000}","${r.o}","${r.c}","${r.h}","${r.l}","${r.v}","${r.v * r.c}"]""" }
        return """{"code":"200000","data":[$data]}"""
    }

    private fun gate(pair: String, interval: String, from: Long, to: Long): String {
        val step = tfMs.getValue(interval)
        val list = rows(pair.substringBefore("_"), step, from * 1000, to * 1000).take(1000)
        val now = serverClock()
        // Gate order: t(s), quote volume, close, high, low, open, base volume, window closed
        return "[" + list.joinToString(",") { r -> """["${r.t / 1000}","${r.v * r.c}","${r.c}","${r.h}","${r.l}","${r.o}","${r.v}","${r.t + step <= now}"]""" } + "]"
    }

    private fun binance(symbol: String, interval: String, startTime: Long, endTime: Long, limit: Int): String {
        val step = tfMs.getValue(interval)
        val list = rows(symbol.removeSuffix("USDT"), step, startTime, endTime).take(limit)
        return "[" + list.joinToString(",") { r -> """[${r.t},"${r.o}","${r.h}","${r.l}","${r.c}","${r.v}",${r.t + step - 1},"0",10,"0","0","0"]""" } + "]"
    }

    /** Deterministic book around the current price: level k at ±0.01 %·k with k × 0.5 units. */
    fun bookLevels(baseAsset: String): Pair<List<Pair<Double, Double>>, List<Pair<Double, Double>>> {
        val p = price(baseAsset, serverClock())
        val asks = (1..20).map { k -> p * (1 + 0.0001 * k) to 0.5 * k }
        val bids = (1..20).map { k -> p * (1 - 0.0001 * k) to 0.5 * k }
        return bids to asks
    }

    private fun book(format: String, baseAsset: String): String {
        val (bids, asks) = bookLevels(baseAsset)
        fun arr(l: List<Pair<Double, Double>>, extra: String = "") = l.joinToString(",", "[", "]") { (px, q) -> """["$px","$q"$extra]""" }
        return when (format) {
            "okx" -> """{"code":"0","msg":"","data":[{"asks":${arr(asks, ",\"0\",\"1\"")},"bids":${arr(bids, ",\"0\",\"1\"")},"ts":"${serverClock()}"}]}"""
            "bybit" -> """{"retCode":0,"retMsg":"OK","result":{"s":"X","b":${arr(bids)},"a":${arr(asks)},"ts":${serverClock()}}}"""
            "kucoin" -> """{"code":"200000","data":{"time":${serverClock()},"bids":${arr(bids)},"asks":${arr(asks)}}}"""
            else -> """{"lastUpdateId":1,"bids":${arr(bids)},"asks":${arr(asks)}}"""
        }
    }

    // ---------- FastAPI backend ----------

    private fun health() = """{"status":"ok","version":"1.0.0","server_time":${System.currentTimeMillis()},
        "server_time_iso":"x","database":"ok","exchange":"binance","exchange_ok":true,"engine_running":true,
        "last_sync":null,"symbols":["BTC/USDT","ETH/USDT","SOL/USDT"]}"""

    private val backendBase = mapOf("BTC/USDT" to 95000.0, "ETH/USDT" to 3400.0, "SOL/USDT" to 180.0)

    private fun tickers(): String {
        val now = System.currentTimeMillis()
        val items = backendBase.entries.mapIndexed { i, (sym, p) ->
            val pct = listOf(2.5, -1.25, 0.4)[i]
            val open = p / (1 + pct / 100)
            """{"symbol":"$sym","last_price":$p,"open_24h":$open,"high_24h":${p * 1.02},"low_24h":${open * 0.98},
               "change_24h":${p - open},"change_pct_24h":$pct,"volume_24h":12345.6,"last_candle_close_time":${now - 30_000},"is_stale":false}"""
        }
        return """{"server_time":$now,"market_trend":"bullish","tickers":[${items.joinToString(",")}]}"""
    }

    private fun backendCandles(symbol: String, tf: String, limit: Int): String {
        val step = tfMs.getValue(tf)
        val p0 = backendBase.getValue(symbol)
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
