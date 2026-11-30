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
import androidx.room.PrimaryKey
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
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

/** Candles owned by the on-device Market Data Engine (replaces the backend's PostgreSQL table). */
@Entity(tableName = "engine_candles", primaryKeys = ["exchange", "symbol", "timeframe", "time"])
data class EngineCandleEntity(
    val exchange: String,
    val symbol: String,
    val timeframe: String,
    val time: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
) {
    fun toDomain() = Candle(time, open, high, low, close, volume)
}

@Dao
interface EngineCandleDao {
    @Query("SELECT MAX(time) FROM engine_candles WHERE exchange = :ex AND symbol = :symbol AND timeframe = :tf")
    suspend fun lastTime(ex: String, symbol: String, tf: String): Long?

    @Query("SELECT MIN(time) FROM engine_candles WHERE exchange = :ex AND symbol = :symbol AND timeframe = :tf")
    suspend fun firstTime(ex: String, symbol: String, tf: String): Long?

    @Query("SELECT COUNT(*) FROM engine_candles WHERE exchange = :ex AND symbol = :symbol AND timeframe = :tf")
    suspend fun count(ex: String, symbol: String, tf: String): Int

    @Query(
        "SELECT * FROM (SELECT * FROM engine_candles WHERE exchange = :ex AND symbol = :symbol AND timeframe = :tf " +
            "ORDER BY time DESC LIMIT :limit) ORDER BY time ASC"
    )
    suspend fun latest(ex: String, symbol: String, tf: String, limit: Int): List<EngineCandleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(items: List<EngineCandleEntity>)

    @Query("DELETE FROM engine_candles WHERE exchange = :ex AND symbol = :symbol AND timeframe = :tf")
    suspend fun clear(ex: String, symbol: String, tf: String)

    /** Keeps only the newest [keep] candles of an exchange/symbol/timeframe. */
    @Query(
        "DELETE FROM engine_candles WHERE exchange = :ex AND symbol = :symbol AND timeframe = :tf AND time < " +
            "(SELECT time FROM engine_candles WHERE exchange = :ex AND symbol = :symbol AND timeframe = :tf ORDER BY time DESC LIMIT 1 OFFSET :keep)"
    )
    suspend fun trim(ex: String, symbol: String, tf: String, keep: Int)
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

// ---------------- AI signals ----------------

/** Trained model + evaluation report per symbol, stored as JSON (see domain/ml). */
@Entity(tableName = "models", primaryKeys = ["symbol"])
data class ModelEntity(val symbol: String, val reportJson: String, val trainedAt: Long)

/** Last evaluated signal per symbol; a notification is sent only when it changes. */
@Entity(tableName = "signal_state", primaryKeys = ["symbol"])
data class SignalStateEntity(val symbol: String, val signal: String, val probability: Double, val candleTime: Long, val checkedAt: Long)

@Entity(tableName = "signal_events")
data class SignalEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val symbol: String,
    val signal: String,
    val probability: Double,
    val price: Double,
    val candleTime: Long,
    val createdAt: Long,
)

@Dao
interface SignalDao {
    @Query("SELECT * FROM models")
    suspend fun models(): List<ModelEntity>

    @Query("SELECT * FROM models WHERE symbol = :symbol")
    suspend fun model(symbol: String): ModelEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveModel(m: ModelEntity)

    @Query("SELECT * FROM signal_state")
    fun observeStates(): Flow<List<SignalStateEntity>>

    @Query("SELECT * FROM signal_state WHERE symbol = :symbol")
    suspend fun state(symbol: String): SignalStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveState(s: SignalStateEntity)

    @Insert
    suspend fun addEvent(e: SignalEventEntity): Long

    @Query("SELECT * FROM signal_events ORDER BY createdAt DESC LIMIT :limit")
    fun observeEvents(limit: Int): Flow<List<SignalEventEntity>>

    @Query("SELECT * FROM models")
    fun observeModels(): Flow<List<ModelEntity>>
}

// ---------------- Virtual portfolio (paper trading) ----------------

@Entity(tableName = "wallet", primaryKeys = ["id"])
data class WalletEntity(val id: Int = 1, val cash: Double, val initialBalance: Double, val createdAt: Long)

@Entity(tableName = "positions", primaryKeys = ["symbol"])
data class PositionEntity(val symbol: String, val quantity: Double, val avgPrice: Double)

@Entity(tableName = "trades")
data class TradeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val time: Long,
    val symbol: String,
    val side: String,
    val quantity: Double,
    val price: Double,
    val fee: Double,
    /** Realised profit/loss for sells (after fees), 0 for buys. */
    val realizedPnl: Double,
    /** MANUAL or AUTO (signal-driven). */
    val source: String,
)

@Dao
interface PortfolioDao {
    @Query("SELECT * FROM wallet WHERE id = 1")
    suspend fun wallet(): WalletEntity?

    @Query("SELECT * FROM wallet WHERE id = 1")
    fun observeWallet(): Flow<WalletEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveWallet(w: WalletEntity)

    @Query("SELECT * FROM positions WHERE symbol = :symbol")
    suspend fun position(symbol: String): PositionEntity?

    @Query("SELECT * FROM positions ORDER BY symbol")
    fun observePositions(): Flow<List<PositionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun savePosition(p: PositionEntity)

    @Query("DELETE FROM positions WHERE symbol = :symbol")
    suspend fun deletePosition(symbol: String)

    @Insert
    suspend fun addTrade(t: TradeEntity): Long

    @Query("SELECT * FROM trades ORDER BY time DESC, id DESC LIMIT :limit")
    fun observeTrades(limit: Int): Flow<List<TradeEntity>>

    @Query("SELECT * FROM trades ORDER BY time ASC, id ASC")
    suspend fun allTrades(): List<TradeEntity>

    @Query("DELETE FROM positions")
    suspend fun clearPositions()

    @Query("DELETE FROM trades")
    suspend fun clearTrades()
}

@Database(
    entities = [
        TickerEntity::class, CandleEntity::class, EngineCandleEntity::class,
        ModelEntity::class, SignalStateEntity::class, SignalEventEntity::class,
        WalletEntity::class, PositionEntity::class, TradeEntity::class,
    ],
    version = 4,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun tickerDao(): TickerDao
    abstract fun candleDao(): CandleDao
    abstract fun engineCandleDao(): EngineCandleDao
    abstract fun signalDao(): SignalDao
    abstract fun portfolioDao(): PortfolioDao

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
