package com.spatialmedia.player

import com.spatialmedia.domain.PlaybackSpec
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpiredStreamRecoveryTest {

    private fun sampleSpec(url: String, startPosMs: Long = 0L) = PlaybackSpec(
        itemId = "item-1",
        title = "Sample Movie",
        mediaSourceId = "ms-1",
        playSessionId = "ps-1",
        streamUrl = url,
        startPositionMs = startPosMs
    )

    @Test
    fun `isExpiredStatusCode matches 401 403 and 410 only`() {
        val recovery = ExpiredStreamRecovery()
        assertTrue(recovery.isExpiredStatusCode(401))
        assertTrue(recovery.isExpiredStatusCode(403))
        assertTrue(recovery.isExpiredStatusCode(410))

        assertFalse(recovery.isExpiredStatusCode(200))
        assertFalse(recovery.isExpiredStatusCode(206))
        assertFalse(recovery.isExpiredStatusCode(404))
        assertFalse(recovery.isExpiredStatusCode(500))
        assertFalse(recovery.isExpiredStatusCode(503))
    }

    @Test
    fun `403 and 410 trigger refresh and preserve last playback position`() = runTest {
        var now = 1_000L
        val recovery = ExpiredStreamRecovery(maxRetries = 2, windowMs = 30_000L, clockMs = { now })

        val firstOutcome = recovery.attemptRecovery(
            statusCode = 403,
            lastPositionMs = 123_456L,
            refresh = { Result.success(sampleSpec("https://cdn.example/fresh-1.mp4")) }
        )
        assertTrue(firstOutcome is RecoveryOutcome.Recovered)
        val recovered1 = firstOutcome as RecoveryOutcome.Recovered
        assertEquals("https://cdn.example/fresh-1.mp4", recovered1.spec.streamUrl)
        assertEquals(123_456L, recovered1.resumePositionMs)
        assertEquals(123_456L, recovered1.spec.startPositionMs)

        now += 5_000L
        val secondOutcome = recovery.attemptRecovery(
            statusCode = 410,
            lastPositionMs = 456_789L,
            refresh = { Result.success(sampleSpec("https://cdn.example/fresh-2.mp4")) }
        )
        assertTrue(secondOutcome is RecoveryOutcome.Recovered)
        val recovered2 = secondOutcome as RecoveryOutcome.Recovered
        assertEquals("https://cdn.example/fresh-2.mp4", recovered2.spec.streamUrl)
        assertEquals(456_789L, recovered2.resumePositionMs)
        assertEquals(456_789L, recovered2.spec.startPositionMs)
    }

    @Test
    fun `retry exhaustion blocks further attempts until window expires or reset`() = runTest {
        var now = 10_000L
        var refreshCalls = 0
        val recovery = ExpiredStreamRecovery(maxRetries = 2, windowMs = 30_000L, clockMs = { now })

        assertTrue(recovery.canRetry())

        // Attempt 1 at t=10_000
        recovery.attemptRecovery(403, 50_000L) {
            refreshCalls++
            Result.success(sampleSpec("https://cdn.example/v1.mp4"))
        }
        assertTrue(recovery.canRetry())

        // Attempt 2 at t=20_000
        now = 20_000L
        recovery.attemptRecovery(403, 60_000L) {
            refreshCalls++
            Result.success(sampleSpec("https://cdn.example/v2.mp4"))
        }
        assertFalse(recovery.canRetry())

        // Attempt 3 at t=25_000 -> Exhausted, refresh MUST NOT be called
        now = 25_000L
        val exhausted = recovery.attemptRecovery(403, 70_000L) {
            refreshCalls++
            Result.success(sampleSpec("https://cdn.example/v3.mp4"))
        }
        assertTrue(exhausted is RecoveryOutcome.Exhausted)
        assertEquals(2, refreshCalls)

        // Advance clock past window of attempt 1 (t=40_000 => 40_000 - 10_000 >= 30_000)
        now = 40_000L
        assertTrue(recovery.canRetry())
        val recoveredAfterWindow = recovery.attemptRecovery(410, 80_000L) {
            refreshCalls++
            Result.success(sampleSpec("https://cdn.example/v4.mp4"))
        }
        assertTrue(recoveredAfterWindow is RecoveryOutcome.Recovered)
        assertEquals(3, refreshCalls)

        // Explicit reset restores full retry capacity immediately
        recovery.reset()
        assertTrue(recovery.canRetry())
        assertEquals(1, recovery.recordRetry())
        assertEquals(2, recovery.recordRetry())
        assertFalse(recovery.canRetry())
    }

    @Test
    fun `non-expired HTTP status returns NotRecoverable without calling refresh`() = runTest {
        var refreshCalled = false
        val recovery = ExpiredStreamRecovery()

        val outcome = recovery.attemptRecovery(
            statusCode = 404,
            lastPositionMs = 15_000L,
            refresh = {
                refreshCalled = true
                Result.success(sampleSpec("https://cdn.example/should-not-happen.mp4"))
            }
        )

        assertTrue(outcome is RecoveryOutcome.NotRecoverable)
        assertFalse(refreshCalled)
        assertTrue("Non-recoverable status should not consume retry budget", recovery.canRetry())
    }

    @Test
    fun `refresh failure returns NotRecoverable and preserves error reason`() = runTest {
        val recovery = ExpiredStreamRecovery(maxRetries = 2)

        val outcome = recovery.attemptRecovery(
            statusCode = 403,
            lastPositionMs = 30_000L,
            refresh = { Result.failure(IllegalStateException("Emby server unreachable")) }
        )

        assertTrue(outcome is RecoveryOutcome.NotRecoverable)
        val failure = outcome as RecoveryOutcome.NotRecoverable
        assertTrue(failure.reason.contains("Emby server unreachable"))
    }
}
