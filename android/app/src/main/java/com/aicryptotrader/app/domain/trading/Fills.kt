package com.aicryptotrader.app.domain.trading

import com.aicryptotrader.app.data.engine.BookLevel

/** Result of walking the order book with a market order. */
data class FillEstimate(
    /** Volume-weighted average price. */
    val avgPrice: Double,
    val quantity: Double,
    /** Quote currency (USDT) exchanged, before fees. */
    val notional: Double,
    /** Worst price level touched. */
    val worstPrice: Double,
    /** (avg − best) / best in %, positive = worse than the best price. */
    val slippagePct: Double,
    /** False when the visible book was too thin; the rest is assumed at the worst level. */
    val complete: Boolean,
)

object Fills {
    /** Spends [usdt] (already net of fees) on the [asks] (best first). */
    fun buy(asks: List<BookLevel>, usdt: Double): FillEstimate? {
        if (asks.isEmpty() || usdt <= 0) return null
        var left = usdt
        var qty = 0.0
        var worst = asks[0].price
        for (l in asks) {
            if (left <= 0) break
            val cost = l.price * l.quantity
            val take = minOf(cost, left)
            qty += take / l.price
            left -= take
            worst = l.price
        }
        val complete = left <= 1e-9
        if (!complete) qty += left / worst
        val avg = usdt / qty
        return FillEstimate(avg, qty, usdt, worst, (avg / asks[0].price - 1) * 100, complete)
    }

    /** Sells [quantity] into the [bids] (best first). */
    fun sell(bids: List<BookLevel>, quantity: Double): FillEstimate? {
        if (bids.isEmpty() || quantity <= 0) return null
        var left = quantity
        var notional = 0.0
        var worst = bids[0].price
        for (l in bids) {
            if (left <= 0) break
            val take = minOf(l.quantity, left)
            notional += take * l.price
            left -= take
            worst = l.price
        }
        val complete = left <= 1e-12
        if (!complete) notional += left * worst
        val avg = notional / quantity
        return FillEstimate(avg, quantity, notional, worst, (1 - avg / bids[0].price) * 100, complete)
    }
}
