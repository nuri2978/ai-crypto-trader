package com.aicryptotrader.app.data

import androidx.room.withTransaction
import com.aicryptotrader.app.data.local.AppDatabase
import com.aicryptotrader.app.data.local.EquitySnapshotEntity
import com.aicryptotrader.app.data.local.PositionEntity
import com.aicryptotrader.app.data.local.TradeEntity
import com.aicryptotrader.app.data.local.WalletEntity
import kotlinx.coroutines.flow.Flow

/**
 * Virtual (paper-trading) portfolio. No real money and no exchange account is involved:
 * orders "fill" instantly at the given price with a 0.1 % fee, like a market order.
 */
class PortfolioRepository(private val db: AppDatabase, private val clock: () -> Long = System::currentTimeMillis) {
    private val dao = db.portfolioDao()
    /** Called after every filled buy (outside the transaction): percentage SL/TP follow the new average cost. */
    @Volatile var afterBuy: (suspend (symbol: String) -> Unit)? = null
    /** Called after every filled sell: orders of a closed position are cancelled. */
    @Volatile var afterSell: (suspend (symbol: String) -> Unit)? = null

    val wallet: Flow<WalletEntity?> = dao.observeWallet()
    val positions: Flow<List<PositionEntity>> = dao.observePositions()
    fun trades(limit: Int = 200): Flow<List<TradeEntity>> = dao.observeTrades(limit)

    sealed interface OrderResult {
        data class Filled(val trade: TradeEntity) : OrderResult
        data class Rejected(val reason: Reason) : OrderResult
    }

    enum class Reason { INVALID_AMOUNT, INSUFFICIENT_CASH, NO_POSITION, INVALID_PRICE }

    suspend fun ensureWallet(): WalletEntity =
        dao.wallet() ?: WalletEntity(cash = DEFAULT_BALANCE, initialBalance = DEFAULT_BALANCE, createdAt = clock()).also { dao.saveWallet(it) }

    /** Spends [usdt] (fee included) on [symbol] at [price]. */
    suspend fun buy(symbol: String, usdt: Double, price: Double, source: String = "MANUAL"): OrderResult =
        buyTx(symbol, usdt, price, source).also { if (it is OrderResult.Filled) afterBuy?.invoke(symbol) }

    private suspend fun buyTx(symbol: String, usdt: Double, price: Double, source: String): OrderResult = db.withTransaction {
        if (!(price.isFinite() && price > 0)) return@withTransaction OrderResult.Rejected(Reason.INVALID_PRICE)
        if (!(usdt.isFinite() && usdt >= MIN_ORDER_USDT)) return@withTransaction OrderResult.Rejected(Reason.INVALID_AMOUNT)
        val w = ensureWallet()
        if (usdt > w.cash + 1e-9) return@withTransaction OrderResult.Rejected(Reason.INSUFFICIENT_CASH)
        val fee = usdt * FEE_RATE
        val qty = (usdt - fee) / price
        val pos = dao.position(symbol)
        val newQty = (pos?.quantity ?: 0.0) + qty
        // Average entry price includes the fee, so P/L is net of buying costs.
        val newAvg = ((pos?.quantity ?: 0.0) * (pos?.avgPrice ?: 0.0) + usdt) / newQty
        dao.savePosition(PositionEntity(symbol, newQty, newAvg, openedAt = pos?.openedAt?.takeIf { it > 0 } ?: clock()))
        dao.saveWallet(w.copy(cash = w.cash - usdt))
        val t = TradeEntity(time = clock(), symbol = symbol, side = "BUY", quantity = qty, price = price, fee = fee, realizedPnl = 0.0, source = source)
        OrderResult.Filled(t.copy(id = dao.addTrade(t)))
    }

    /** Sells [fraction] (0..1] of the position in [symbol] at [price]. */
    suspend fun sell(symbol: String, fraction: Double, price: Double, source: String = "MANUAL"): OrderResult =
        sellTx(symbol, fraction, price, source).also { if (it is OrderResult.Filled) afterSell?.invoke(symbol) }

    private suspend fun sellTx(symbol: String, fraction: Double, price: Double, source: String): OrderResult = db.withTransaction {
        if (!(price.isFinite() && price > 0)) return@withTransaction OrderResult.Rejected(Reason.INVALID_PRICE)
        if (!(fraction > 0 && fraction <= 1.0)) return@withTransaction OrderResult.Rejected(Reason.INVALID_AMOUNT)
        val pos = dao.position(symbol) ?: return@withTransaction OrderResult.Rejected(Reason.NO_POSITION)
        val w = ensureWallet()
        val qty = if (fraction >= 0.9999) pos.quantity else pos.quantity * fraction
        val gross = qty * price
        val fee = gross * FEE_RATE
        val proceeds = gross - fee
        val pnl = proceeds - qty * pos.avgPrice
        if (fraction >= 0.9999 || pos.quantity - qty < 1e-12) dao.deletePosition(symbol)
        else dao.savePosition(pos.copy(quantity = pos.quantity - qty))
        dao.saveWallet(w.copy(cash = w.cash + proceeds))
        val t = TradeEntity(time = clock(), symbol = symbol, side = "SELL", quantity = qty, price = price, fee = fee, realizedPnl = pnl, source = source)
        OrderResult.Filled(t.copy(id = dao.addTrade(t)))
    }

    /** Starts over with [balance] USDT: positions, orders, history and the equity curve are deleted. */
    suspend fun reset(balance: Double) = db.withTransaction {
        require(balance.isFinite() && balance >= MIN_ORDER_USDT)
        dao.clearPositions()
        dao.clearTrades()
        db.orderDao().clear()
        db.orderDao().clearSnapshots()
        dao.saveWallet(WalletEntity(cash = balance, initialBalance = balance, createdAt = clock()))
    }

    suspend fun position(symbol: String) = dao.position(symbol)
    suspend fun tradesSince(symbol: String, since: Long) = dao.tradesSince(symbol, since)
    suspend fun lastTrade(symbol: String) = dao.lastTrade(symbol)

    fun snapshots(since: Long) = db.orderDao().observeSnapshots(since)

    /** Records the portfolio value (cash + positions at [prices]) at most every [minGapMs]. */
    suspend fun snapshot(prices: Map<String, Double>, force: Boolean = false, minGapMs: Long = 15 * 60_000L) {
        val now = clock()
        val last = db.orderDao().lastSnapshotTime() ?: 0L
        if (!force && now - last < minGapMs) return
        val w = ensureWallet()
        val positions = dao.allPositions()
        if (positions.any { it.symbol !in prices }) return // value would be wrong
        db.orderDao().addSnapshot(EquitySnapshotEntity(now, w.cash + positions.sumOf { it.quantity * prices.getValue(it.symbol) }))
    }

    /** Aggregate statistics over the whole trade history. */
    suspend fun stats(): PortfolioStats {
        val t = dao.allTrades()
        val sells = t.filter { it.side == "SELL" }
        return PortfolioStats(
            trades = t.size,
            closedTrades = sells.size,
            realizedPnl = sells.sumOf { it.realizedPnl },
            feesPaid = t.sumOf { it.fee },
            winRatePct = if (sells.isEmpty()) 0.0 else sells.count { it.realizedPnl > 0 } * 100.0 / sells.size,
            best = sells.maxOfOrNull { it.realizedPnl },
            worst = sells.minOfOrNull { it.realizedPnl },
        )
    }

    companion object {
        const val DEFAULT_BALANCE = 10_000.0
        /** Break-even sell price for a buy at [price]: both fees must be covered. */
        fun breakEven(avgCostIncludingBuyFee: Double) = avgCostIncludingBuyFee / (1 - FEE_RATE)
        const val FEE_RATE = 0.001
        const val MIN_ORDER_USDT = 1.0
    }
}

data class PortfolioStats(
    val trades: Int,
    val closedTrades: Int,
    val realizedPnl: Double,
    val feesPaid: Double,
    val winRatePct: Double,
    val best: Double?,
    val worst: Double?,
)
