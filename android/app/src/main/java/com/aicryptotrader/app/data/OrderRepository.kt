package com.aicryptotrader.app.data

import com.aicryptotrader.app.data.local.AppDatabase
import com.aicryptotrader.app.data.local.PendingOrderEntity
import com.aicryptotrader.app.data.local.TradeEntity
import com.aicryptotrader.app.data.settings.ExitPref
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class OrderType {
    LIMIT_BUY, LIMIT_SELL, STOP_LOSS, TAKE_PROFIT,
    /**
     * Bot buy waiting for the turn up: [PendingOrderEntity.triggerPrice] holds the lowest price
     * seen since the signal; it buys once the price is [PendingOrderEntity.percent] % above it.
     */
    CONFIRM_BUY;

    val isSell get() = this != LIMIT_BUY && this != CONFIRM_BUY

    /** Whether [price] reaches the trigger (CONFIRM_BUY: [trigger] is the low, [pct] the bounce). */
    fun triggered(price: Double, trigger: Double, pct: Double = 0.0) = when (this) {
        LIMIT_BUY, STOP_LOSS -> price <= trigger
        LIMIT_SELL, TAKE_PROFIT -> price >= trigger
        CONFIRM_BUY -> price >= trigger * (1 + pct / 100)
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
    /** Exit settings (TP/SL/trailing) applied after a CONFIRM_BUY fills. */
    @Volatile var exitProvider: (suspend (symbol: String) -> ExitPref)? = null

    fun orders(limit: Int = 100): Flow<List<PendingOrderEntity>> = dao.observe(limit)

    sealed interface PlaceResult {
        data class Placed(val id: Long) : PlaceResult
        data class Rejected(val reason: PortfolioRepository.Reason) : PlaceResult
    }

    suspend fun place(
        symbol: String, type: OrderType, trigger: Double, amountUsdt: Double = 0.0, fraction: Double = 1.0,
        percent: Double = 0.0, trailPct: Double = 0.0, note: String = "",
    ): PlaceResult {
        if (!(trigger.isFinite() && trigger > 0)) return PlaceResult.Rejected(PortfolioRepository.Reason.INVALID_PRICE)
        if (!type.isSell) {
            if (!(amountUsdt.isFinite() && amountUsdt >= PortfolioRepository.MIN_ORDER_USDT)) return PlaceResult.Rejected(PortfolioRepository.Reason.INVALID_AMOUNT)
            if (amountUsdt > portfolio.ensureWallet().cash + 1e-9) return PlaceResult.Rejected(PortfolioRepository.Reason.INSUFFICIENT_CASH)
        } else {
            if (!(fraction > 0 && fraction <= 1)) return PlaceResult.Rejected(PortfolioRepository.Reason.INVALID_AMOUNT)
            if (portfolio.position(symbol) == null) return PlaceResult.Rejected(PortfolioRepository.Reason.NO_POSITION)
        }
        val id = dao.insert(
            PendingOrderEntity(
                symbol = symbol, type = type.name, triggerPrice = trigger, amountUsdt = amountUsdt, fraction = fraction,
                status = OPEN, createdAt = clock(), closedAt = 0, tradeId = 0, note = note, percent = percent,
                trailPct = trailPct.coerceAtLeast(0.0),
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
    suspend fun setProtectionPercent(symbol: String, takeProfitPct: Double?, stopLossPct: Double?, trailPct: Double = 0.0): List<PlaceResult> {
        val pos = portfolio.position(symbol) ?: return listOf(PlaceResult.Rejected(PortfolioRepository.Reason.NO_POSITION))
        dao.open().filter { it.symbol == symbol && (it.type == OrderType.STOP_LOSS.name || it.type == OrderType.TAKE_PROFIT.name) }
            .forEach { cancel(it.id) }
        return listOfNotNull(
            takeProfitPct?.takeIf { it > 0 }?.let { place(symbol, OrderType.TAKE_PROFIT, takeProfitPrice(pos.avgPrice, it), percent = it, trailPct = trailPct) },
            stopLossPct?.takeIf { it > 0 && it < 100 }?.let { place(symbol, OrderType.STOP_LOSS, stopLossPrice(pos.avgPrice, it), percent = it) },
        )
    }

    /** Cancels sell-side orders of [symbol] once its position no longer exists (one-cancels-other). */
    suspend fun cancelOrphans(symbol: String) {
        if (portfolio.position(symbol) != null) return
        dao.open().filter { it.symbol == symbol && typeOf(it)?.isSell == true }.forEach { cancel(it.id) }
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

    suspend fun cancel(id: Long, note: String? = null) {
        val o = dao.byId(id) ?: return
        if (o.status == OPEN) dao.update(o.copy(status = CANCELLED, closedAt = clock(), note = note ?: o.note))
    }

    /** Open entry-confirmation buy of [symbol], if the bot is waiting for a turn up. */
    suspend fun openConfirmBuy(symbol: String): PendingOrderEntity? =
        dao.open().firstOrNull { it.symbol == symbol && it.type == OrderType.CONFIRM_BUY.name }

    /**
     * Bot entry with confirmation: instead of buying at once, waits until the price turns up by
     * [confirmPct] % from its lowest point (starting at [price]). Replaces an older wait.
     */
    suspend fun placeConfirmBuy(symbol: String, price: Double, amountUsdt: Double, confirmPct: Double, note: String): PlaceResult {
        openConfirmBuy(symbol)?.let { return PlaceResult.Placed(it.id) }
        return place(symbol, OrderType.CONFIRM_BUY, price, amountUsdt = amountUsdt, percent = confirmPct, note = note)
    }

    /** Entry-confirmation waits of [symbol] started at or after [since] (any status). */
    suspend fun confirmBuysSince(symbol: String, since: Long) = dao.createdSince(symbol, OrderType.CONFIRM_BUY.name, since)

    suspend fun cancelConfirmBuys(symbol: String) {
        dao.open().filter { it.symbol == symbol && it.type == OrderType.CONFIRM_BUY.name }.forEach { cancel(it.id, NOTE_SIGNAL_GONE) }
    }

    /** Executes every open order whose trigger is reached at [prices] (symbol → last price). */
    suspend fun evaluate(prices: Map<String, Double>): List<OrderFill> = lock.withLock {
        val fills = mutableListOf<OrderFill>()
        for (o0 in dao.open()) {
            val o = dao.byId(o0.id)?.takeIf { it.status == OPEN } ?: continue // cancelled by an OCO above
            val price = prices[o.symbol] ?: continue
            val type = typeOf(o) ?: continue
            when (type) {
                OrderType.CONFIRM_BUY -> {
                    if (clock() - o.createdAt > CONFIRM_MAX_WAIT_MS) { cancel(o.id, NOTE_EXPIRED); continue }
                    val low = minOf(o.triggerPrice, price)
                    if (!type.triggered(price, low, o.percent)) {
                        if (low < o.triggerPrice) dao.update(o.copy(triggerPrice = low))
                        continue
                    }
                }
                OrderType.TAKE_PROFIT -> if (o.trailPct > 0) {
                    if (o.peak <= 0) {
                        // Target reached: do not sell yet, start following the peak.
                        if (price >= o.triggerPrice) dao.update(o.copy(peak = price))
                        continue
                    }
                    if (price > trailStop(o.peak, o.trailPct)) {
                        if (price > o.peak) dao.update(o.copy(peak = price))
                        continue
                    }
                } else if (!type.triggered(price, o.triggerPrice)) continue
                else -> if (!type.triggered(price, o.triggerPrice)) continue
            }
            val result = when (type) {
                OrderType.LIMIT_BUY -> portfolio.buy(o.symbol, o.amountUsdt, price, source = "ORDER")
                OrderType.CONFIRM_BUY -> {
                    val cash = portfolio.ensureWallet().cash
                    portfolio.buy(o.symbol, minOf(o.amountUsdt, cash), price, source = "AUTO")
                }
                else -> portfolio.sell(o.symbol, o.fraction, price, source = "ORDER")
            }
            val done = when (result) {
                is PortfolioRepository.OrderResult.Filled -> o.copy(status = FILLED, closedAt = clock(), tradeId = result.trade.id)
                is PortfolioRepository.OrderResult.Rejected -> o.copy(status = FAILED, closedAt = clock(), note = result.reason.name)
            }
            dao.update(done)
            fills += OrderFill(done, (result as? PortfolioRepository.OrderResult.Filled)?.trade)
            if (type == OrderType.CONFIRM_BUY && result is PortfolioRepository.OrderResult.Filled) {
                exitProvider?.invoke(o.symbol)?.let { ex ->
                    if (ex.takeProfitPct != null || ex.stopLossPct != null) {
                        setProtectionPercent(o.symbol, ex.takeProfitPct, ex.stopLossPct, ex.effectiveTrail)
                    }
                }
            }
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

        /** Trailing take-profit sells at or below this price. */
        fun trailStop(peak: Double, trailPct: Double) = peak * (1 - trailPct / 100)

        fun typeOf(o: PendingOrderEntity) = runCatching { OrderType.valueOf(o.type) }.getOrNull()

        /** The bot gives up waiting for a turn up after 48 h (same as the backtest: 48 one-hour bars). */
        const val CONFIRM_MAX_WAIT_MS = 48L * 3_600_000
        const val NOTE_EXPIRED = "EXPIRED"
        const val NOTE_SIGNAL_GONE = "SIGNAL_GONE"

        const val OPEN = "OPEN"
        const val FILLED = "FILLED"
        const val CANCELLED = "CANCELLED"
        const val FAILED = "FAILED"
    }
}
