package com.aicryptotrader.app.ui.common

import com.aicryptotrader.app.domain.model.AppError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.min

/**
 * Periodic refresh with automatic reconnection.
 *
 * - On success waits [intervalSec] seconds before the next load.
 * - On failure retries with exponential back-off (2, 4, 8, 16, 30, 30… s),
 *   reporting the remaining seconds through [onRetryCountdown].
 * - [refreshNow] interrupts any wait and loads immediately.
 */
class Poller(
    private val scope: CoroutineScope,
    private val intervalSec: suspend () -> Int,
    private val onRetryCountdown: (AppError, Int) -> Unit = { _, _ -> },
    private val load: suspend () -> AppError?,
) {
    private val trigger = Channel<Unit>(Channel.CONFLATED)
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            var failures = 0
            while (isActive) {
                val error = load()
                if (error == null) {
                    failures = 0
                    waitOrTrigger(intervalSec() * 1000L)
                } else {
                    failures++
                    val backoff = backoffSeconds(failures)
                    var remaining = backoff
                    while (remaining > 0) {
                        onRetryCountdown(error, remaining)
                        if (waitOrTrigger(1000L)) break
                        remaining--
                    }
                }
            }
        }
    }

    fun refreshNow() {
        trigger.trySend(Unit)
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    /** @return true when interrupted by [refreshNow]. */
    private suspend fun waitOrTrigger(ms: Long): Boolean =
        withTimeoutOrNull(ms) { trigger.receive() } != null

    companion object {
        fun backoffSeconds(failures: Int): Int = min(30, 1 shl failures.coerceIn(1, 5))
    }
}
