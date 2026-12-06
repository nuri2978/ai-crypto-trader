package com.aicryptotrader.app.background

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.withTimeout
import com.aicryptotrader.app.AiCryptoApp
import com.aicryptotrader.app.MainActivity
import com.aicryptotrader.app.R
import com.aicryptotrader.app.data.OrderFill
import com.aicryptotrader.app.data.PortfolioRepository
import com.aicryptotrader.app.data.SignalEvent
import com.aicryptotrader.app.data.SignalNotifier
import com.aicryptotrader.app.domain.ml.Signal
import com.aicryptotrader.app.ui.format.Fmt
import java.util.concurrent.TimeUnit

/** Periodic background check: new closed candle → model → BUY/SELL notification. */
class SignalWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as AiCryptoApp).container
        return try {
            // WorkManager stops a worker after 10 minutes; finish (or give up) well before that.
            withTimeout(8 * 60_000L) { checkEverything(container) }
            Result.success()
        } catch (e: Exception) {
            Log.w(TAG, "signal check failed: ${e.javaClass.simpleName}")
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    private suspend fun checkEverything(container: com.aicryptotrader.app.AppContainer) {
        container.signalRepository.checkAll()
        run {
            // Stop-loss / take-profit / limit orders and the equity curve also need fresh prices.
            val prices = container.marketRepository.loadTickers().takeIf { it.error == null }?.data?.tickers
                ?.associate { it.symbol to it.lastPrice }.orEmpty()
            if (prices.isNotEmpty()) {
                container.orderRepository.evaluate(prices)
                container.portfolioRepository.snapshot(prices)
            }
        }
    }

    companion object {
        private const val TAG = "SignalWorker"
        private const val WORK = "signal-check"

        /** 15 minutes is the shortest interval Android allows for periodic background work. */
        fun schedule(context: Context, enabled: Boolean) {
            try {
                val wm = WorkManager.getInstance(context)
                if (!enabled) {
                    wm.cancelUniqueWork(WORK)
                    return
                }
                val req = PeriodicWorkRequestBuilder<SignalWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build()
                wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, req)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "WorkManager unavailable: ${e.message}")
            }
        }
    }
}

/** Android notifications with a normal and a silent channel. */
class AndroidSignalNotifier(private val context: Context) : SignalNotifier {

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.channel_signals), NotificationManager.IMPORTANCE_HIGH)
                    .apply { description = context.getString(R.string.channel_signals_desc) },
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_SILENT, context.getString(R.string.channel_signals_silent), NotificationManager.IMPORTANCE_LOW)
                    .apply { setSound(null, null); enableVibration(false); description = context.getString(R.string.channel_signals_desc) },
            )
        }
    }

    @SuppressLint("MissingPermission") // checked at the top of the method
    override fun notify(event: SignalEvent, silent: Boolean) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val buy = event.signal == Signal.BUY
        val title = context.getString(if (buy) R.string.notif_buy_title else R.string.notif_sell_title, event.symbol)
        var text = context.getString(R.string.notif_text_strategy, Fmt.usd(event.price), event.strategy.title)
        val why = event.reasons.take(3).joinToString("\n") { "• " + it.text }
        when (val r = event.autoTrade) {
            is PortfolioRepository.OrderResult.Filled ->
                text += " " + context.getString(
                    if (r.trade.side == "BUY") R.string.notif_auto_bought else R.string.notif_auto_sold,
                    Fmt.number(r.trade.quantity * r.trade.price + if (r.trade.side == "BUY") r.trade.fee else -r.trade.fee),
                )
            else -> if (event.awaitingConfirmPct > 0) {
                text += " " + context.getString(R.string.notif_auto_waiting, Fmt.number(event.awaitingConfirmPct, 1))
            }
        }
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, if (silent) CHANNEL_SILENT else CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    text + (if (why.isNotEmpty()) "\n" + context.getString(R.string.notif_why) + "\n" + why else "") +
                        "\n" + context.getString(R.string.notif_disclaimer),
                ),
            )
            .setColor(ContextCompat.getColor(context, if (buy) R.color.ic_green else R.color.ic_red))
            .setPriority(if (silent) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_HIGH)
            .setSilent(silent)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        NotificationManagerCompat.from(context).notify(event.symbol.hashCode(), n)
    }

    @SuppressLint("MissingPermission") // checked at the top of the method
    fun notifyOrders(fills: List<OrderFill>, silent: Boolean) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        for (f in fills) {
            val o = f.order
            val typeLabel = context.getString(
                when (o.type) {
                    "LIMIT_BUY" -> R.string.order_limit_buy
                    "LIMIT_SELL" -> R.string.order_limit_sell
                    "STOP_LOSS" -> R.string.order_stop_loss
                    "CONFIRM_BUY" -> R.string.order_confirm_buy
                    else -> if (o.trailPct > 0) R.string.order_trailing_tp else R.string.order_take_profit
                },
            )
            val title = context.getString(R.string.notif_order_title, typeLabel, o.symbol)
            val text = f.trade?.let { t ->
                context.getString(R.string.notif_order_filled, Fmt.number(t.quantity, 6), Fmt.usd(t.price), Fmt.usd(if (o.type == "TAKE_PROFIT" && o.peak > 0) o.peak else o.triggerPrice)) +
                    if (t.side == "SELL") " " + context.getString(R.string.notif_order_pnl, (if (t.realizedPnl >= 0) "+" else "") + Fmt.number(t.realizedPnl)) else ""
            } ?: context.getString(R.string.notif_order_failed)
            val n = NotificationCompat.Builder(context, if (silent) CHANNEL_SILENT else CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setSilent(silent)
                .setAutoCancel(true)
                .setContentIntent(openApp())
                .build()
            NotificationManagerCompat.from(context).notify(("order" + o.id).hashCode(), n)
        }
    }

    private fun openApp() = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        const val CHANNEL = "signals"
        const val CHANNEL_SILENT = "signals_silent"
    }
}
