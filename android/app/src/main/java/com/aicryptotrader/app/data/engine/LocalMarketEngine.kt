package com.aicryptotrader.app.data.engine

import com.aicryptotrader.app.data.local.EngineCandleDao
import com.aicryptotrader.app.data.local.EngineCandleEntity
import com.aicryptotrader.app.domain.model.Candle
import com.aicryptotrader.app.domain.model.InvalidResponseException
import com.aicryptotrader.app.domain.model.MarketTrend
import com.aicryptotrader.app.domain.model.Ticker
import com.aicryptotrader.app.domain.model.Timeframe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.OkHttpClient
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.GET
import retrofit2.http.Query
import okhttp3.MediaType.Companion.toMediaType
import com.aicryptotrader.app.data.remote.MarketApiFactory
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Binance public market-data REST API (no API key). */
interface BinanceApi {
    @GET("api/v3/time")
    suspend fun time(): JsonObject

    /** Rows: [openTime, open, high, low, close, volume, closeTime, …] (prices as strings). */
    @GET("api/v3/klines")
    suspend fun klines(
        @Query("symbol") symbol: String,
        @Query("interval") interval: String,
        @Query("startTime") startTime: Long?,
        @Query("limit") limit: Int,
    ): JsonArray
}

/**
 * On-device port of the Python Market Data Engine.
 *
 * - Downloads historical candles from Binance and keeps them in Room (SQLite
 *   replaces PostgreSQL on the phone).
 * - Only *closed* candles are stored: a candle opened at t is closed when
 *   t + timeframe ≤ Binance server time. The forming candle is always dropped.
 * - Incremental sync: only candles after the newest stored one are fetched.
 * - 24h statistics are computed from closed 1m candles over a rolling 24h window,
 *   exactly like the backend's /api/v1/tickers.
 *
 * Reads only public market data; no API key or secret exists anywhere in the app.
 */
class LocalMarketEngine(
    private val dao: EngineCandleDao,
    private val client: OkHttpClient,
    /** Tried in order until one answers (mirrors and the market-data-only host). */
    private val baseUrls: () -> List<String> = { DEFAULT_BASE_URLS },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val apis = ConcurrentHashMap<String, BinanceApi>()
    private val locks = ConcurrentHashMap<String, Mutex>()
    @Volatile private var preferredUrl: String? = null
    @Volatile private var clockOffsetMs = 0L
    @Volatile private var clockSyncedAt = 0L

    private fun api(url: String) = apis.getOrPut(url) {
        Retrofit.Builder().baseUrl(url).client(client)
            .addConverterFactory(MarketApiFactory.json.asConverterFactory("application/json".toMediaType()))
            .build().create(BinanceApi::class.java)
    }

    /** Runs [block] against the first reachable Binance host, remembering the one that worked. */
    private suspend fun <T> withBinance(block: suspend (BinanceApi) -> T): T {
        val urls = baseUrls().let { list -> preferredUrl?.takeIf { it in list }?.let { listOf(it) + (list - it) } ?: list }
        var last: Exception? = null
        for (url in urls) {
            try {
                val r = block(api(url))
                preferredUrl = url
                return r
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                last = e // host unreachable → try next
            } catch (e: HttpException) {
                if (e.code() == 451 || e.code() == 403 || e.code() >= 500) last = e else throw e
            }
        }
        throw last ?: IOException("No Binance host configured")
    }

    /** Binance server time (device clocks can be off); refreshed every 10 minutes. */
    suspend fun serverNow(): Long {
        val now = clock()
        if (now - clockSyncedAt > 10 * 60_000L || clockSyncedAt == 0L) {
            val server = withBinance { it.time() }["serverTime"]?.jsonPrimitive?.long
                ?: throw InvalidResponseException("serverTime missing")
            clockOffsetMs = server - clock()
            clockSyncedAt = now
        }
        return clock() + clockOffsetMs
    }

    /** Checks Binance reachability; returns the host that answered. */
    suspend fun ping(): String {
        clockSyncedAt = 0L
        serverNow()
        return preferredUrl ?: baseUrls().first()
    }

    /** Ensures at least [minCount] recent closed candles are stored and up to date. */
    suspend fun sync(symbol: String, tf: Timeframe, minCount: Int) {
        locks.getOrPut("$symbol|${tf.code}") { Mutex() }.withLock {
            val now = serverNow()
            val step = tf.millis
            val lastClosedOpen = now - now % step - step
            val windowStart = lastClosedOpen - step * (minCount - 1)
            val last = dao.lastTime(symbol, tf.code)
            val count = dao.count(symbol, tf.code)
            var since = when {
                last == null -> windowStart
                // Stored data too old (gap) or too short → start a fresh window.
                last + step < windowStart || (count < minCount && dao.firstTime(symbol, tf.code)!! > windowStart) -> {
                    dao.clear(symbol, tf.code); windowStart
                }
                else -> last + step
            }
            var pages = 0
            while (since <= lastClosedOpen && pages < MAX_PAGES) {
                val rows = withBinance { it.klines(symbol.replace("/", ""), tf.code, since, PAGE) }
                val parsed = parseKlines(rows).filter { it.time + step <= now && it.time >= since }
                if (parsed.isEmpty()) break
                dao.upsert(parsed.map { EngineCandleEntity(symbol, tf.code, it.time, it.open, it.high, it.low, it.close, it.volume) })
                since = parsed.last().time + step
                pages++
            }
            dao.trim(symbol, tf.code, keep = maxOf(minCount, KEEP_MIN))
        }
    }

    suspend fun candles(symbol: String, tf: Timeframe, limit: Int): List<Candle> {
        sync(symbol, tf, limit)
        return dao.latest(symbol, tf.code, limit).map { it.toDomain() }
    }

    suspend fun tickers(symbols: List<String>): Pair<List<Ticker>, MarketTrend> {
        // Always contact Binance once per refresh so connection loss is detected
        // even when no new candle has closed since the last sync.
        clockSyncedAt = 0L
        val now = serverNow()
        val out = symbols.map { symbol ->
            sync(symbol, Timeframe.M1, PER_DAY_1M)
            val rows = dao.latest(symbol, Timeframe.M1.code, PER_DAY_1M).map { it.toDomain() }
            computeTicker(symbol, rows, now) ?: throw InvalidResponseException("no candles for $symbol")
        }
        return out to trendOf(out)
    }

    companion object {
        val DEFAULT_SYMBOLS = listOf("BTC/USDT", "ETH/USDT", "SOL/USDT")
        val DEFAULT_BASE_URLS = listOf(
            "https://data-api.binance.vision/",
            "https://api.binance.com/",
            "https://api1.binance.com/",
            "https://api2.binance.com/",
            "https://api3.binance.com/",
        )
        const val PAGE = 1000
        const val MAX_PAGES = 5
        const val KEEP_MIN = 1500
        const val PER_DAY_1M = 1440
        private const val DAY_MS = 86_400_000L
        private const val STALE_AFTER_MS = 180_000L

        fun parseKlines(rows: JsonArray): List<Candle> = rows.mapNotNull { row ->
            val a = row as? JsonArray ?: return@mapNotNull null
            runCatching {
                Candle(
                    time = a[0].jsonPrimitive.long,
                    open = a[1].jsonPrimitive.content.toDouble(),
                    high = a[2].jsonPrimitive.content.toDouble(),
                    low = a[3].jsonPrimitive.content.toDouble(),
                    close = a[4].jsonPrimitive.content.toDouble(),
                    volume = a[5].jsonPrimitive.content.toDouble(),
                )
            }.getOrNull()?.takeIf(::isValid)
        }

        fun isValid(c: Candle): Boolean {
            fun Double.ok() = isFinite() && this > 0.0
            return c.time > 0 && c.open.ok() && c.high.ok() && c.low.ok() && c.close.ok() &&
                c.volume.isFinite() && c.volume >= 0 && c.high >= maxOf(c.open, c.close, c.low) && c.low <= minOf(c.open, c.close)
        }

        /** Same rules as backend/app/api.py::tickers (rolling 24h over closed 1m candles). */
        fun computeTicker(symbol: String, rows: List<Candle>, now: Long): Ticker? {
            if (rows.isEmpty()) return null
            val last = rows.last()
            val lastClose = last.time + Timeframe.M1.millis
            val window = rows.filter { it.time >= lastClose - DAY_MS }
            val first = window.first()
            val change = last.close - first.open
            return Ticker(
                symbol = symbol,
                lastPrice = last.close,
                open24h = first.open,
                high24h = window.maxOf { it.high },
                low24h = window.minOf { it.low },
                change24h = change,
                changePct24h = if (first.open != 0.0) change / first.open * 100 else 0.0,
                volume24h = window.sumOf { it.volume },
                lastCandleCloseTime = lastClose,
                isStale = now - lastClose > STALE_AFTER_MS + Timeframe.M1.millis,
            )
        }

        fun trendOf(tickers: List<Ticker>): MarketTrend {
            if (tickers.isEmpty()) return MarketTrend.UNKNOWN
            val avg = tickers.map { it.changePct24h }.average()
            return when {
                avg > 1.0 -> MarketTrend.BULLISH
                avg < -1.0 -> MarketTrend.BEARISH
                else -> MarketTrend.NEUTRAL
            }
        }
    }
}
