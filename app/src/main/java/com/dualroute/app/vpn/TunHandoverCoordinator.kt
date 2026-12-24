package com.dualroute.app.vpn

/**
 * Pure, JVM-testable handover coordinator encoding transactional Android VpnService establish() semantics:
 * - Never mutates Native rules/DNS (beforeNativeStart) or closes the old TUN before establish() succeeds.
 * - Aborts BEFORE establish() if any still-required protected member from the existing allowlist fails
 *   addAllowedApplication(), preserving the existing TUN, rules, DNS, and connections intact.
 * - Preserves the active old TUN (along with untouched old rules/DNS) if establish() fails during a rebuild.
 * - Holds the newly established TUN open as a fail-closed blackhole if the native engine fails
 *   to start after Android has already switched routing to the new TUN (closing the obsolete old TUN).
 */
/**
 * Single source of truth for the live Android TUN interface currently established by VpnService.
 * Tracks the exact allowlist installed on the active OS TUN (including FailClosedBlackhole),
 * completely decoupled from whether the Go native engine succeeded in starting on top of it.
 */
internal data class ActiveTunState<T>(
    val tun: T? = null,
    val managedPackages: Set<String> = emptySet(),
    val inBlackhole: Boolean = false,
) {
    val hasActiveTun: Boolean get() = tun != null
}

internal sealed class TunAttemptResult<out T> {
    data class Established<T>(
        val tun: T,
        val addedPackages: Set<String>,
        val failedPackages: Set<String>,
    ) : TunAttemptResult<T>()

    data class ProtectedMembersFailed(
        val failedProtectedPackages: Set<String>,
        val message: String,
    ) : TunAttemptResult<Nothing>()

    data class NoValidApps(val message: String) : TunAttemptResult<Nothing>()
    data class EstablishDenied(val message: String) : TunAttemptResult<Nothing>()
    data class EstablishThrew(val message: String) : TunAttemptResult<Nothing>()
}

internal sealed class TunHandoverOutcome<out T> {
    data class Active<T>(
        val activeTun: T,
        val managedPackages: Set<String>,
        val failedPackages: Set<String>,
    ) : TunHandoverOutcome<T>()

    data class PreservedExisting<T>(
        val activeTun: T,
        val managedPackages: Set<String>,
        val errorMessage: String,
    ) : TunHandoverOutcome<T>()

    data class FailClosedBlackhole<T>(
        val blackholeTun: T,
        val managedPackages: Set<String>,
        val failedPackages: Set<String>,
        val nativeErrorCode: Int,
    ) : TunHandoverOutcome<T>()

    data class InitialFailed(val errorMessage: String) : TunHandoverOutcome<Nothing>()
}

internal object TunHandoverCoordinator {
    /**
     * Pure state reducer advancing [ActiveTunState] from a [TunHandoverOutcome].
     * Guarantees confirmation gate and protected-old-member checks always observe the exact
     * allowlist currently held by Android's live TUN interface (including FailClosedBlackhole).
     */
    fun <T> applyOutcome(
        current: ActiveTunState<T>,
        outcome: TunHandoverOutcome<T>,
    ): ActiveTunState<T> = when (outcome) {
        is TunHandoverOutcome.Active -> ActiveTunState(
            tun = outcome.activeTun,
            managedPackages = outcome.managedPackages,
            inBlackhole = false,
        )
        is TunHandoverOutcome.PreservedExisting -> ActiveTunState(
            tun = outcome.activeTun,
            managedPackages = outcome.managedPackages,
            inBlackhole = current.inBlackhole,
        )
        is TunHandoverOutcome.FailClosedBlackhole -> ActiveTunState(
            tun = outcome.blackholeTun,
            managedPackages = outcome.managedPackages,
            inBlackhole = true,
        )
        is TunHandoverOutcome.InitialFailed -> ActiveTunState()
    }

    /**
     * Checks whether any previously protected package that is STILL required in [requestedPackages]
     * failed to be added to the replacement VPN allowlist.
     */
    fun findFailedProtectedMembers(
        existingManaged: Set<String>,
        requestedPackages: Set<String>,
        failedPackages: Set<String>,
    ): Set<String> {
        if (existingManaged.isEmpty() || failedPackages.isEmpty()) return emptySet()
        val stillRequired = existingManaged.intersect(requestedPackages)
        return stillRequired.intersect(failedPackages)
    }

    fun <T> execute(
        requestedPackages: Set<String>,
        existingTun: T?,
        existingManaged: Set<String>,
        attempts: List<Boolean>,
        establishAttempt: (excludeMulticast: Boolean) -> TunAttemptResult<T>,
        beforeNativeStart: () -> Unit,
        startNativeEngine: (newTun: T) -> Int,
        closeTun: (oldTun: T) -> Unit,
        reuseExisting: Boolean = false,
    ): TunHandoverOutcome<T> {
        var errorMsg: String? = null
        var established: TunAttemptResult.Established<T>? = if (reuseExisting) {
            require(existingManaged == requestedPackages)
            TunAttemptResult.Established(requireNotNull(existingTun), existingManaged, emptySet())
        } else null

        for (excludeMulticast in attempts) {
            if (reuseExisting) break
            when (val res = establishAttempt(excludeMulticast)) {
                is TunAttemptResult.Established -> {
                    established = res
                    break
                }
                is TunAttemptResult.ProtectedMembersFailed -> {
                    errorMsg = res.message
                    break
                }
                is TunAttemptResult.NoValidApps -> {
                    errorMsg = res.message
                    break
                }
                is TunAttemptResult.EstablishDenied -> {
                    errorMsg = res.message
                    break
                }
                is TunAttemptResult.EstablishThrew -> {
                    errorMsg = res.message
                }
            }
        }

        if (established == null) {
            val msg = errorMsg ?: "无法建立 VPN 接口"
            return if (existingTun != null) {
                TunHandoverOutcome.PreservedExisting(
                    activeTun = existingTun,
                    managedPackages = existingManaged,
                    errorMessage = msg,
                )
            } else {
                TunHandoverOutcome.InitialFailed(msg)
            }
        }

        // Transactional commit point: push prepared Native networks/DNS & UID rules ONLY AFTER
        // establish() succeeded so failed establish() never mutates active old TUN routing state.
        val rc = try {
            beforeNativeStart()
            startNativeEngine(established.tun)
        } catch (_: Exception) {
            -3
        }
        if (rc != 0) {
            // Android already switched routes to established.tun; close the obsolete old TUN
            // and keep established.tun open as a fail-closed blackhole to prevent default-route leaks.
            if (!reuseExisting && existingTun != null) {
                closeTun(existingTun)
            }
            return TunHandoverOutcome.FailClosedBlackhole(
                blackholeTun = established.tun,
                managedPackages = established.addedPackages,
                failedPackages = established.failedPackages,
                nativeErrorCode = rc,
            )
        }

        // Seamless handover complete: close the superseded old TUN only AFTER new engine is active.
        if (!reuseExisting && existingTun != null) {
            closeTun(existingTun)
        }
        return TunHandoverOutcome.Active(
            activeTun = established.tun,
            managedPackages = established.addedPackages,
            failedPackages = established.failedPackages,
        )
    }
}
