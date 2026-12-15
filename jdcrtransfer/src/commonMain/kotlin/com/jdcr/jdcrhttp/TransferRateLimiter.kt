package com.jdcr.jdcrhttp

import kotlinx.coroutines.delay

internal class TransferRateLimiter(
    private val maxBytesPerSecond: Long,
    private val startedAtNanos: Long,
) {
    private var acquiredBytes = 0L

    suspend fun acquire(byteCount: Int) {
        acquiredBytes += byteCount
        val expectedElapsedNanos =
            acquiredBytes.toDouble() * NANOS_PER_SECOND / maxBytesPerSecond
        val actualElapsedNanos = (nanoTime() - startedAtNanos).coerceAtLeast(0L)
        val remainingNanos = expectedElapsedNanos - actualElapsedNanos
        if (remainingNanos > 0.0) {
            val delayMillis = kotlin.math.ceil(remainingNanos / NANOS_PER_MILLISECOND)
                .toLong()
                .coerceAtLeast(1L)
            delay(delayMillis)
        }
    }

    private companion object {
        const val NANOS_PER_MILLISECOND = 1_000_000.0
        const val NANOS_PER_SECOND = 1_000_000_000.0
    }
}
