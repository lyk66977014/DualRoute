package com.dualroute.app.vpn

import com.dualroute.app.data.PolicyStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BootDelayAndRestartPolicyTest {

    @Test
    fun bootDelaySanitizerAcceptsAllowedValuesAndDefaultsOtherwise() {
        assertEquals(15, PolicyStore.sanitizeAutoStartDelaySec(15))
        assertEquals(20, PolicyStore.sanitizeAutoStartDelaySec(20))
        assertEquals(30, PolicyStore.sanitizeAutoStartDelaySec(30))
        assertEquals(20, PolicyStore.sanitizeAutoStartDelaySec(0))
        assertEquals(20, PolicyStore.sanitizeAutoStartDelaySec(-5))
        assertEquals(20, PolicyStore.sanitizeAutoStartDelaySec(999))
    }

    @Test
    fun pendingRestartIgnoredWhenServiceStopped() {
        val stopped = ServiceUiState(running = false)
        val marked = applyPendingRestartMark(stopped, "Wi-Fi DNS 已修改")
        assertFalse(marked.pendingConfigRestart)
        assertNull(marked.pendingConfigRestartReason)
    }

    @Test
    fun pendingRestartMarkedWhenRunningAndClearedAfterApply() {
        val running = ServiceUiState(running = true)
        val marked1 = applyPendingRestartMark(running, "应用分流策略已更新")
        assertTrue(marked1.pendingConfigRestart)
        assertEquals("应用分流策略已更新", marked1.pendingConfigRestartReason)

        val marked2 = applyPendingRestartMark(marked1, "代理远程 DNS 已修改")
        assertTrue(marked2.pendingConfigRestart)
        assertEquals("代理远程 DNS 已修改", marked2.pendingConfigRestartReason)

        val cleared = clearPendingRestartMark(marked2)
        assertFalse(cleared.pendingConfigRestart)
        assertNull(cleared.pendingConfigRestartReason)
    }

    @Test
    fun bootJobTaskRegistry_cancelsPerJobWithoutPoisoningServiceScopeForReschedule() = runBlocking {
        val registry = BootJobTaskRegistry(Dispatchers.Default)
        try {
            val firstStarted = CompletableDeferred<Unit>()
            val firstJob = registry.launchJob(BootDelayJobService.JOB_ID) {
                firstStarted.complete(Unit)
                delay(60_000)
            }
            withTimeout(2_000) { firstStarted.await() }
            assertTrue(registry.isActive(BootDelayJobService.JOB_ID))

            // Simulate JobScheduler onStopJob() preempting the first run.
            assertTrue(registry.cancelJob(BootDelayJobService.JOB_ID))
            firstJob.join()
            assertTrue(firstJob.isCancelled)
            assertFalse(registry.isActive(BootDelayJobService.JOB_ID))

            // Same JobService instance receives a rescheduled run -> MUST execute cleanly!
            val secondCompleted = CompletableDeferred<Boolean>()
            registry.launchJob(BootDelayJobService.JOB_ID) {
                secondCompleted.complete(true)
            }
            assertTrue(withTimeout(2_000) { secondCompleted.await() })
        } finally {
            registry.destroy()
        }
    }
}
