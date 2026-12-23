package com.dualroute.app.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AllowlistConfirmationGateTest {

    @Test
    fun unchangedAllowlist_appliesInPlaceWithoutConfirmation() {
        val decision = AllowlistConfirmationGate.evaluate(
            actualAppliedManaged = setOf("com.a", "com.b"),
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
            actualAppliedManaged = setOf("com.a"),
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
            actualAppliedManaged = setOf("com.a"),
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
            actualAppliedManaged = setOf("com.a"),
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
            actualAppliedManaged = setOf("com.a"),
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
            actualAppliedManaged = setOf("com.a"),
            preparedManaged = setOf("com.a", "com.b"),
            hasActiveTun = true,
            inBlackhole = false,
            liveSystemLockdownEnabled = true,
            confirmedTargetPackages = null,
            confirmedLockdownEnabled = null,
        )
        assertEquals(AllowlistGateDecision.ProceedAllowlistChange, decision)
    }
}
