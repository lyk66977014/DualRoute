package com.dualroute.app.data

import org.junit.Assert.*
import org.junit.Test

class ConfigLockWriteTest {
    @Test fun failedCommitKeepsExistingStateInBothDirections() {
        for (initial in listOf(true, false)) {
            val gate = EditGate()
            var writable = false
            gate.initialize(initial) { writable }
            assertFalse(gate.change(initial, !initial))
            assertEquals(initial, gate.locked.value)
            writable = true
            assertTrue(gate.change(initial, !initial))
            assertEquals(!initial, gate.locked.value)
        }
    }
}
