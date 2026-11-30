package com.aicryptotrader.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aicryptotrader.app.data.local.AppDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OrdersAndMigrationTest {
    private lateinit var db: AppDatabase
    private lateinit var portfolio: PortfolioRepository
    private lateinit var orders: OrderRepository
    private val fee = PortfolioRepository.FEE_RATE

    @Before fun setUp() {
        db = AppDatabase.build(ApplicationProvider.getApplicationContext<Context>(), inMemory = true)
        portfolio = PortfolioRepository(db)
        orders = OrderRepository(db, portfolio)
        portfolio.afterBuy = { orders.refreshPercentOrders(it) }
        portfolio.afterSell = { orders.cancelOrphans(it) }
    }

    @After fun tearDown() = db.close()

    @Test fun takeProfitPercentIsNetOfBothFees() = runBlocking {
        portfolio.buy("BTC/USDT", 1_000.0, 100.0)
        orders.setProtectionPercent("BTC/USDT", 5.0, 3.0)
        val open = db.orderDao().open()
        val tp = open.first { it.type == "TAKE_PROFIT" }
        val sl = open.first { it.type == "STOP_LOSS" }
        assertEquals(100.0 / (1 - fee) * 1.05 / (1 - fee), tp.triggerPrice, 1e-9)
        assertEquals(100.0 / (1 - fee) * 0.97 / (1 - fee), sl.triggerPrice, 1e-9)

        assertTrue(orders.evaluate(mapOf("BTC/USDT" to tp.triggerPrice - 0.01)).isEmpty())
        val fills = orders.evaluate(mapOf("BTC/USDT" to tp.triggerPrice))
        assertEquals(1, fills.size)
        val trade = fills[0].trade!!
        assertEquals(1_000.0 * 0.05, trade.realizedPnl, 1e-6) // exactly +5 % net
        assertNull(portfolio.position("BTC/USDT"))
        // one-cancels-other: the stop-loss is void now
        assertEquals("CANCELLED", db.orderDao().byId(sl.id)!!.status)
    }

    @Test fun stopLossTriggersAndPercentOrdersFollowAverageCost() = runBlocking {
        portfolio.buy("ETH/USDT", 1_000.0, 100.0)
        orders.setProtectionPercent("ETH/USDT", null, 10.0)
        val before = db.orderDao().open().single().triggerPrice
        portfolio.buy("ETH/USDT", 1_000.0, 80.0) // average cost drops → stop follows
        val after = db.orderDao().open().single().triggerPrice
        assertTrue(after < before)
        val avg = portfolio.position("ETH/USDT")!!.avgPrice
        assertEquals(avg * 0.9 / (1 - fee), after, 1e-9)
        val fill = orders.evaluate(mapOf("ETH/USDT" to after * 0.98)).single()
        assertEquals("FILLED", fill.order.status)
        assertTrue(fill.trade!!.realizedPnl < 0)
    }

    @Test fun limitBuyAndSellAndCancel() = runBlocking {
        val r = orders.place("SOL/USDT", OrderType.LIMIT_BUY, 150.0, amountUsdt = 500.0) as OrderRepository.PlaceResult.Placed
        assertTrue(orders.evaluate(mapOf("SOL/USDT" to 151.0)).isEmpty())
        val f = orders.evaluate(mapOf("SOL/USDT" to 149.0)).single()
        assertEquals(r.id, f.order.id)
        assertEquals(149.0, f.trade!!.price, 1e-9) // fills at the market price seen
        assertEquals(9_500.0, db.portfolioDao().wallet()!!.cash, 1e-9)

        val ls = orders.place("SOL/USDT", OrderType.LIMIT_SELL, 200.0, fraction = 0.5) as OrderRepository.PlaceResult.Placed
        orders.cancel(ls.id)
        assertTrue(orders.evaluate(mapOf("SOL/USDT" to 250.0)).isEmpty())
        assertEquals("CANCELLED", db.orderDao().byId(ls.id)!!.status)

        // rejected placements
        assertTrue(orders.place("BTC/USDT", OrderType.STOP_LOSS, 1.0) is OrderRepository.PlaceResult.Rejected) // no position
        assertTrue(orders.place("BTC/USDT", OrderType.LIMIT_BUY, 1.0, amountUsdt = 1e9) is OrderRepository.PlaceResult.Rejected)
    }

    @Test fun manualSellClosingPositionCancelsItsOrders() = runBlocking {
        portfolio.buy("BTC/USDT", 1_000.0, 100.0)
        orders.setProtectionPercent("BTC/USDT", 5.0, 5.0)
        portfolio.sell("BTC/USDT", 1.0, 101.0)
        assertTrue(db.orderDao().open().isEmpty())
    }

    @Test fun snapshotsAndStats() = runBlocking {
        portfolio.buy("BTC/USDT", 1_000.0, 100.0)
        portfolio.snapshot(mapOf("BTC/USDT" to 110.0), force = true)
        val snap = portfolio.snapshots(0).first().single()
        assertEquals(9_000.0 + 999.0 / 100.0 * 110.0, snap.value, 1e-6)
        portfolio.sell("BTC/USDT", 1.0, 110.0)
        val st = portfolio.stats()
        assertEquals(2, st.trades)
        assertEquals(100.0, st.winRatePct, 1e-9)
        assertTrue(st.feesPaid > 1.0)
    }

    /** V1.1 (schema 4) → V1.2 (schema 5) keeps the wallet, positions, trades and models. */
    @Test fun migrationFrom4KeepsUserData() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val name = "migration_test.db"
        ctx.deleteDatabase(name)
        val raw = SQLiteDatabase.openOrCreateDatabase(ctx.getDatabasePath(name).apply { parentFile?.mkdirs() }, null)
        V4_SCHEMA.forEach(raw::execSQL)
        raw.execSQL("INSERT INTO wallet (id, cash, initialBalance, createdAt) VALUES (1, 7000.0, 10000.0, 1)")
        raw.execSQL("INSERT INTO positions (symbol, quantity, avgPrice) VALUES ('BTC/USDT', 0.05, 60000.0)")
        raw.execSQL("INSERT INTO trades (time, symbol, side, quantity, price, fee, realizedPnl, source) VALUES (5, 'BTC/USDT', 'BUY', 0.05, 60000.0, 3.0, 0.0, 'MANUAL')")
        raw.execSQL("INSERT INTO models (symbol, reportJson, trainedAt) VALUES ('BTC/USDT', '{}', 9)")
        raw.execSQL("INSERT INTO signal_state (symbol, signal, probability, candleTime, checkedAt) VALUES ('BTC/USDT', 'BUY', 0.7, 1, 1)")
        raw.execSQL("INSERT INTO signal_events (symbol, signal, probability, price, candleTime, createdAt) VALUES ('BTC/USDT', 'BUY', 0.7, 1.0, 1, 1)")
        raw.version = 4
        raw.close()

        val migrated = Room.databaseBuilder(ctx, AppDatabase::class.java, name).addMigrations(AppDatabase.MIGRATION_4_5).allowMainThreadQueries().build()
        runBlocking {
            assertEquals(7_000.0, migrated.portfolioDao().wallet()!!.cash, 1e-9)
            val pos = migrated.portfolioDao().position("BTC/USDT")!!
            assertEquals(0.05, pos.quantity, 1e-12)
            assertEquals(0L, pos.openedAt)
            assertEquals(1, migrated.portfolioDao().allTrades().size)
            assertEquals(1, migrated.signalDao().models().size)
            assertNull(migrated.signalDao().state("BTC/USDT")) // stance semantics changed → cleared
            val ev = migrated.signalDao().observeEvents(10).first().single()
            assertEquals("ML", ev.strategy)
            assertEquals("", ev.reason)
            assertTrue(migrated.orderDao().open().isEmpty())
        }
        migrated.close()
    }

    companion object {
        /** Exactly what Room generated for schema version 4 (V1.1). */
        val V4_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `tickers` (`symbol` TEXT NOT NULL, `lastPrice` REAL NOT NULL, `open24h` REAL NOT NULL, `high24h` REAL NOT NULL, `low24h` REAL NOT NULL, `change24h` REAL NOT NULL, `changePct24h` REAL NOT NULL, `volume24h` REAL NOT NULL, `lastCandleCloseTime` INTEGER NOT NULL, `isStale` INTEGER NOT NULL, `trend` TEXT NOT NULL, `fetchedAt` INTEGER NOT NULL, PRIMARY KEY(`symbol`))",
            "CREATE TABLE IF NOT EXISTS `candles` (`symbol` TEXT NOT NULL, `timeframe` TEXT NOT NULL, `time` INTEGER NOT NULL, `open` REAL NOT NULL, `high` REAL NOT NULL, `low` REAL NOT NULL, `close` REAL NOT NULL, `volume` REAL NOT NULL, `fetchedAt` INTEGER NOT NULL, PRIMARY KEY(`symbol`, `timeframe`, `time`))",
            "CREATE TABLE IF NOT EXISTS `engine_candles` (`exchange` TEXT NOT NULL, `symbol` TEXT NOT NULL, `timeframe` TEXT NOT NULL, `time` INTEGER NOT NULL, `open` REAL NOT NULL, `high` REAL NOT NULL, `low` REAL NOT NULL, `close` REAL NOT NULL, `volume` REAL NOT NULL, PRIMARY KEY(`exchange`, `symbol`, `timeframe`, `time`))",
            "CREATE TABLE IF NOT EXISTS `models` (`symbol` TEXT NOT NULL, `reportJson` TEXT NOT NULL, `trainedAt` INTEGER NOT NULL, PRIMARY KEY(`symbol`))",
            "CREATE TABLE IF NOT EXISTS `signal_state` (`symbol` TEXT NOT NULL, `signal` TEXT NOT NULL, `probability` REAL NOT NULL, `candleTime` INTEGER NOT NULL, `checkedAt` INTEGER NOT NULL, PRIMARY KEY(`symbol`))",
            "CREATE TABLE IF NOT EXISTS `signal_events` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `symbol` TEXT NOT NULL, `signal` TEXT NOT NULL, `probability` REAL NOT NULL, `price` REAL NOT NULL, `candleTime` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)",
            "CREATE TABLE IF NOT EXISTS `wallet` (`id` INTEGER NOT NULL, `cash` REAL NOT NULL, `initialBalance` REAL NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `positions` (`symbol` TEXT NOT NULL, `quantity` REAL NOT NULL, `avgPrice` REAL NOT NULL, PRIMARY KEY(`symbol`))",
            "CREATE TABLE IF NOT EXISTS `trades` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `time` INTEGER NOT NULL, `symbol` TEXT NOT NULL, `side` TEXT NOT NULL, `quantity` REAL NOT NULL, `price` REAL NOT NULL, `fee` REAL NOT NULL, `realizedPnl` REAL NOT NULL, `source` TEXT NOT NULL)",
        )
    }
}
