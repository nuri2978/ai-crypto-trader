package com.aicryptotrader.app.data

import com.aicryptotrader.app.data.remote.CandleDto
import com.aicryptotrader.app.data.remote.CandlesDto
import com.aicryptotrader.app.data.remote.MarketApiFactory
import com.aicryptotrader.app.data.remote.ResponseValidator
import com.aicryptotrader.app.data.remote.TickersDto
import com.aicryptotrader.app.data.settings.BackendAddress
import com.aicryptotrader.app.domain.model.AppError
import com.aicryptotrader.app.domain.model.InvalidResponseException
import com.aicryptotrader.app.domain.model.MarketTrend
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException

class ValidationAndAddressTest {

    @Test fun invalidCandlesAreDroppedAndSorted() {
        val dto = CandlesDto(
            "BTC/USDT", "1h", 0,
            listOf(
                CandleDto(2000, 10.0, 12.0, 9.0, 11.0, 5.0),
                CandleDto(1000, 10.0, 12.0, 9.0, 11.0, 5.0),
                CandleDto(1000, 10.0, 12.0, 9.0, 11.0, 5.0), // duplicate
                CandleDto(3000, 10.0, 9.0, 11.0, 10.0, 5.0), // high < low
                CandleDto(4000, -1.0, 12.0, 9.0, 11.0, 5.0), // negative
                CandleDto(5000, Double.NaN, 12.0, 9.0, 11.0, 5.0),
            ),
        )
        assertEquals(listOf(1000L, 2000L), ResponseValidator.candles(dto).map { it.time })
    }

    @Test(expected = InvalidResponseException::class)
    fun allInvalidCandlesThrow() {
        ResponseValidator.candles(CandlesDto("BTC/USDT", "1h", 0, listOf(CandleDto(0, 1.0, 1.0, 1.0, 1.0, 1.0))))
    }

    @Test fun tickersJsonParsesWithUnknownFields() {
        val json = """{"server_time":1,"market_trend":"bullish","extra":42,"tickers":[
            {"symbol":"BTC/USDT","last_price":95000.5,"open_24h":94000,"high_24h":96000,"low_24h":93000,
             "change_24h":1000.5,"change_pct_24h":1.06,"volume_24h":1234.5,"last_candle_close_time":1700000000000,"is_stale":false},
            {"symbol":"BAD","last_price":0,"open_24h":0,"high_24h":0,"low_24h":0,"change_24h":0,"change_pct_24h":0,"volume_24h":0,"last_candle_close_time":0}
        ]}"""
        val dto = MarketApiFactory.json.decodeFromString(TickersDto.serializer(), json)
        val (tickers, trend) = ResponseValidator.tickers(dto)
        assertEquals(MarketTrend.BULLISH, trend)
        assertEquals(listOf("BTC/USDT"), tickers.map { it.symbol })
        assertEquals("BTC", tickers[0].base)
    }

    @Test(expected = SerializationException::class)
    fun missingRequiredFieldFails() {
        MarketApiFactory.json.decodeFromString(TickersDto.serializer(), """{"server_time":1}""")
    }

    @Test fun errorMapping() {
        assertEquals(AppError.Timeout, MarketRepository.mapError(SocketTimeoutException()))
        assertEquals(AppError.Unreachable, MarketRepository.mapError(ConnectException()))
        assertEquals(AppError.InvalidResponse, MarketRepository.mapError(SerializationException("x")))
    }

    @Test fun backendAddressValidation() {
        assertTrue(BackendAddress.isValidHost("192.168.1.100"))
        assertTrue(BackendAddress.isValidHost("10.0.2.2"))
        assertTrue(BackendAddress.isValidHost("http://192.168.1.5/"))
        assertTrue(BackendAddress.isValidHost("my-pc.local"))
        assertFalse(BackendAddress.isValidHost("256.1.1.1"))
        assertFalse(BackendAddress.isValidHost("192.168.1"))
        assertFalse(BackendAddress.isValidHost(""))
        assertFalse(BackendAddress.isValidHost("a b"))
        assertTrue(BackendAddress.isValidPort(8000))
        assertFalse(BackendAddress.isValidPort(0))
        assertFalse(BackendAddress.isValidPort(70000))
        assertEquals("http://192.168.1.100:8000/", BackendAddress.baseUrl(" http://192.168.1.100/ ", 8000))
    }
}
