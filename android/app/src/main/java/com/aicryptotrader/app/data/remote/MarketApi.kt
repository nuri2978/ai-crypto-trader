package com.aicryptotrader.app.data.remote

import com.aicryptotrader.app.domain.model.Candle
import com.aicryptotrader.app.domain.model.InvalidResponseException
import com.aicryptotrader.app.domain.model.MarketTrend
import com.aicryptotrader.app.domain.model.Ticker
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.GET
import retrofit2.http.Query
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

// ---------- DTOs (mirror backend/app/api.py) ----------

@Serializable
data class HealthDto(
    val status: String,
    val version: String = "",
    @SerialName("server_time") val serverTime: Long = 0,
    val database: String = "error",
    val exchange: String = "",
    @SerialName("exchange_ok") val exchangeOk: Boolean = false,
    @SerialName("engine_running") val engineRunning: Boolean = false,
    @SerialName("last_sync") val lastSync: Long? = null,
    val symbols: List<String> = emptyList(),
)

@Serializable
data class TickerDto(
    val symbol: String,
    @SerialName("last_price") val lastPrice: Double,
    @SerialName("open_24h") val open24h: Double,
    @SerialName("high_24h") val high24h: Double,
    @SerialName("low_24h") val low24h: Double,
    @SerialName("change_24h") val change24h: Double,
    @SerialName("change_pct_24h") val changePct24h: Double,
    @SerialName("volume_24h") val volume24h: Double,
    @SerialName("last_candle_close_time") val lastCandleCloseTime: Long,
    @SerialName("is_stale") val isStale: Boolean = false,
)

@Serializable
data class TickersDto(
    @SerialName("server_time") val serverTime: Long,
    @SerialName("market_trend") val marketTrend: String = "unknown",
    val tickers: List<TickerDto>,
)

@Serializable
data class CandleDto(val t: Long, val o: Double, val h: Double, val l: Double, val c: Double, val v: Double)

@Serializable
data class CandlesDto(
    val symbol: String,
    val timeframe: String,
    @SerialName("server_time") val serverTime: Long = 0,
    val candles: List<CandleDto>,
)

// ---------- Retrofit ----------

interface MarketApi {
    @GET("api/v1/health")
    suspend fun health(): HealthDto

    @GET("api/v1/tickers")
    suspend fun tickers(): TickersDto

    @GET("api/v1/candles")
    suspend fun candles(
        @Query("symbol") symbol: String,
        @Query("timeframe") timeframe: String,
        @Query("limit") limit: Int,
    ): CandlesDto
}

/** Builds (and caches) one Retrofit client per backend base URL. */
class MarketApiFactory(private val client: OkHttpClient = defaultClient()) {
    private val cache = ConcurrentHashMap<String, MarketApi>()

    fun forBaseUrl(baseUrl: String): MarketApi = cache.getOrPut(baseUrl) {
        Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(MarketApi::class.java)
    }

    companion object {
        val json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            explicitNulls = false
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            // No logging interceptor: nothing sensitive is sent, but logs stay clean by policy.
            .build()
    }
}

// ---------- Validation + mapping ----------

object ResponseValidator {
    private fun Double.ok() = isFinite() && this > 0.0

    fun isValid(c: CandleDto): Boolean =
        c.t > 0 && c.o.ok() && c.h.ok() && c.l.ok() && c.c.ok() && c.v.isFinite() && c.v >= 0.0 &&
            c.h >= maxOf(c.o, c.c, c.l) && c.l <= minOf(c.o, c.c)

    fun isValid(t: TickerDto): Boolean =
        t.symbol.contains('/') && t.lastPrice.ok() && t.open24h.ok() && t.high24h.ok() && t.low24h.ok() &&
            t.high24h >= t.low24h && t.changePct24h.isFinite() && t.change24h.isFinite() &&
            t.volume24h.isFinite() && t.volume24h >= 0 && t.lastCandleCloseTime > 0

    /** Drops invalid rows, sorts by time and removes duplicates. Fails if nothing valid remains. */
    fun candles(dto: CandlesDto): List<Candle> {
        val valid = dto.candles.filter(::isValid)
        if (dto.candles.isNotEmpty() && valid.isEmpty()) throw InvalidResponseException("no valid candles")
        return valid.distinctBy { it.t }.sortedBy { it.t }.map { Candle(it.t, it.o, it.h, it.l, it.c, it.v) }
    }

    fun tickers(dto: TickersDto): Pair<List<Ticker>, MarketTrend> {
        val valid = dto.tickers.filter(::isValid)
        if (dto.tickers.isNotEmpty() && valid.isEmpty()) throw InvalidResponseException("no valid tickers")
        return valid.map {
            Ticker(
                symbol = it.symbol,
                lastPrice = it.lastPrice,
                open24h = it.open24h,
                high24h = it.high24h,
                low24h = it.low24h,
                change24h = it.change24h,
                changePct24h = it.changePct24h,
                volume24h = it.volume24h,
                lastCandleCloseTime = it.lastCandleCloseTime,
                isStale = it.isStale,
            )
        } to MarketTrend.from(dto.marketTrend)
    }
}
