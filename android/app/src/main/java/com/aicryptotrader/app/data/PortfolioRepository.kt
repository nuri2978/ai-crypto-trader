package com.aicryptotrader.app.data

import androidx.room.withTransaction
import com.aicryptotrader.app.data.local.AppDatabase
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
    suspend fun buy(symbol: String, usdt: Double, price: Double, source: String = "MANUAL"): OrderResult = db.withTransaction {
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
        dao.savePosition(PositionEntity(symbol, newQty, newAvg))
        dao.saveWallet(w.copy(cash = w.cash - usdt))
        val t = TradeEntity(time = clock(), symbol = symbol, side = "BUY", quantity = qty, price = price, fee = fee, realizedPnl = 0.0, source = source)
        OrderResult.Filled(t.copy(id = dao.addTrade(t)))
    }

    /** Sells [fraction] (0..1] of the position in [symbol] at [price]. */
    suspend fun sell(symbol: String, fraction: Double, price: Double, source: String = "MANUAL"): OrderResult = db.withTransaction {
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

    /** Starts over with [balance] USDT: positions and history are deleted. */
    suspend fun reset(balance: Double) = db.withTransaction {
        require(balance.isFinite() && balance >= MIN_ORDER_USDT)
        dao.clearPositions()
        dao.clearTrades()
        dao.saveWallet(WalletEntity(cash = balance, initialBalance = balance, createdAt = clock()))
    }

    suspend fun position(symbol: String) = dao.position(symbol)

    companion object {
        const val DEFAULT_BALANCE = 10_000.0
        const val FEE_RATE = 0.001
        const val MIN_ORDER_USDT = 1.0
    }
}
