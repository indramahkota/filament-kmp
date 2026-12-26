package io.github.erkko68.filament.compose.internal.target.d3d

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class D3DFenceMonitorTest {

    @Test
    fun deviceRemovedFenceValueFailsImmediately() {
        val monitor = D3DFenceMonitor()
        val error = assertFailsWith<IllegalStateException> {
            monitor.checkCompleted(-1L)
        }
        assertTrue("removed" in error.message.orEmpty())
    }

    @Test
    fun healthyFenceValuesPass() {
        val monitor = D3DFenceMonitor()
        monitor.checkCompleted(0L)
        monitor.checkCompleted(1L)
        monitor.checkCompleted(2L)
    }

    @Test
    fun stalledFenceBeforeTimeoutDoesNotFail() {
        val monitor = D3DFenceMonitor(timeoutNanos = 2_000_000_000L)
        monitor.onStalled(nowNanos = 100L, rawCompleted = 0L, rendered = 2L)
        monitor.onStalled(nowNanos = 1_999_999_999L, rawCompleted = 0L, rendered = 2L)
    }

    @Test
    fun stalledFenceAtTimeoutFailsWithContext() {
        val monitor = D3DFenceMonitor(timeoutNanos = 2_000_000_000L)
        monitor.onStalled(nowNanos = 1_000L, rawCompleted = 0L, rendered = 2L)
        val error = assertFailsWith<IllegalStateException> {
            monitor.onStalled(nowNanos = 2_000_001_000L, rawCompleted = 0L, rendered = 2L)
        }
        val message = error.message.orEmpty()
        assertTrue("stayed at 0" in message, "unexpected message: $message")
        assertTrue("2000ms" in message, "unexpected message: $message")
        assertTrue("2 frames submitted" in message, "unexpected message: $message")
    }

    @Test
    fun progressResetsStallTimer() {
        val monitor = D3DFenceMonitor(timeoutNanos = 2_000_000_000L)
        monitor.onStalled(nowNanos = 0L, rawCompleted = 0L, rendered = 2L)
        monitor.onStalled(nowNanos = 1_500_000_000L, rawCompleted = 0L, rendered = 2L)
        monitor.onProgress()
        monitor.onStalled(nowNanos = 1_600_000_000L, rawCompleted = 1L, rendered = 3L)
        monitor.onStalled(nowNanos = 3_500_000_000L, rawCompleted = 1L, rendered = 3L)
        assertFailsWith<IllegalStateException> {
            monitor.onStalled(nowNanos = 3_600_000_000L, rawCompleted = 1L, rendered = 3L)
        }
    }

    @Test
    fun zeroStartTimestampIsTracked() {
        val monitor = D3DFenceMonitor(timeoutNanos = 100L)
        monitor.onStalled(nowNanos = 0L, rawCompleted = 0L, rendered = 2L)
        assertFailsWith<IllegalStateException> {
            monitor.onStalled(nowNanos = 100L, rawCompleted = 0L, rendered = 2L)
        }
    }
}
