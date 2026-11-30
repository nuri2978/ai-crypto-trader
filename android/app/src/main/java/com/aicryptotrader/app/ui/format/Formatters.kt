package com.aicryptotrader.app.ui.format

import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** Turkish number/date formatting (decimal comma, dot grouping). */
object Fmt {
    val locale: Locale = Locale.forLanguageTag("tr-TR")
    private val symbols = DecimalFormatSymbols(locale)

    private fun pattern(decimals: Int): DecimalFormat =
        DecimalFormat(if (decimals == 0) "#,##0" else "#,##0." + "0".repeat(decimals), symbols)

    /** Price precision by magnitude: 95.123,45 · 3.412,80 · 182,35 · 1,2345 · 0,012345 */
    fun priceDecimals(value: Double): Int {
        val a = abs(value)
        return when {
            a >= 100 -> 2
            a >= 1 -> 4
            a >= 0.01 -> 6
            else -> 8
        }
    }

    fun price(value: Double, decimals: Int = priceDecimals(value)): String = pattern(decimals).format(value)

    fun usd(value: Double): String = "$" + price(value)

    fun signedPrice(value: Double, reference: Double): String =
        (if (value > 0) "+" else "") + price(value, priceDecimals(reference))

    fun percent(value: Double): String = (if (value > 0) "+" else "") + pattern(2).format(value) + "%"

    fun number(value: Double, decimals: Int = 2): String = pattern(decimals).format(value)

    /** 1.234 → "1,23 B" (bin), "4,56 Mn", "7,89 Mr" */
    fun compact(value: Double): String {
        val a = abs(value)
        return when {
            a >= 1e9 -> pattern(2).format(value / 1e9) + " Mr"
            a >= 1e6 -> pattern(2).format(value / 1e6) + " Mn"
            a >= 1e4 -> pattern(2).format(value / 1e3) + " B"
            else -> pattern(2).format(value)
        }
    }

    fun time(ms: Long): String = SimpleDateFormat("HH:mm:ss", locale).format(Date(ms))

    fun dateTime(ms: Long): String = SimpleDateFormat("dd.MM.yyyy HH:mm", locale).format(Date(ms))

    fun axisTime(ms: Long, intraday: Boolean): String =
        SimpleDateFormat(if (intraday) "HH:mm" else "dd.MM", locale).format(Date(ms))

    /** "2 g 4 sa", "5 sa 12 dk", "8 dk" */
    fun duration(ms: Long): String {
        val m = (ms / 60_000).coerceAtLeast(0)
        return when {
            m < 60 -> "$m dk"
            m < 1440 -> "${m / 60} sa ${m % 60} dk"
            else -> "${m / 1440} g ${(m % 1440) / 60} sa"
        }
    }

    /** "12 sn önce", "5 dk önce", "2 sa önce" */
    fun ago(ms: Long, now: Long = System.currentTimeMillis()): String {
        val s = ((now - ms) / 1000).coerceAtLeast(0)
        return when {
            s < 60 -> "$s sn önce"
            s < 3600 -> "${s / 60} dk önce"
            s < 86400 -> "${s / 3600} sa önce"
            else -> "${s / 86400} gün önce"
        }
    }
}
