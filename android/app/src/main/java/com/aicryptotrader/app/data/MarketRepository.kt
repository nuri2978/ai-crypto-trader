package com.aicryptotrader.app.data

import com.aicryptotrader.app.data.local.AppDatabase
import com.aicryptotrader.app.data.local.CandleEntity
import com.aicryptotrader.app.data.local.TickerEntity
import com.aicryptotrader.app.data.remote.MarketApiFactory
import com.aicryptotrader.app.data.remote.ResponseValidator
import com.aicryptotrader.app.data.settings.SettingsRepository
import com.aicryptotrader.app.domain.model.AppError
import com.aicryptotrader.app.domain.model.Candle
import com.aicryptotrader.app.domain.model.ConnectionState
import com.aicryptotrader.app.domain.model.HealthInfo
import com.aicryptotrader.app.domain.model.InvalidResponseException
import com.aicryptotrader.app.domain.model.MarketSnapshot
import com.aicryptotrader.app.domain.model.MarketTrend
import com.aicryptotrader.app.domain.model.Timeframe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerializationException
import retrofit2.HttpException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Data plus an optional error. When [error] is set, [data] (if any) comes from the local cache. */
data class LoadResult<T>(val data: T?, val error: AppError?)

data class CandleSeries(
    val symbol: String,
    val timeframe: Timeframe,
    val candles: List<Candle>,
    val fetchedAt: Long,
    val fromCache: Boolean,
)

class MarketRepository(
    private val settings: SettingsRepository,
    private val apiFactory: MarketApiFactory,
    private val db: AppDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _connection = MutableStateFlow<ConnectionState>(ConnectionState.Unknown)
    val connection: StateFlow<ConnectionState> = _connection.asStateFlow()

    private val _symbols = MutableStateFlow(DEFAULT_SYMBOLS)
    /** Symbols reported by the backend (falls back to the V1.0 defaults). */
    val symbols: StateFlow<List<String>> = _symbols.asStateFlow()

    fun markRetrying(error: AppError, retryInSec: Int) {
        _connection.value = ConnectionState.Disconnected(error, retryInSec)
    }

    private suspend fun api() = apiFactory.forBaseUrl(settings.current().baseUrl)

    suspend fun loadTickers(): LoadResult<MarketSnapshot> {
        if (_connection.value !is ConnectionState.Connected) _connection.value = ConnectionState.Connecting
        return try {
            val dto = api().tickers()
            val (tickers, trend) = ResponseValidator.tickers(dto)
            val now = clock()
            db.tickerDao().replaceAll(tickers.map { TickerEntity.from(it, trend.name, now) })
            if (tickers.isNotEmpty()) _symbols.value = tickers.map { it.symbol }
            onSuccess()
            LoadResult(MarketSnapshot(tickers, trend, now, fromCache = false), null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val err = onFailure(e)
            val cached = db.tickerDao().all()
            val snap = if (cached.isEmpty()) null else MarketSnapshot(
                tickers = cached.map { it.toDomain() },
                trend = MarketTrend.from(cached.first().trend.lowercase()),
                fetchedAt = cached.maxOf { it.fetchedAt },
                fromCache = true,
            )
            LoadResult(snap, err)
        }
    }

    suspend fun loadCandles(symbol: String, timeframe: Timeframe, limit: Int): LoadResult<CandleSeries> {
        return try {
            val dto = api().candles(symbol, timeframe.code, limit)
            val candles = ResponseValidator.candles(dto)
            if (dto.timeframe != timeframe.code) throw InvalidResponseException("timeframe mismatch")
            val now = clock()
            db.candleDao().replace(
                symbol, timeframe.code,
                candles.map { CandleEntity(symbol, timeframe.code, it.time, it.open, it.high, it.low, it.close, it.volume, now) },
            )
            onSuccess()
            LoadResult(CandleSeries(symbol, timeframe, candles, now, fromCache = false), null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val err = onFailure(e)
            val cached = db.candleDao().latest(symbol, timeframe.code, limit)
            val series = if (cached.isEmpty()) null else CandleSeries(
                symbol, timeframe, cached.map { it.toDomain() }, cached.maxOf { it.fetchedAt }, fromCache = true,
            )
            LoadResult(series, err)
        }
    }

    /** Tests an arbitrary backend address without saving it (Settings → "Bağlantıyı test et"). */
    suspend fun testConnection(baseUrl: String): Result<HealthInfo> = try {
        val start = clock()
        val h = apiFactory.forBaseUrl(baseUrl).health()
        if (h.status !in setOf("ok", "degraded")) throw InvalidResponseException("bad status")
        Result.success(
            HealthInfo(h.version, h.database == "ok", h.exchange, h.exchangeOk, h.symbols, clock() - start)
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(ApiException(mapError(e)))
    }

    private fun onSuccess() {
        if (_connection.value !is ConnectionState.Connected) _connection.value = ConnectionState.Connected(clock())
    }

    private fun onFailure(e: Exception): AppError {
        val err = mapError(e)
        _connection.value = ConnectionState.Disconnected(err, null)
        return err
    }

    companion object {
        val DEFAULT_SYMBOLS = listOf("BTC/USDT", "ETH/USDT", "SOL/USDT")

        fun mapError(e: Throwable): AppError = when (e) {
            is SocketTimeoutException -> AppError.Timeout
            is InterruptedIOException -> AppError.Timeout
            is UnknownHostException, is ConnectException -> AppError.Unreachable
            is HttpException -> AppError.Http(e.code())
            is SerializationException, is InvalidResponseException -> AppError.InvalidResponse
            is IllegalArgumentException -> AppError.InvalidUrl
            is IOException -> AppError.Unreachable
            else -> AppError.Unknown(e.javaClass.simpleName)
        }
    }
}

class ApiException(val error: AppError) : Exception(error.toString())
