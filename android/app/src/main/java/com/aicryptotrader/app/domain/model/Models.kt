package com.aicryptotrader.app.domain.model

/** One closed OHLCV candle. [time] is the candle open time in UTC milliseconds. */
data class Candle(
    val time: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
)

enum class Timeframe(val code: String, val millis: Long) {
    M1("1m", 60_000L),
    M5("5m", 5 * 60_000L),
    M15("15m", 15 * 60_000L),
    H1("1h", 60 * 60_000L),
    H4("4h", 4 * 60 * 60_000L),
    D1("1d", 24 * 60 * 60_000L);

    companion object {
        fun fromCode(code: String): Timeframe? = entries.firstOrNull { it.code == code }
    }
}

data class Ticker(
    val symbol: String,
    val lastPrice: Double,
    val open24h: Double,
    val high24h: Double,
    val low24h: Double,
    val change24h: Double,
    val changePct24h: Double,
    val volume24h: Double,
    /** Close time (UTC ms) of the newest candle used by the backend. */
    val lastCandleCloseTime: Long,
    val isStale: Boolean,
) {
    val base: String get() = symbol.substringBefore('/')
}

enum class MarketTrend { BULLISH, BEARISH, NEUTRAL, UNKNOWN;
    companion object {
        fun from(raw: String?): MarketTrend = when (raw?.lowercase()) {
            "bullish" -> BULLISH
            "bearish" -> BEARISH
            "neutral" -> NEUTRAL
            else -> UNKNOWN
        }
    }
}

data class MarketSnapshot(
    val tickers: List<Ticker>,
    val trend: MarketTrend,
    /** Device time (ms) when this data was received from the backend. */
    val fetchedAt: Long,
    /** True when the data comes from the local cache because the backend is unreachable. */
    val fromCache: Boolean,
)

data class HealthInfo(
    val version: String,
    val databaseOk: Boolean,
    val exchange: String,
    val exchangeOk: Boolean,
    val symbols: List<String>,
    val latencyMs: Long,
)

sealed interface ConnectionState {
    data object Unknown : ConnectionState
    data object Connecting : ConnectionState
    data class Connected(val since: Long) : ConnectionState
    data class Disconnected(val error: AppError, val retryInSec: Int?) : ConnectionState
}

/** UI-agnostic error categories; mapped to Turkish text in the UI layer. */
sealed interface AppError {
    data object Timeout : AppError
    data object Unreachable : AppError
    data object InvalidUrl : AppError
    data class Http(val code: Int) : AppError
    data object InvalidResponse : AppError
    data object NoData : AppError
    data class Unknown(val message: String?) : AppError
}

class InvalidResponseException(message: String) : Exception(message)
