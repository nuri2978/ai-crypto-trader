package com.aicryptotrader.app.ui

import com.aicryptotrader.app.domain.model.AppError
import com.aicryptotrader.app.ui.common.Poller
import com.aicryptotrader.app.ui.format.Fmt
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FormatAndPollerTest {

    @Test fun turkishNumberFormatting() {
        assertEquals("95.123,46", Fmt.price(95123.456))
        assertEquals("182,35", Fmt.price(182.346))
        assertEquals("1,2346", Fmt.price(1.23456))
        assertEquals("0,012346", Fmt.price(0.0123456))
        assertEquals("+2,50%", Fmt.percent(2.5))
        assertEquals("-1,25%", Fmt.percent(-1.25))
        assertEquals("1,23 Mn", Fmt.compact(1_234_000.0))
        assertEquals("12,35 B", Fmt.compact(12_346.0))
        assertEquals("+1.000,50", Fmt.signedPrice(1000.5, 95000.0))
    }

    @Test fun agoText() {
        assertEquals("5 sn önce", Fmt.ago(0, 5_000))
        assertEquals("3 dk önce", Fmt.ago(0, 180_000))
        assertEquals("2 sa önce", Fmt.ago(0, 7_200_000))
    }

    @Test fun backoffSequence() {
        assertEquals(listOf(2, 4, 8, 16, 30, 30), (1..6).map { Poller.backoffSeconds(it) })
    }

    @Test fun pollerReconnectsAutomaticallyWithBackoff() = runTest {
        val calls = mutableListOf<Long>()
        val countdowns = mutableListOf<Int>()
        var failUntil = 2
        val poller = Poller(
            scope = backgroundScope,
            intervalSec = { 10 },
            onRetryCountdown = { _, s -> countdowns += s },
            load = {
                calls += testScheduler.currentTime
                if (calls.size <= failUntil) AppError.Unreachable else null
            },
        )
        poller.start()
        runCurrent()
        advanceTimeBy(2_001)   // 1st failure → 2 s back-off
        advanceTimeBy(4_001)   // 2nd failure → 4 s back-off → success
        advanceTimeBy(10_001)  // normal interval
        assertEquals(listOf(0L, 2_000L, 6_000L, 16_000L), calls.take(4))
        assertEquals(listOf(2, 1, 4, 3, 2, 1), countdowns)
    }

    @Test fun refreshNowInterruptsWait() = runTest {
        var count = 0
        val poller = Poller(backgroundScope, { 60 }, load = { count++; null })
        poller.start()
        runCurrent()
        assertEquals(1, count)
        poller.refreshNow()
        runCurrent()
        assertEquals(2, count)
    }
}
