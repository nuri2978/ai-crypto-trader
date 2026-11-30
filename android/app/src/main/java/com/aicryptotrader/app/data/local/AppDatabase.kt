package com.aicryptotrader.app.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import com.aicryptotrader.app.domain.model.Candle
import com.aicryptotrader.app.domain.model.Ticker

@Entity(tableName = "tickers", primaryKeys = ["symbol"])
data class TickerEntity(
    val symbol: String,
    val lastPrice: Double,
    val open24h: Double,
    val high24h: Double,
    val low24h: Double,
    val change24h: Double,
    val changePct24h: Double,
    val volume24h: Double,
    val lastCandleCloseTime: Long,
    val isStale: Boolean,
    val trend: String,
    val fetchedAt: Long,
) {
    fun toDomain() = Ticker(symbol, lastPrice, open24h, high24h, low24h, change24h, changePct24h, volume24h, lastCandleCloseTime, isStale)

    companion object {
        fun from(t: Ticker, trend: String, fetchedAt: Long) = TickerEntity(
            t.symbol, t.lastPrice, t.open24h, t.high24h, t.low24h, t.change24h, t.changePct24h,
            t.volume24h, t.lastCandleCloseTime, t.isStale, trend, fetchedAt,
        )
    }
}

@Entity(tableName = "candles", primaryKeys = ["symbol", "timeframe", "time"])
data class CandleEntity(
    val symbol: String,
    val timeframe: String,
    val time: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
    val fetchedAt: Long,
) {
    fun toDomain() = Candle(time, open, high, low, close, volume)
}

@Dao
interface TickerDao {
    @Query("SELECT * FROM tickers ORDER BY symbol")
    suspend fun all(): List<TickerEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(items: List<TickerEntity>)

    @Query("DELETE FROM tickers")
    suspend fun clear()

    @Transaction
    suspend fun replaceAll(items: List<TickerEntity>) {
        clear()
        upsert(items)
    }
}

@Dao
interface CandleDao {
    @Query("SELECT * FROM (SELECT * FROM candles WHERE symbol = :symbol AND timeframe = :tf ORDER BY time DESC LIMIT :limit) ORDER BY time ASC")
    suspend fun latest(symbol: String, tf: String, limit: Int): List<CandleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(items: List<CandleEntity>)

    @Query("DELETE FROM candles WHERE symbol = :symbol AND timeframe = :tf")
    suspend fun clear(symbol: String, tf: String)

    @Transaction
    suspend fun replace(symbol: String, tf: String, items: List<CandleEntity>) {
        clear(symbol, tf)
        upsert(items)
    }
}

@Database(entities = [TickerEntity::class, CandleEntity::class], version = 1, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun tickerDao(): TickerDao
    abstract fun candleDao(): CandleDao

    companion object {
        fun build(context: Context, inMemory: Boolean = false): AppDatabase =
            if (inMemory) {
                Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
            } else {
                Room.databaseBuilder(context, AppDatabase::class.java, "market_cache.db")
                    .fallbackToDestructiveMigration()
                    .build()
            }
    }
}
