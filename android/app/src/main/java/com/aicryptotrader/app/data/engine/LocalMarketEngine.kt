package com.aicryptotrader.app.data.engine

import com.aicryptotrader.app.data.local.EngineCandleDao
import com.aicryptotrader.app.data.local.EngineCandleEntity
import com.aicryptotrader.app.domain.model.Candle
import com.aicryptotrader.app.domain.model.InvalidResponseException
import com.aicryptotrader.app.domain.model.MarketTrend
import com.aicryptotrader.app.domain.model.Ticker
import com.aicryptotrader.app.domain.model.Timeframe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import retrofit2.HttpException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * On-device port of the Python Market Data Engine, exchange-agnostic.
 *
 * - Downloads candles from a public, key-less exchange API ([CandleProvider]) and keeps
 *   them in Room (SQLite replaces PostgreSQL on the phone). Candles are stored per
 *   exchange, so series from different exchanges are never mixed.
 * - Only *closed* candles are stored: a candle opened at t is closed when
 *   t + timeframe ≤ the exchange's own clock (HTTP Date header). The forming candle is dropped.
 * - Incremental sync: only candles after the newest stored one are fetched.
 * - 24h statistics come from closed 1m candles over a rolling 24h window, exactly
 *   like the backend's /api/v1/tickers.
 * - "Automatic" mode tries exchanges in order and sticks with the first that answers.
 */
class LocalMarketEngine(
    private val dao: EngineCandleDao,
    private val providers: List<CandleProvider>,
    /** null = automatic (failover in [providers] order), otherwise only that exchange. */
    private val choice: suspend () -> Exchange?,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val clockOffset = ConcurrentHashMap<Exchange, Long>()

    private val _active = MutableStateFlow<Exchange?>(null)
    /** Exchange that served the most recent successful request. */
    val active: StateFlow<Exchange?> = _active.asStateFlow()

    private suspend fun candidates(): List<CandleProvider> {
        val chosen = choice()
        if (chosen != null) return providers.filter { it.exchange == chosen }
        val current = _active.value
        return providers.sortedBy { if (it.exchange == current) -1 else providers.indexOf(it) }
    }

    /** Runs [block] with the first exchange that answers; the error of the last one is rethrown. */
    private suspend fun <T> withExchange(block: suspend (CandleProvider) -> T): T {
        var last: Exception? = null
        for (p in candidates()) {
            try {
                val r = block(p)
                _active.value = p.exchange
                return r
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                last = e
            } catch (e: InvalidResponseException) {
                last = e
            } catch (e: HttpException) {
                last = e
            }
        }
        throw last ?: IOException("no exchange configured")
    }

    private fun serverNow(ex: Exchange) = clock() + (clockOffset[ex] ?: 0L)

    /** Ensures at least [minCount] recent closed candles of [p] are stored and current. */
    private suspend fun sync(p: CandleProvider, symbol: String, tf: Timeframe, minCount: Int) {
        val ex = p.exchange.name
        locks.getOrPut("$ex|$symbol|${tf.code}") { Mutex() }.withLock {
            val step = tf.millis
            val now = serverNow(p.exchange)
            val lastClosedOpen = now - now % step - step
            val windowStart = lastClosedOpen - step * (minCount - 1)
            val last = dao.lastTime(ex, symbol, tf.code)
            val count = dao.count(ex, symbol, tf.code)
            var since = when {
                last == null -> windowStart
                // Stored data too old (gap) or too short → start a fresh window.
                last + step < windowStart || (count < minCount && dao.firstTime(ex, symbol, tf.code)!! > windowStart) -> {
                    dao.clear(ex, symbol, tf.code); windowStart
                }
                else -> last + step
            }
            var pages = 0
            val maxPages = (minCount + p.maxPerRequest - 1) / p.maxPerRequest + 2
            while (since <= lastClosedOpen && pages < maxPages) {
                val to = minOf(since + (p.maxPerRequest - 1) * step, lastClosedOpen)
                val batch = p.fetchWindow(symbol, tf, since, to)
                val serverTime = batch.serverTimeMs ?: now
                batch.serverTimeMs?.let { clockOffset[p.exchange] = it - clock() }
                val closed = batch.candles
                    .filter { it.time in since..to && it.time % step == 0L && it.time + step <= serverTime && isValid(it) }
                    .distinctBy { it.time }
                if (closed.isNotEmpty()) {
                    dao.upsert(closed.map { EngineCandleEntity(ex, symbol, tf.code, it.time, it.open, it.high, it.low, it.close, it.volume) })
                }
                since = to + step
                pages++
            }
            dao.trim(ex, symbol, tf.code, keep = maxOf(minCount, KEEP_MIN))
        }
    }

    suspend fun candles(symbol: String, tf: Timeframe, limit: Int): List<Candle> = withExchange { p ->
        sync(p, symbol, tf, limit)
        dao.latest(p.exchange.name, symbol, tf.code, limit).map { it.toDomain() }
            .ifEmpty { throw InvalidResponseException("no candles") }
    }

    suspend fun tickers(symbols: List<String>): Pair<List<Ticker>, MarketTrend> = withExchange { p ->
        // Contact the exchange on every refresh: refreshes its clock offset and detects a lost
        // connection even when no new candle has closed since the last sync.
        probe(p)
        val out = symbols.map { symbol ->
            sync(p, symbol, Timeframe.M1, PER_DAY_1M)
            val rows = dao.latest(p.exchange.name, symbol, Timeframe.M1.code, PER_DAY_1M).map { it.toDomain() }
            computeTicker(symbol, rows, serverNow(p.exchange)) ?: throw InvalidResponseException("no candles for $symbol")
        }
        out to trendOf(out)
    }

    private suspend fun probe(p: CandleProvider) {
        val now = serverNow(p.exchange)
        val to = now - now % 60_000L - 60_000L
        val batch = p.fetchWindow(DEFAULT_SYMBOLS[0], Timeframe.M1, to - 2 * 60_000L, to)
        batch.serverTimeMs?.let { clockOffset[p.exchange] = it - clock() }
        if (batch.candles.none(::isValid)) throw InvalidResponseException("no candles")
    }

    /**
     * Downloads [days] of closed candles for model training (not stored: training data can be
     * far larger than the cache). Uses the same exchange-selection/failover as everything else.
     * Returns the exchange that served the data and the candles in ascending order.
     */
    suspend fun history(
        symbol: String,
        tf: Timeframe,
        days: Int,
        onProgress: (Float) -> Unit = {},
    ): Pair<Exchange, List<Candle>> = withExchange { p ->
        val step = tf.millis
        val now = serverNow(p.exchange)
        val lastClosedOpen = now - now % step - step
        val wanted = days * 86_400_000L / step
        val bars = p.maxHistoryBars?.let { minOf(wanted, it.toLong()) } ?: wanted
        val start = lastClosedOpen - (bars - 1) * step
        val out = ArrayList<Candle>()
        var since = start
        while (since <= lastClosedOpen) {
            val to = minOf(since + (p.maxPerRequest - 1) * step, lastClosedOpen)
            val batch = p.fetchWindow(symbol, tf, since, to)
            val serverTime = batch.serverTimeMs ?: now
            out += batch.candles.filter { it.time in since..to && it.time % step == 0L && it.time + step <= serverTime && isValid(it) }
            since = to + step
            onProgress(((since - start).toFloat() / (lastClosedOpen - start + step)).coerceIn(0f, 1f))
        }
        p.exchange to out.distinctBy { it.time }.sortedBy { it.time }
    }

    /** Live top-of-book from the selected / first reachable exchange. */
    suspend fun orderBook(symbol: String, depth: Int = 20): Pair<Exchange, OrderBook> = withExchange { p ->
        val b = p.orderBook(symbol, depth)
        if (b.bids.isEmpty() || b.asks.isEmpty()) throw InvalidResponseException("empty book")
        p.exchange to b
    }

    /** Checks that an exchange answers; returns the one that did. */
    suspend fun ping(): Exchange = withExchange { p -> probe(p); p.exchange }

    companion object {
        val DEFAULT_SYMBOLS = listOf("BTC/USDT", "ETH/USDT", "SOL/USDT")
        const val KEEP_MIN = 1500
        const val PER_DAY_1M = 1440
        private const val DAY_MS = 86_400_000L
        private const val STALE_AFTER_MS = 180_000L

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
