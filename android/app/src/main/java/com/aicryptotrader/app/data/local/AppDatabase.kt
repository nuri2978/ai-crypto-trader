package com.aicryptotrader.app.data.local

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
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
    /** Why the signal fired (indicator values / model contributions), one reason per line. */
    @ColumnInfo(defaultValue = "") val reason: String = "",
    /** StrategyId that produced it. */
    @ColumnInfo(defaultValue = "ML") val strategy: String = "ML",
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
data class PositionEntity(
    val symbol: String,
    val quantity: Double,
    val avgPrice: Double,
    /** When the position was first opened (0 for positions from before V1.2). */
    @ColumnInfo(defaultValue = "0") val openedAt: Long = 0,
)

/**
 * Virtual conditional order. Types: LIMIT_BUY (price ≤ trigger), LIMIT_SELL / TAKE_PROFIT
 * (price ≥ trigger), STOP_LOSS (price ≤ trigger). Fills at the market price seen when the
 * trigger is detected, so a gap can fill worse than the trigger, as with real stop orders.
 */
@Entity(tableName = "pending_orders")
data class PendingOrderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val symbol: String,
    val type: String,
    val triggerPrice: Double,
    /** USDT to spend (LIMIT_BUY). */
    val amountUsdt: Double,
    /** Share of the position to sell (sell-side orders). */
    val fraction: Double,
    /** OPEN, FILLED, CANCELLED or FAILED. */
    val status: String,
    val createdAt: Long,
    val closedAt: Long,
    val tradeId: Long,
    val note: String,
    /**
     * For STOP_LOSS / TAKE_PROFIT set as a percentage: net loss/profit % after both fees,
     * relative to the position's average cost. The trigger follows the average cost when
     * more is bought. 0 = fixed trigger price.
     */
    val percent: Double = 0.0,
    /**
     * V1.3. TAKE_PROFIT with [trailPct] > 0: highest price since the target was reached
     * (0 = target not reached yet). CONFIRM_BUY keeps its lowest price in [triggerPrice].
     */
    @ColumnInfo(defaultValue = "0") val peak: Double = 0.0,
    /** V1.3. TAKE_PROFIT: sell once the price falls this % below [peak]; 0 = sell at the target. */
    @ColumnInfo(defaultValue = "0") val trailPct: Double = 0.0,
)

@Entity(tableName = "equity_snapshots", primaryKeys = ["time"])
data class EquitySnapshotEntity(val time: Long, val value: Double)

@Dao
interface OrderDao {
    @Insert
    suspend fun insert(o: PendingOrderEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun update(o: PendingOrderEntity)

    @Query("SELECT * FROM pending_orders WHERE status = 'OPEN' ORDER BY createdAt")
    suspend fun open(): List<PendingOrderEntity>

    @Query("SELECT * FROM pending_orders WHERE id = :id")
    suspend fun byId(id: Long): PendingOrderEntity?

    @Query("SELECT * FROM pending_orders ORDER BY CASE status WHEN 'OPEN' THEN 0 ELSE 1 END, createdAt DESC LIMIT :limit")
    fun observe(limit: Int): Flow<List<PendingOrderEntity>>

    @Query("DELETE FROM pending_orders")
    suspend fun clear()

    @Query("SELECT * FROM pending_orders WHERE symbol = :symbol AND type = :type AND createdAt >= :since ORDER BY createdAt")
    suspend fun createdSince(symbol: String, type: String, since: Long): List<PendingOrderEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addSnapshot(s: EquitySnapshotEntity)

    @Query("SELECT MAX(time) FROM equity_snapshots")
    suspend fun lastSnapshotTime(): Long?

    @Query("SELECT * FROM equity_snapshots WHERE time >= :since ORDER BY time")
    fun observeSnapshots(since: Long): Flow<List<EquitySnapshotEntity>>

    @Query("DELETE FROM equity_snapshots")
    suspend fun clearSnapshots()
}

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

    @Query("SELECT * FROM positions")
    suspend fun allPositions(): List<PositionEntity>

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

    @Query("SELECT * FROM trades WHERE symbol = :symbol AND time >= :since ORDER BY time ASC, id ASC")
    suspend fun tradesSince(symbol: String, since: Long): List<TradeEntity>

    @Query("SELECT * FROM trades WHERE symbol = :symbol ORDER BY time DESC, id DESC LIMIT 1")
    suspend fun lastTrade(symbol: String): TradeEntity?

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
        PendingOrderEntity::class, EquitySnapshotEntity::class,
    ],
    version = 6,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun tickerDao(): TickerDao
    abstract fun candleDao(): CandleDao
    abstract fun engineCandleDao(): EngineCandleDao
    abstract fun signalDao(): SignalDao
    abstract fun portfolioDao(): PortfolioDao
    abstract fun orderDao(): OrderDao

    companion object {
        fun build(context: Context, inMemory: Boolean = false): AppDatabase =
            if (inMemory) {
                Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
            } else {
                Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME)
                    .addMigrations(MIGRATION_4_5, MIGRATION_5_6)
                    // Only caches existed before V1.1 (v1–v3): those versions are simply rebuilt.
                    .fallbackToDestructiveMigration()
                    .build()
            }

        const val DB_NAME = "market_cache.db"

        /** V1.1 → V1.2: keeps the virtual portfolio, trades and trained models. */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `positions` ADD COLUMN `openedAt` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `signal_events` ADD COLUMN `reason` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `signal_events` ADD COLUMN `strategy` TEXT NOT NULL DEFAULT 'ML'")
                // Signal state now stores the strategy's stance (LONG/FLAT) instead of BUY/SELL/HOLD.
                db.execSQL("DELETE FROM `signal_state`")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `pending_orders` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`symbol` TEXT NOT NULL, `type` TEXT NOT NULL, `triggerPrice` REAL NOT NULL, `amountUsdt` REAL NOT NULL, " +
                        "`fraction` REAL NOT NULL, `status` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `closedAt` INTEGER NOT NULL, " +
                        "`tradeId` INTEGER NOT NULL, `note` TEXT NOT NULL, `percent` REAL NOT NULL)",
                )
                db.execSQL("CREATE TABLE IF NOT EXISTS `equity_snapshots` (`time` INTEGER NOT NULL, `value` REAL NOT NULL, PRIMARY KEY(`time`))")
            }
        }

        /** V1.2 → V1.3: trailing take-profit state. */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `pending_orders` ADD COLUMN `peak` REAL NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `pending_orders` ADD COLUMN `trailPct` REAL NOT NULL DEFAULT 0")
            }
        }
    }
}
