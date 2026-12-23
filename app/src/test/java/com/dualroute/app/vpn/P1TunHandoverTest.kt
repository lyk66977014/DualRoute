package com.dualroute.app.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class P1TunHandoverTest {

    private class FakeTun(val id: String) {
        var closed = false
    }

    @Test
    fun seamlessRebuild_establishesNewBeforeClosingOld_andReportsActualAddedSet() {
        val oldTun = FakeTun("old-tun")
        val newTun = FakeTun("new-tun")
        val events = ArrayList<String>()

        val outcome = TunHandoverCoordinator.execute(
            requestedPackages = setOf("app.block", "app.good", "app.missing"),
            existingTun = oldTun,
            existingManaged = setOf("app.block"),
            attempts = listOf(true, false),
            establishAttempt = { _ ->
                // Old TUN must STILL be open when establish() runs (zero gap!)
                assertFalse("old TUN closed before establish()", oldTun.closed)
                events.add("establish")
                TunAttemptResult.Established(
                    tun = newTun,
                    addedPackages = setOf("app.block", "app.good"),
                    failedPackages = setOf("app.missing"),
                )
            },
            beforeNativeStart = { events.add("pushNetworks") },
            startNativeEngine = { t ->
                assertFalse("old TUN closed before nativeStart()", oldTun.closed)
                events.add("nativeStart:${t.id}")
                0
            },
            closeTun = { t ->
                t.closed = true
                events.add("close:${t.id}")
            },
        )

        assertTrue(outcome is TunHandoverOutcome.Active)
        val active = outcome as TunHandoverOutcome.Active
        assertEquals(newTun, active.activeTun)
        assertEquals(setOf("app.block", "app.good"), active.managedPackages)
        assertEquals(setOf("app.missing"), active.failedPackages)
        assertTrue(oldTun.closed)
        assertFalse(newTun.closed)
        assertEquals(listOf("establish", "pushNetworks", "nativeStart:new-tun", "close:old-tun"), events)
    }

    @Test
    fun rebuildEstablishFails_preservesExistingTunAndManagedSet() {
        val oldTun = FakeTun("old-tun")
        val outcome = TunHandoverCoordinator.execute(
            requestedPackages = setOf("app.block", "app.new"),
            existingTun = oldTun,
            existingManaged = setOf("app.block"),
            attempts = listOf(true, false),
            establishAttempt = { TunAttemptResult.EstablishDenied("VPN revoked") },
            beforeNativeStart = { error("must not run") },
            startNativeEngine = { error("must not run") },
            closeTun = { error("must not close existing active TUN on establish failure") },
        )

        assertTrue(outcome is TunHandoverOutcome.PreservedExisting)
        val preserved = outcome as TunHandoverOutcome.PreservedExisting
        assertEquals(oldTun, preserved.activeTun)
        assertEquals(setOf("app.block"), preserved.managedPackages)
        assertFalse(oldTun.closed)
    }

    @Test
    fun initialStartEstablishFails_reportsInitialFailed() {
        val outcome = TunHandoverCoordinator.execute<FakeTun>(
            requestedPackages = setOf("app.missing"),
            existingTun = null,
            existingManaged = emptySet(),
            attempts = listOf(true),
            establishAttempt = { TunAttemptResult.NoValidApps("未找到有效的已安装受管应用") },
            beforeNativeStart = { error("must not run") },
            startNativeEngine = { error("must not run") },
            closeTun = { error("nothing to close") },
        )
        assertTrue(outcome is TunHandoverOutcome.InitialFailed)
    }

    @Test
    fun postEstablishNativeStartFails_closesOldTunAndHoldsNewTunAsFailClosedBlackhole() {
        val oldTun = FakeTun("old-tun")
        val newTun = FakeTun("new-tun")

        val outcome = TunHandoverCoordinator.execute(
            requestedPackages = setOf("app.block", "app.cellonly"),
            existingTun = oldTun,
            existingManaged = setOf("app.block"),
            attempts = listOf(true),
            establishAttempt = {
                TunAttemptResult.Established(
                    tun = newTun,
                    addedPackages = setOf("app.block", "app.cellonly"),
                    failedPackages = emptySet(),
                )
            },
            beforeNativeStart = {},
            startNativeEngine = { -1 },
            closeTun = { t -> t.closed = true },
        )

        assertTrue(outcome is TunHandoverOutcome.FailClosedBlackhole)
        val bh = outcome as TunHandoverOutcome.FailClosedBlackhole
        assertEquals(newTun, bh.blackholeTun)
        assertEquals(-1, bh.nativeErrorCode)
        assertEquals(setOf("app.block", "app.cellonly"), bh.managedPackages)
        assertTrue("obsolete old TUN must be closed", oldTun.closed)
        assertFalse("new TUN must stay open as fail-closed blackhole", newTun.closed)
    }
}
