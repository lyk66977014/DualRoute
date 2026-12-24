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
    fun restartReusesOnlyInterface_andFailureKeepsItOpen() {
        for (failure in listOf("none", "prepare", "start")) {
            val fd = FakeTun("held")
            val managed = setOf("pkg")
            val events = mutableListOf<String>()
            val result = TunHandoverCoordinator.execute(
                requestedPackages = managed, existingTun = fd, existingManaged = managed,
                attempts = listOf(true, false), reuseExisting = true,
                establishAttempt = { error("must never establish") },
                beforeNativeStart = {
                    events += "stop"
                    if (failure == "prepare") error("injected")
                    events += "configure"
                },
                startNativeEngine = {
                    assertTrue(it === fd)
                    events += "start"
                    if (failure == "start") -1 else 0
                },
                closeTun = { it.closed = true }
            )
            val state = TunHandoverCoordinator.applyOutcome(ActiveTunState(fd, managed), result)
            assertTrue(state.tun === fd)
            assertFalse(fd.closed)
            assertEquals(failure != "none", state.inBlackhole)
            assertEquals(if (failure == "prepare") listOf("stop") else listOf("stop", "configure", "start"), events)
        }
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
    fun rebuildEstablishFails_preservesExistingTunAndManagedSet_withoutMutatingNativeState() {
        val oldTun = FakeTun("old-tun")
        var nativeMutated = false
        val outcome = TunHandoverCoordinator.execute(
            requestedPackages = setOf("app.block", "app.new"),
            existingTun = oldTun,
            existingManaged = setOf("app.block"),
            attempts = listOf(true, false),
            establishAttempt = { TunAttemptResult.EstablishDenied("VPN revoked") },
            beforeNativeStart = { nativeMutated = true },
            startNativeEngine = { error("must not run") },
            closeTun = { error("must not close existing active TUN on establish failure") },
        )

        assertTrue(outcome is TunHandoverOutcome.PreservedExisting)
        assertFalse("Native rules/DNS must NOT be mutated when establish() fails", nativeMutated)
        val preserved = outcome as TunHandoverOutcome.PreservedExisting
        assertEquals(oldTun, preserved.activeTun)
        assertEquals(setOf("app.block"), preserved.managedPackages)
        assertFalse(oldTun.closed)
    }

    @Test
    fun protectedOldMemberAddFailed_abortsBeforeEstablishAndPreservesOldConfig() {
        val oldTun = FakeTun("old-tun")
        var establishCalled = false
        var nativeMutated = false

        val existingManaged = setOf("app.block", "app.cellonly")
        val requested = setOf("app.block", "app.cellonly", "app.new")
        val failedPkgs = setOf("app.block") // still-required protected old member failed!
        val failedProtected = TunHandoverCoordinator.findFailedProtectedMembers(
            existingManaged = existingManaged,
            requestedPackages = requested,
            failedPackages = failedPkgs,
        )
        assertEquals(setOf("app.block"), failedProtected)

        val outcome = TunHandoverCoordinator.execute(
            requestedPackages = requested,
            existingTun = oldTun,
            existingManaged = existingManaged,
            attempts = listOf(true, false),
            establishAttempt = {
                if (failedProtected.isNotEmpty()) {
                    TunAttemptResult.ProtectedMembersFailed(failedProtected, "protected member failed")
                } else {
                    establishCalled = true
                    TunAttemptResult.Established(FakeTun("new"), setOf("app.cellonly", "app.new"), failedPkgs)
                }
            },
            beforeNativeStart = { nativeMutated = true },
            startNativeEngine = { error("must not run") },
            closeTun = { error("must not close existing active TUN") },
        )

        assertTrue(outcome is TunHandoverOutcome.PreservedExisting)
        assertFalse("must abort BEFORE calling establish()", establishCalled)
        assertFalse("must NOT push new Native rules/DNS", nativeMutated)
        assertFalse("old TUN must stay active", oldTun.closed)
        assertEquals(existingManaged, (outcome as TunHandoverOutcome.PreservedExisting).managedPackages)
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
