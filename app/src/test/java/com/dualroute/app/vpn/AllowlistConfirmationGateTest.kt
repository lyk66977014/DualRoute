package com.dualroute.app.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AllowlistConfirmationGateTest {

    private class FakeTun(val id: String) {
        var closed = false
    }

    @Test
    fun unchangedAllowlist_appliesInPlaceWithoutConfirmation() {
        val decision = AllowlistConfirmationGate.evaluate(
            actualTunManaged = setOf("com.a", "com.b"),
            preparedManaged = setOf("com.a", "com.b"),
            hasActiveTun = true,
            inBlackhole = false,
            liveSystemLockdownEnabled = false,
            confirmedTargetPackages = null,
            confirmedLockdownEnabled = null,
        )
        assertEquals(AllowlistGateDecision.ApplyInPlace, decision)
    }

    @Test
    fun allowlistChanged_withLiveLockdownOff_requiresConfirmation() {
        val decision = AllowlistConfirmationGate.evaluate(
            actualTunManaged = setOf("com.a"),
            preparedManaged = setOf("com.a", "com.b"),
            hasActiveTun = true,
            inBlackhole = false,
            liveSystemLockdownEnabled = false,
            confirmedTargetPackages = null,
            confirmedLockdownEnabled = null,
        )
        assertTrue(decision is AllowlistGateDecision.RequireConfirmation)
        assertEquals(
            setOf("com.a", "com.b"),
            (decision as AllowlistGateDecision.RequireConfirmation).targetManagedPackages,
        )
    }

    @Test
    fun confirmedTargetMatchesAndLockdownFalse_proceedsRebuild() {
        val decision = AllowlistConfirmationGate.evaluate(
            actualTunManaged = setOf("com.a"),
            preparedManaged = setOf("com.a", "com.b"),
            hasActiveTun = true,
            inBlackhole = false,
            liveSystemLockdownEnabled = false,
            confirmedTargetPackages = setOf("com.a", "com.b"),
            confirmedLockdownEnabled = false,
        )
        assertEquals(AllowlistGateDecision.ProceedAllowlistChange, decision)
    }

    @Test
    fun allowlistChangedAgainAfterConfirm_rePromptsForNewTarget() {
        val decision = AllowlistConfirmationGate.evaluate(
            actualTunManaged = setOf("com.a"),
            preparedManaged = setOf("com.a", "com.b", "com.c"),
            hasActiveTun = true,
            inBlackhole = false,
            liveSystemLockdownEnabled = false,
            confirmedTargetPackages = setOf("com.a", "com.b"),
            confirmedLockdownEnabled = false,
        )
        assertTrue(decision is AllowlistGateDecision.RequireConfirmation)
        assertEquals(
            setOf("com.a", "com.b", "com.c"),
            (decision as AllowlistGateDecision.RequireConfirmation).targetManagedPackages,
        )
    }

    @Test
    fun lockdownTurnedOffAfterConfirmOrStaleUi_stillRequiresConfirmation() {
        val decision = AllowlistConfirmationGate.evaluate(
            actualTunManaged = setOf("com.a"),
            preparedManaged = setOf("com.a", "com.b"),
            hasActiveTun = true,
            inBlackhole = false,
            liveSystemLockdownEnabled = false,
            confirmedTargetPackages = setOf("com.a", "com.b"),
            confirmedLockdownEnabled = true, // lockdown was ON when confirmed, now OFF -> must re-prompt!
        )
        assertTrue(decision is AllowlistGateDecision.RequireConfirmation)
    }

    @Test
    fun allowlistChanged_withLiveLockdownOn_proceedsDirectly() {
        val decision = AllowlistConfirmationGate.evaluate(
            actualTunManaged = setOf("com.a"),
            preparedManaged = setOf("com.a", "com.b"),
            hasActiveTun = true,
            inBlackhole = false,
            liveSystemLockdownEnabled = true,
            confirmedTargetPackages = null,
            confirmedLockdownEnabled = null,
        )
        assertEquals(AllowlistGateDecision.ProceedAllowlistChange, decision)
    }

    @Test
    fun blackholeAfterAToB_requestingAWithLockdownOff_requiresConfirmationAndCancelPreservesB() {
        val setA = setOf("com.a")
        val setB = setOf("com.a", "com.b")
        val tunA = FakeTun("tun-A")
        val tunB = FakeTun("tun-B")

        // Step 1: Active on allowlist A.
        var tunState = ActiveTunState(tun = tunA, managedPackages = setA, inBlackhole = false)
        // Old AppliedRuntimeSnapshot remains on A if nativeStart fails on B.
        val committedSnapshotManaged = setA

        // Step 2: Transition A -> B where Android establish() succeeds on B, but nativeStart fails -> FailClosedBlackhole.
        val handoverOutcome = TunHandoverCoordinator.execute(
            requestedPackages = setB,
            existingTun = tunState.tun,
            existingManaged = tunState.managedPackages,
            attempts = listOf(true),
            establishAttempt = {
                TunAttemptResult.Established(tun = tunB, addedPackages = setB, failedPackages = emptySet())
            },
            beforeNativeStart = {},
            startNativeEngine = { -1 },
            closeTun = { it.closed = true },
        )
        assertTrue(handoverOutcome is TunHandoverOutcome.FailClosedBlackhole)
        tunState = TunHandoverCoordinator.applyOutcome(tunState, handoverOutcome)

        // Single source of truth now reflects Android's live TUN (B, blackholed), NOT stale snapshot A!
        assertEquals(tunB, tunState.tun)
        assertEquals(setB, tunState.managedPackages)
        assertTrue(tunState.inBlackhole)
        assertTrue(tunA.closed)
        assertFalse(tunB.closed)
        assertEquals(setA, committedSnapshotManaged) // stale snapshot still A, must NOT fool gate!

        // Step 3: Request A again while system lockdown is OFF -> MUST prompt confirmation because Android holds B!
        val gateForA = AllowlistConfirmationGate.evaluate(
            actualTunManaged = tunState.managedPackages,
            preparedManaged = setA,
            hasActiveTun = tunState.hasActiveTun,
            inBlackhole = tunState.inBlackhole,
            liveSystemLockdownEnabled = false,
            confirmedTargetPackages = null,
            confirmedLockdownEnabled = null,
        )
        assertTrue(
            "Switching B (blackhole) -> A with lockdown OFF must require confirmation",
            gateForA is AllowlistGateDecision.RequireConfirmation,
        )
        assertEquals(setA, (gateForA as AllowlistGateDecision.RequireConfirmation).targetManagedPackages)

        // Step 4: User cancels -> tunB remains open and blackholed on B.
        assertEquals(tunB, tunState.tun)
        assertEquals(setB, tunState.managedPackages)
        assertTrue(tunState.inBlackhole)
        assertFalse(tunB.closed)

        // Step 5: Protected old-member check ALSO uses the same activeTunState (B):
        // if com.b (in B and still requested in B+C) fails addAllowedApplication(), handover aborts and preserves B blackhole!
        val setBC = setOf("com.a", "com.b", "com.c")
        val failedProtected = TunHandoverCoordinator.findFailedProtectedMembers(
            existingManaged = tunState.managedPackages,
            requestedPackages = setBC,
            failedPackages = setOf("com.b"),
        )
        assertEquals(setOf("com.b"), failedProtected)
        val abortedOutcome = TunHandoverCoordinator.execute(
            requestedPackages = setBC,
            existingTun = tunState.tun,
            existingManaged = tunState.managedPackages,
            attempts = listOf(true),
            establishAttempt = {
                TunAttemptResult.ProtectedMembersFailed(failedProtected, "com.b failed")
            },
            beforeNativeStart = { error("must not run") },
            startNativeEngine = { error("must not run") },
            closeTun = { error("must not close blackholed tunB") },
        )
        assertTrue(abortedOutcome is TunHandoverOutcome.PreservedExisting)
        tunState = TunHandoverCoordinator.applyOutcome(tunState, abortedOutcome)
        assertEquals(tunB, tunState.tun)
        assertEquals(setB, tunState.managedPackages)
        assertTrue("PreservedExisting from blackhole must keep inBlackhole=true", tunState.inBlackhole)
        assertFalse(tunB.closed)

        // Step 6: Retrying B (same allowlist as live blackhole TUN) proceeds without a spurious allowlist-change dialog.
        val gateRetryB = AllowlistConfirmationGate.evaluate(
            actualTunManaged = tunState.managedPackages,
            preparedManaged = setB,
            hasActiveTun = tunState.hasActiveTun,
            inBlackhole = tunState.inBlackhole,
            liveSystemLockdownEnabled = false,
            confirmedTargetPackages = null,
            confirmedLockdownEnabled = null,
        )
        assertEquals(AllowlistGateDecision.ProceedAllowlistChange, gateRetryB)
    }
}
