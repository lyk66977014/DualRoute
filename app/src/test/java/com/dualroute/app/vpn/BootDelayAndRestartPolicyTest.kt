package com.dualroute.app.vpn

import com.dualroute.app.data.PolicyStore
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
}
