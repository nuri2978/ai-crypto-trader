package com.aicryptotrader.app.data

import com.aicryptotrader.app.data.local.AppDatabase
import com.aicryptotrader.app.data.local.PendingOrderEntity
import com.aicryptotrader.app.data.local.TradeEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class OrderType { LIMIT_BUY, LIMIT_SELL, STOP_LOSS, TAKE_PROFIT;
    val isSell get() = this != LIMIT_BUY

    /** Whether [price] reaches the trigger. */
    fun triggered(price: Double, trigger: Double) = when (this) {
        LIMIT_BUY, STOP_LOSS -> price <= trigger
        LIMIT_SELL, TAKE_PROFIT -> price >= trigger
    }
}

/** A conditional order that was executed (or failed) during [OrderRepository.evaluate]. */
data class OrderFill(val order: PendingOrderEntity, val trade: TradeEntity?)

/** Optional hook to tell the user about executed orders (notifications). */
interface OrderFillListener {
    suspend fun onFills(fills: List<OrderFill>)
}

/**
 * Virtual limit / stop-loss / take-profit orders. They are checked whenever new prices
 * arrive (any open screen) and by the 15-minute background job, so in the background a
 * trigger can be detected up to 15 minutes late — like a real stop, it then fills at the
 * price seen at that moment, which may be worse than the trigger.
 */
class OrderRepository(
    private val db: AppDatabase,
    private val portfolio: PortfolioRepository,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val dao = db.orderDao()
    private val lock = Mutex()
    @Volatile var listener: OrderFillListener? = null

    fun orders(limit: Int = 100): Flow<List<PendingOrderEntity>> = dao.observe(limit)

    sealed interface PlaceResult {
        data class Placed(val id: Long) : PlaceResult
        data class Rejected(val reason: PortfolioRepository.Reason) : PlaceResult
    }

    suspend fun place(symbol: String, type: OrderType, trigger: Double, amountUsdt: Double = 0.0, fraction: Double = 1.0, percent: Double = 0.0): PlaceResult {
        if (!(trigger.isFinite() && trigger > 0)) return PlaceResult.Rejected(PortfolioRepository.Reason.INVALID_PRICE)
        if (type == OrderType.LIMIT_BUY) {
            if (!(amountUsdt.isFinite() && amountUsdt >= PortfolioRepository.MIN_ORDER_USDT)) return PlaceResult.Rejected(PortfolioRepository.Reason.INVALID_AMOUNT)
            if (amountUsdt > portfolio.ensureWallet().cash + 1e-9) return PlaceResult.Rejected(PortfolioRepository.Reason.INSUFFICIENT_CASH)
        } else {
            if (!(fraction > 0 && fraction <= 1)) return PlaceResult.Rejected(PortfolioRepository.Reason.INVALID_AMOUNT)
            if (portfolio.position(symbol) == null) return PlaceResult.Rejected(PortfolioRepository.Reason.NO_POSITION)
        }
        val id = dao.insert(
            PendingOrderEntity(
                symbol = symbol, type = type.name, triggerPrice = trigger, amountUsdt = amountUsdt, fraction = fraction,
                status = OPEN, createdAt = clock(), closedAt = 0, tradeId = 0, note = "", percent = percent,
            ),
        )
        return PlaceResult.Placed(id)
    }

    /** Replaces the position's stop-loss and/or take-profit (null = remove). */
    suspend fun setProtection(symbol: String, stopLoss: Double?, takeProfit: Double?): List<PlaceResult> {
        dao.open().filter { it.symbol == symbol && (it.type == OrderType.STOP_LOSS.name || it.type == OrderType.TAKE_PROFIT.name) }
            .forEach { cancel(it.id) }
        return listOfNotNull(
            stopLoss?.let { place(symbol, OrderType.STOP_LOSS, it) },
            takeProfit?.let { place(symbol, OrderType.TAKE_PROFIT, it) },
        )
    }

    /**
     * Take-profit / stop-loss as **net** percentages of the position's average cost (both 0.1 %
     * fees included): e.g. tp = 5 → selling at the trigger leaves 5 % profit after fees.
     */
    suspend fun setProtectionPercent(symbol: String, takeProfitPct: Double?, stopLossPct: Double?): List<PlaceResult> {
        val pos = portfolio.position(symbol) ?: return listOf(PlaceResult.Rejected(PortfolioRepository.Reason.NO_POSITION))
        dao.open().filter { it.symbol == symbol && (it.type == OrderType.STOP_LOSS.name || it.type == OrderType.TAKE_PROFIT.name) }
            .forEach { cancel(it.id) }
        return listOfNotNull(
            takeProfitPct?.takeIf { it > 0 }?.let { place(symbol, OrderType.TAKE_PROFIT, takeProfitPrice(pos.avgPrice, it), percent = it) },
            stopLossPct?.takeIf { it > 0 && it < 100 }?.let { place(symbol, OrderType.STOP_LOSS, stopLossPrice(pos.avgPrice, it), percent = it) },
        )
    }

    /** Cancels sell-side orders of [symbol] once its position no longer exists (one-cancels-other). */
    suspend fun cancelOrphans(symbol: String) {
        if (portfolio.position(symbol) != null) return
        dao.open().filter { it.symbol == symbol && it.type != OrderType.LIMIT_BUY.name }.forEach { cancel(it.id) }
    }

    /** After buying more, percentage-based SL/TP follow the new average cost. */
    suspend fun refreshPercentOrders(symbol: String) {
        val pos = portfolio.position(symbol) ?: return
        dao.open().filter { it.symbol == symbol && it.percent > 0 }.forEach { o ->
            val trigger = when (o.type) {
                OrderType.TAKE_PROFIT.name -> takeProfitPrice(pos.avgPrice, o.percent)
                OrderType.STOP_LOSS.name -> stopLossPrice(pos.avgPrice, o.percent)
                else -> return@forEach
            }
            dao.update(o.copy(triggerPrice = trigger))
        }
    }

    suspend fun cancel(id: Long) {
        val o = dao.byId(id) ?: return
        if (o.status == OPEN) dao.update(o.copy(status = CANCELLED, closedAt = clock()))
    }

    /** Executes every open order whose trigger is reached at [prices] (symbol → last price). */
    suspend fun evaluate(prices: Map<String, Double>): List<OrderFill> = lock.withLock {
        val fills = mutableListOf<OrderFill>()
        for (o in dao.open()) {
            if (dao.byId(o.id)?.status != OPEN) continue // cancelled by an OCO above
            val price = prices[o.symbol] ?: continue
            val type = runCatching { OrderType.valueOf(o.type) }.getOrNull() ?: continue
            if (!type.triggered(price, o.triggerPrice)) continue
            val result = if (type == OrderType.LIMIT_BUY) {
                portfolio.buy(o.symbol, o.amountUsdt, price, source = "ORDER")
            } else {
                portfolio.sell(o.symbol, o.fraction, price, source = "ORDER")
            }
            val done = when (result) {
                is PortfolioRepository.OrderResult.Filled -> o.copy(status = FILLED, closedAt = clock(), tradeId = result.trade.id)
                is PortfolioRepository.OrderResult.Rejected -> o.copy(status = FAILED, closedAt = clock(), note = result.reason.name)
            }
            dao.update(done)
            fills += OrderFill(done, (result as? PortfolioRepository.OrderResult.Filled)?.trade)
            // One-cancels-other: once the position is gone, its remaining sell orders are void.
            if (type.isSell) cancelOrphans(o.symbol)
        }
        if (fills.isNotEmpty()) {
            portfolio.snapshot(prices, force = true)
            listener?.onFills(fills)
        }
        fills
    }

    companion object {
        /** Sell price that leaves [pct] % net profit over [avgCost] (which already includes the buy fee). */
        fun takeProfitPrice(avgCost: Double, pct: Double) = avgCost * (1 + pct / 100) / (1 - PortfolioRepository.FEE_RATE)
        /** Sell price at which the net loss is [pct] %. */
        fun stopLossPrice(avgCost: Double, pct: Double) = avgCost * (1 - pct / 100) / (1 - PortfolioRepository.FEE_RATE)

        const val OPEN = "OPEN"
        const val FILLED = "FILLED"
        const val CANCELLED = "CANCELLED"
        const val FAILED = "FAILED"
    }
}
