package com.spatialmedia.player

import com.spatialmedia.domain.PlaybackSpec
import kotlinx.coroutines.CancellationException

/**
 * Outcome of an expired direct-link recovery attempt.
 */
sealed class RecoveryOutcome {
    data class Recovered(
        val spec: PlaybackSpec,
        val resumePositionMs: Long
    ) : RecoveryOutcome()

    data class NotRecoverable(
        val reason: String
    ) : RecoveryOutcome()

    data class Exhausted(
        val reason: String
    ) : RecoveryOutcome()
}

/**
 * Pure-Kotlin coordinator that detects expired CDN/302 direct links (HTTP 401/403/410),
 * enforces a sliding-window retry budget, and requests a fresh [PlaybackSpec] while
 * preserving the last playback position for seamless resume.
 */
class ExpiredStreamRecovery(
    private val maxRetries: Int = 2,
    private val windowMs: Long = 30_000L,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {

    private val lock = Any()
    private val retryTimestamps = ArrayDeque<Long>()

    fun isExpiredStatusCode(statusCode: Int): Boolean =
        statusCode == 401 || statusCode == 403 || statusCode == 410

    fun canRetry(): Boolean = synchronized(lock) {
        pruneExpiredLocked(clockMs())
        retryTimestamps.size < maxRetries
    }

    fun recordRetry(): Int = synchronized(lock) {
        val now = clockMs()
        pruneExpiredLocked(now)
        retryTimestamps.addLast(now)
        retryTimestamps.size
    }

    fun reset() = synchronized(lock) {
        retryTimestamps.clear()
    }

    suspend fun attemptRecovery(
        statusCode: Int,
        lastPositionMs: Long,
        refresh: suspend () -> Result<PlaybackSpec>
    ): RecoveryOutcome {
        if (!isExpiredStatusCode(statusCode)) {
            return RecoveryOutcome.NotRecoverable(
                "HTTP $statusCode is not an expired-stream status code"
            )
        }

        val acquired = synchronized(lock) {
            val now = clockMs()
            pruneExpiredLocked(now)
            if (retryTimestamps.size >= maxRetries) {
                false
            } else {
                retryTimestamps.addLast(now)
                true
            }
        }

        if (!acquired) {
            return RecoveryOutcome.Exhausted(
                "Exceeded max $maxRetries expired-stream retries within ${windowMs}ms"
            )
        }

        val result = try {
            refresh()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }

        return result.fold(
            onSuccess = { refreshedSpec ->
                val resumePositionMs = lastPositionMs.coerceAtLeast(0L)
                RecoveryOutcome.Recovered(
                    spec = refreshedSpec.copy(startPositionMs = resumePositionMs),
                    resumePositionMs = resumePositionMs
                )
            },
            onFailure = { error ->
                RecoveryOutcome.NotRecoverable(
                    error.message ?: "Failed to refresh expired stream URL"
                )
            }
        )
    }

    private fun pruneExpiredLocked(nowMs: Long) {
        while (retryTimestamps.isNotEmpty() && nowMs - retryTimestamps.first() >= windowMs) {
            retryTimestamps.removeFirst()
        }
    }
}
