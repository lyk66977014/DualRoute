package com.dualroute.app.vpn

import com.dualroute.app.data.PolicyStore
import org.junit.Assert.assertEquals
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
}
