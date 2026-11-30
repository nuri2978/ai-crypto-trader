package com.aicryptotrader.app.data.engine

import com.aicryptotrader.app.domain.model.Candle
import com.aicryptotrader.app.domain.model.InvalidResponseException
import com.aicryptotrader.app.domain.model.Timeframe
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.HttpException
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Exchanges whose public market-data REST APIs need no API key. */
enum class Exchange(val displayName: String) {
    OKX("OKX"),
    BYBIT("Bybit"),
    KUCOIN("KuCoin"),
    GATE("Gate.io"),
    BINANCE("Binance"),
}

/** One price level of an order book. */
data class BookLevel(val price: Double, val quantity: Double)

/** Top of the order book: bids best-first (highest), asks best-first (lowest). */
data class OrderBook(val bids: List<BookLevel>, val asks: List<BookLevel>, val serverTimeMs: Long?) {
    val bestBid get() = bids.firstOrNull()?.price
    val bestAsk get() = asks.firstOrNull()?.price
    val mid get() = if (bestBid != null && bestAsk != null) (bestBid!! + bestAsk!!) / 2 else null
    val spreadPct get() = mid?.let { m -> (bestAsk!! - bestBid!!) / m * 100 }
}

/** Candles plus the exchange's own clock (HTTP Date header), used to decide which candles are closed. */
data class CandleBatch(val candles: List<Candle>, val serverTimeMs: Long?)

/**
 * One exchange's public kline endpoint. [fetchWindow] returns the candles whose open time
 * lies in [fromMs, toMs] (both aligned to the timeframe); it may include the still-forming
 * candle — the engine drops it using the server time.
 */
interface CandleProvider {
    val exchange: Exchange
    /** Max candles requested per call; the engine never asks for a wider window. */
    val maxPerRequest: Int
    /** How far back (in candles from now) the exchange serves history, or null if unlimited. */
    val maxHistoryBars: Int? get() = null
    suspend fun fetchWindow(symbol: String, tf: Timeframe, fromMs: Long, toMs: Long): CandleBatch
    suspend fun orderBook(symbol: String, depth: Int = 20): OrderBook
}

/** Parses [[price, qty, …], …] arrays (strings or numbers) and sorts best-first. */
internal fun parseLevels(arr: JsonArray?, bids: Boolean): List<BookLevel> =
    (arr ?: JsonArray(emptyList())).mapNotNull { e ->
        val a = e as? JsonArray ?: return@mapNotNull null
        val p = a[0].jsonPrimitive.content.toDoubleOrNull(); val q = a[1].jsonPrimitive.content.toDoubleOrNull()
        if (p == null || q == null || p <= 0 || q <= 0) null else BookLevel(p, q)
    }.let { l -> if (bids) l.sortedByDescending { it.price } else l.sortedBy { it.price } }

/** Minimal JSON GET over OkHttp that also returns the server's Date header. */
class HttpJson(private val client: OkHttpClient) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun get(url: String, params: Map<String, Any>): Pair<JsonElement, Long?> {
        val u = url.toHttpUrl().newBuilder().apply { params.forEach { (k, v) -> addQueryParameter(k, v.toString()) } }.build()
        val response = client.newCall(Request.Builder().url(u).header("Accept", "application/json").build()).await()
        response.use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw HttpException(retrofit2.Response.error<Any>(r.code, body.toResponseBody(null)))
            val element = try { json.parseToJsonElement(body) } catch (e: Exception) { throw InvalidResponseException("not JSON") }
            return element to r.headers.getDate("Date")?.time
        }
    }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) { cont.resume(response) }
        })
    }
}

private fun JsonElement.str(i: Int) = jsonArray[i].jsonPrimitive.content
private fun JsonElement.dbl(i: Int) = str(i).toDouble()
private fun JsonElement.lng(i: Int) = str(i).toLong()

private fun JsonElement.dataArray(key: String, okCheck: (JsonObject) -> Boolean = { true }): JsonArray {
    val o = this as? JsonObject ?: throw InvalidResponseException("object expected")
    if (!okCheck(o)) throw InvalidResponseException("exchange error: ${o["msg"] ?: o["retMsg"] ?: o["code"]}")
    return o[key] as? JsonArray ?: throw InvalidResponseException("$key missing")
}

private fun pair(symbol: String, sep: String) = symbol.replace("/", sep)

/** https://www.okx.com/api/v5/market/candles — rows newest first: [ts, o, h, l, c, vol, volCcy, volCcyQuote, confirm]. */
class OkxProvider(private val http: HttpJson, private val base: () -> String = { "https://www.okx.com/" }) : CandleProvider {
    override val exchange = Exchange.OKX
    override val maxPerRequest = 100

    private fun bar(tf: Timeframe) = when (tf) {
        Timeframe.M1 -> "1m"; Timeframe.M5 -> "5m"; Timeframe.M15 -> "15m"
        Timeframe.H1 -> "1H"; Timeframe.H4 -> "4H"; Timeframe.D1 -> "1Dutc"
    }

    override suspend fun fetchWindow(symbol: String, tf: Timeframe, fromMs: Long, toMs: Long): CandleBatch {
        // "candles" serves the latest 1440 bars; older windows need "history-candles".
        val recent = fromMs >= System.currentTimeMillis() - 1400 * tf.millis
        val path = if (recent) "api/v5/market/candles" else "api/v5/market/history-candles"
        val (el, date) = http.get(
            base() + path,
            mapOf("instId" to pair(symbol, "-"), "bar" to bar(tf), "before" to fromMs - 1, "after" to toMs + 1, "limit" to maxPerRequest),
        )
        val rows = el.dataArray("data") { it["code"]?.jsonPrimitive?.content == "0" }
        return CandleBatch(rows.map { Candle(it.lng(0), it.dbl(1), it.dbl(2), it.dbl(3), it.dbl(4), it.dbl(5)) }, date)
    }

    override suspend fun orderBook(symbol: String, depth: Int): OrderBook {
        val (el, date) = http.get(base() + "api/v5/market/books", mapOf("instId" to pair(symbol, "-"), "sz" to depth))
        val b = el.dataArray("data") { it["code"]?.jsonPrimitive?.content == "0" }.firstOrNull()?.jsonObject
            ?: throw InvalidResponseException("empty book")
        return OrderBook(parseLevels(b["bids"] as? JsonArray, true), parseLevels(b["asks"] as? JsonArray, false), date)
    }
}

/** https://api.bybit.com/v5/market/kline (spot) — result.list newest first: [start, o, h, l, c, volume, turnover]. */
class BybitProvider(private val http: HttpJson, private val base: () -> String = { "https://api.bybit.com/" }) : CandleProvider {
    override val exchange = Exchange.BYBIT
    override val maxPerRequest = 1000

    private fun interval(tf: Timeframe) = when (tf) {
        Timeframe.M1 -> "1"; Timeframe.M5 -> "5"; Timeframe.M15 -> "15"
        Timeframe.H1 -> "60"; Timeframe.H4 -> "240"; Timeframe.D1 -> "D"
    }

    override suspend fun fetchWindow(symbol: String, tf: Timeframe, fromMs: Long, toMs: Long): CandleBatch {
        val (el, date) = http.get(
            base() + "v5/market/kline",
            mapOf("category" to "spot", "symbol" to pair(symbol, ""), "interval" to interval(tf), "start" to fromMs, "end" to toMs, "limit" to maxPerRequest),
        )
        val o = el as? JsonObject ?: throw InvalidResponseException("object expected")
        if (o["retCode"]?.jsonPrimitive?.content != "0") throw InvalidResponseException("bybit: ${o["retMsg"]}")
        val rows = o["result"]?.jsonObject?.get("list") as? JsonArray ?: throw InvalidResponseException("list missing")
        return CandleBatch(rows.map { Candle(it.lng(0), it.dbl(1), it.dbl(2), it.dbl(3), it.dbl(4), it.dbl(5)) }, date)
    }

    override suspend fun orderBook(symbol: String, depth: Int): OrderBook {
        val (el, date) = http.get(base() + "v5/market/orderbook", mapOf("category" to "spot", "symbol" to pair(symbol, ""), "limit" to depth))
        val o = el as? JsonObject ?: throw InvalidResponseException("object expected")
        if (o["retCode"]?.jsonPrimitive?.content != "0") throw InvalidResponseException("bybit: ${o["retMsg"]}")
        val r = o["result"]?.jsonObject ?: throw InvalidResponseException("result missing")
        return OrderBook(parseLevels(r["b"] as? JsonArray, true), parseLevels(r["a"] as? JsonArray, false), date)
    }
}

/** https://api.kucoin.com/api/v1/market/candles — newest first: [time(s), open, CLOSE, HIGH, LOW, volume, turnover]. */
class KucoinProvider(private val http: HttpJson, private val base: () -> String = { "https://api.kucoin.com/" }) : CandleProvider {
    override val exchange = Exchange.KUCOIN
    override val maxPerRequest = 1500

    private fun type(tf: Timeframe) = when (tf) {
        Timeframe.M1 -> "1min"; Timeframe.M5 -> "5min"; Timeframe.M15 -> "15min"
        Timeframe.H1 -> "1hour"; Timeframe.H4 -> "4hour"; Timeframe.D1 -> "1day"
    }

    override suspend fun fetchWindow(symbol: String, tf: Timeframe, fromMs: Long, toMs: Long): CandleBatch {
        val (el, date) = http.get(
            base() + "api/v1/market/candles",
            // endAt is exclusive-ish on KuCoin: extend by one step so the window's last candle is included.
            mapOf("symbol" to pair(symbol, "-"), "type" to type(tf), "startAt" to fromMs / 1000, "endAt" to (toMs + tf.millis) / 1000),
        )
        val rows = el.dataArray("data") { it["code"]?.jsonPrimitive?.content == "200000" }
        return CandleBatch(rows.map { Candle(it.lng(0) * 1000, it.dbl(1), it.dbl(3), it.dbl(4), it.dbl(2), it.dbl(5)) }, date)
    }

    override suspend fun orderBook(symbol: String, depth: Int): OrderBook {
        val (el, date) = http.get(base() + "api/v1/market/orderbook/level2_20", mapOf("symbol" to pair(symbol, "-")))
        val o = el as? JsonObject ?: throw InvalidResponseException("object expected")
        if (o["code"]?.jsonPrimitive?.content != "200000") throw InvalidResponseException("kucoin: ${o["msg"]}")
        val d = o["data"]?.jsonObject ?: throw InvalidResponseException("data missing")
        return OrderBook(parseLevels(d["bids"] as? JsonArray, true).take(depth), parseLevels(d["asks"] as? JsonArray, false).take(depth), date)
    }
}

/** https://api.gateio.ws/api/v4/spot/candlesticks — ascending: [t(s), quoteVol, CLOSE, HIGH, LOW, OPEN, baseVol, closed]. */
class GateProvider(private val http: HttpJson, private val base: () -> String = { "https://api.gateio.ws/" }) : CandleProvider {
    override val exchange = Exchange.GATE
    override val maxPerRequest = 1000
    // Gate rejects candles more than 10 000 points in the past.
    override val maxHistoryBars = 9_990

    override suspend fun fetchWindow(symbol: String, tf: Timeframe, fromMs: Long, toMs: Long): CandleBatch {
        val (el, date) = http.get(
            base() + "api/v4/spot/candlesticks",
            mapOf("currency_pair" to pair(symbol, "_"), "interval" to tf.code, "from" to fromMs / 1000, "to" to toMs / 1000),
        )
        val rows = el as? JsonArray ?: throw InvalidResponseException("array expected")
        return CandleBatch(rows.map { Candle(it.lng(0) * 1000, it.dbl(5), it.dbl(3), it.dbl(4), it.dbl(2), it.dbl(6)) }, date)
    }

    override suspend fun orderBook(symbol: String, depth: Int): OrderBook {
        val (el, date) = http.get(base() + "api/v4/spot/order_book", mapOf("currency_pair" to pair(symbol, "_"), "limit" to depth))
        val o = el as? JsonObject ?: throw InvalidResponseException("object expected")
        return OrderBook(parseLevels(o["bids"] as? JsonArray, true), parseLevels(o["asks"] as? JsonArray, false), date)
    }
}

/** https://data-api.binance.vision/api/v3/klines — ascending: [openTime, o, h, l, c, volume, closeTime, …]. */
class BinanceProvider(private val http: HttpJson, private val base: () -> String = { "https://data-api.binance.vision/" }) : CandleProvider {
    override val exchange = Exchange.BINANCE
    override val maxPerRequest = 1000

    override suspend fun fetchWindow(symbol: String, tf: Timeframe, fromMs: Long, toMs: Long): CandleBatch {
        val (el, date) = http.get(
            base() + "api/v3/klines",
            mapOf("symbol" to pair(symbol, ""), "interval" to tf.code, "startTime" to fromMs, "endTime" to toMs + tf.millis - 1, "limit" to maxPerRequest),
        )
        val rows = el as? JsonArray ?: throw InvalidResponseException("array expected")
        return CandleBatch(rows.map { Candle(it.lng(0), it.dbl(1), it.dbl(2), it.dbl(3), it.dbl(4), it.dbl(5)) }, date)
    }

    override suspend fun orderBook(symbol: String, depth: Int): OrderBook {
        val (el, date) = http.get(base() + "api/v3/depth", mapOf("symbol" to pair(symbol, ""), "limit" to depth))
        val o = el as? JsonObject ?: throw InvalidResponseException("object expected")
        return OrderBook(parseLevels(o["bids"] as? JsonArray, true), parseLevels(o["asks"] as? JsonArray, false), date)
    }
}
