package com.dualroute.app.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.Process
import android.system.OsConstants
import android.util.Log
import androidx.core.app.NotificationCompat
import com.dualroute.app.R
import com.dualroute.app.core.NativeCallback
import com.dualroute.app.core.NativeEngine
import com.dualroute.app.core.NetworkTracker
import com.dualroute.app.data.PolicyStore
import com.dualroute.app.data.ProxyNodeStore
import com.dualroute.app.model.AppNetworkPolicy
import com.dualroute.app.model.AppRoutingRule
import com.dualroute.app.model.CellularDnsMode
import com.dualroute.app.model.DEFAULT_URL_TEST_URL
import com.dualroute.app.model.DualNetworkSnapshot
import com.dualroute.app.model.EngineStatsUi
import com.dualroute.app.model.OutboundRef
import com.dualroute.app.model.OutboundType
import com.dualroute.app.model.PROXY_GROUP_REF_PREFIX
import com.dualroute.app.model.ProxyDnsMode
import com.dualroute.app.model.ProxyGroupConfig
import com.dualroute.app.model.ProxyGroupMode
import com.dualroute.app.model.ProxyNodeConfig
import com.dualroute.app.model.WifiDnsMode
import com.dualroute.app.model.expandOutboundRef
import com.dualroute.app.model.parseCustomDnsServers
import com.dualroute.app.model.resolveGroupNodeIds
import com.dualroute.app.model.usesCellularOutbound
import com.dualroute.app.model.usesWifiOutbound
import com.dualroute.app.ui.MainActivity
import com.dualroute.app.widget.DualRouteWidgetUpdater
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.InetAddress
import java.net.InetSocketAddress

// Status consumers never need the host, password, subscription URL or other node credentials.
data class BoundNodeLabel(
    val name: String,
    val healthKey: String,
    val requiresV6: Boolean = false,
    val restriction: String? = if (requiresV6) "需要 IPv6" else null,
) {
    val nodeId get() = healthKey.substringAfter(":node:")
    val wifi get() = healthKey.startsWith("WIFI:")
}

// Keep one display row per physical path, even for a node shared by both networks.
internal fun boundNodeLabels(
    candidates: List<ProxyNodeConfig>,
    rules: Collection<AppRoutingRule>,
    proxyIpv6Enabled: Boolean = false,
): List<BoundNodeLabel> {
    val byId = candidates.associateBy { it.id }
    val labels = linkedMapOf<String, BoundNodeLabel>()
    fun addLabels(network: String, ref: OutboundRef) {
        if (ref.type != OutboundType.PROXY) return
        for (id in ref.nodeIds) {
            val node = byId[id] ?: continue
            val key = "$network:node:$id"
            val reason = com.dualroute.app.model.proxyRestriction(node.host, proxyIpv6Enabled)
            val needsV6 = com.dualroute.app.model.needsProxyV6(node.host, proxyIpv6Enabled)
            labels.putIfAbsent(key, BoundNodeLabel(node.name, key, needsV6, reason))
        }
    }
    for (rule in rules) {
        if (rule.policy == AppNetworkPolicy.CELLULAR_FIRST) {
            addLabels("CELLULAR", rule.cellularOutbound)
            addLabels("WIFI", rule.wifiOutbound)
        } else {
            addLabels("WIFI", rule.wifiOutbound)
            addLabels("CELLULAR", rule.cellularOutbound)
        }
    }
    return labels.values.toList()
}

data class WidgetProxySummary(
    val label: String = "代理出站 · 无绑定",
    val badge: String = "空闲",
)

data class AllowlistConfirmationRequest(
    val requestId: Long,
    val targetManagedPackages: Set<String>,
    val appliedManagedPackages: Set<String>,
)

data class ConfigApplyFeedback(
    val id: Long,
    val success: Boolean,
    val message: String,
)

data class AppliedDns(
    val wifiDnsMode: WifiDnsMode, val wifiCustomDns: String,
    val cellularDnsMode: CellularDnsMode, val cellularCustomDns: String,
    val proxyDnsMode: ProxyDnsMode, val proxyCustomDns: String,
)

data class ServiceUiState(
    val appliedDns: AppliedDns? = null,
    val running: Boolean = false,
    val statusText: String = "未运行",
    val managedAppCount: Int = 0,
    val failedPolicies: Map<String, AppNetworkPolicy> = emptyMap(),
    val appliedManagedPackages: Set<String> = emptySet(),
    val isSystemLockdownEnabled: Boolean = false,
    val pendingAllowlistConfirmation: AllowlistConfirmationRequest? = null,
    val lastApplyFeedback: ConfigApplyFeedback? = null,
    val lastError: String? = null,
    val pendingConfigRestart: Boolean = false,
    val pendingConfigRestartReason: String? = null,
    val networks: DualNetworkSnapshot = DualNetworkSnapshot(),
    val stats: EngineStatsUi = EngineStatsUi(),
    val proxyDemand: Boolean = false,
    val boundNodes: List<BoundNodeLabel> = emptyList(),
    val widgetProxySummary: WidgetProxySummary = WidgetProxySummary(),
)

internal sealed class AllowlistGateDecision {
    data object ApplyInPlace : AllowlistGateDecision()
    data object ProceedAllowlistChange : AllowlistGateDecision()
    data class RequireConfirmation(val targetManagedPackages: Set<String>) : AllowlistGateDecision()
}

/**
 * Pure, service-authoritative gate that validates allowlist changes against the ACTUAL
 * currently-applied managed set and LIVE `VpnService.isLockdownEnabled` status.
 */
internal object AllowlistConfirmationGate {
    fun evaluate(
        actualTunManaged: Set<String>,
        preparedManaged: Set<String>,
        hasActiveTun: Boolean,
        inBlackhole: Boolean,
        liveSystemLockdownEnabled: Boolean,
        confirmedTargetPackages: Set<String>?,
        confirmedLockdownEnabled: Boolean?,
    ): AllowlistGateDecision {
        val allowlistChanged = preparedManaged != actualTunManaged
        if (!allowlistChanged && (preparedManaged.isEmpty() || (hasActiveTun && !inBlackhole))) {
            return AllowlistGateDecision.ApplyInPlace
        }
        val replacingActiveTunAllowlist = hasActiveTun && allowlistChanged
        if (replacingActiveTunAllowlist && !liveSystemLockdownEnabled) {
            val targetMatches = confirmedTargetPackages != null && confirmedTargetPackages == preparedManaged
            val lockdownStillValid = confirmedLockdownEnabled == false
            if (!targetMatches || !lockdownStillValid) {
                return AllowlistGateDecision.RequireConfirmation(preparedManaged)
            }
        }
        return AllowlistGateDecision.ProceedAllowlistChange
    }
}

internal data class AppliedRuntimeSnapshot(
    val links: com.dualroute.app.model.LinkChecks = com.dualroute.app.model.LinkChecks(),
    val probeEpoch: Long = 0L,
    val probeUrl: String = DEFAULT_URL_TEST_URL,
    val probeMinutes: Int = 5,
    val catalogRevision: Long = 0L,
    val rules: Map<String, AppRoutingRule> = emptyMap(),
    val managedPackages: Set<String> = emptySet(),
    val nodes: List<ProxyNodeConfig> = emptyList(),
    val groups: List<ProxyGroupConfig> = emptyList(),
    val resetFallbackOnRecovery: Boolean = true,
    val lanBypassEnabled: Boolean = true,
    val proxyFeatureEnabled: Boolean = false,
    val wifiDnsMode: WifiDnsMode = WifiDnsMode.ROUTER_AUTO,
    val wifiCustomDns: String = "",
    val cellularDnsMode: CellularDnsMode = CellularDnsMode.CARRIER_AUTO,
    val cellularCustomDns: String = "",
    val proxyIpv6Enabled: Boolean = false,
    val proxyDnsMode: ProxyDnsMode = ProxyDnsMode.CLOUDFLARE,
    val proxyCustomDns: String = "",
)

internal data class EffectiveSlotSignature(
    val type: OutboundType,
    val orderedNodeFingerprints: List<String>,
)

internal data class EffectivePackageSignature(
    val policy: AppNetworkPolicy,
    val fallbackOnProxyFailure: Boolean,
    val wifi: EffectiveSlotSignature,
    val cellular: EffectiveSlotSignature,
)

internal object AppliedSnapshotHelper {

    fun nodeConnectionFingerprint(n: ProxyNodeConfig): String = buildString {
        append(n.id).append('|').append(n.protocol.key).append('|')
            .append(n.host).append(':').append(n.port).append('|')
            .append(n.username).append(':').append(n.password).append('|')
            .append(n.udpEnabled).append('|').append(n.uuid).append('|')
            .append(n.flow).append('|').append(n.encryption).append('|')
            .append(n.network).append('|').append(n.security).append('|')
            .append(n.sni).append('|').append(n.fingerprint).append('|')
            .append(n.publicKey).append('|').append(n.shortId).append('|')
            .append(n.spiderX).append('|').append(n.alpn).append('|')
            .append(n.allowInsecure).append('|').append(n.pinSha256).append('|')
            .append(n.transportHost).append('|').append(n.transportPath).append('|')
            .append(n.transportMode).append('|').append(n.hy2Obfs).append('|')
            .append(n.hy2ObfsPassword).append('|').append(n.hy2Ports).append('|')
            .append(n.hy2UpMbps).append('|').append(n.hy2DownMbps)
    }

    fun effectiveSignatureForRule(
        rule: AppRoutingRule,
        snap: AppliedRuntimeSnapshot,
        nodeHealth: Map<String, com.dualroute.app.model.ProxyHealthUi> = emptyMap(),
        activeGroupPrimary: Map<String, String> = emptyMap(),
    ): EffectivePackageSignature {
        val nodeMap = snap.nodes.associateBy { it.id }
        fun expandSig(ref: OutboundRef, network: String): EffectiveSlotSignature {
            if (!snap.proxyFeatureEnabled || ref.type != OutboundType.PROXY) {
                return EffectiveSlotSignature(OutboundType.DIRECT, emptyList())
            }
            val expanded = expandOutboundRef(
                ref = ref,
                nodes = snap.nodes,
                groups = snap.groups,
                nodeHealth = nodeHealth.filterKeys { it.startsWith("$network:") },
                activeGroupPrimary = activeGroupPrimary.filterKeys { it.startsWith("$network:") }
                    .mapKeys { it.key.substringAfter(':') },
            )
            val fps = expanded.nodeIds.map { id ->
                nodeMap[id]?.let(::nodeConnectionFingerprint) ?: "missing:$id"
            }
            return EffectiveSlotSignature(expanded.type, fps)
        }
        val effectiveRule = rule.effectiveOutboundConfig()
        return EffectivePackageSignature(
            policy = rule.policy,
            fallbackOnProxyFailure = snap.proxyFeatureEnabled && effectiveRule.fallbackOnProxyFailure,
            wifi = expandSig(effectiveRule.wifiOutbound, "WIFI"),
            cellular = expandSig(effectiveRule.cellularOutbound, "CELLULAR"),
        )
    }

    /**
     * Computes the exact set of managed packages whose existing connections must be reset when
     * transitioning from [oldSnap] to [newSnap] (e.g. on user "Restart/Apply").
     * Captures policy changes, group member/order changes, node host/credential edits,
     * proxy feature toggling, LAN bypass changes, and per-channel DNS changes.
     */
    fun computeAffectedPackagesForReset(
        oldSnap: AppliedRuntimeSnapshot,
        newSnap: AppliedRuntimeSnapshot,
        nodeHealth: Map<String, com.dualroute.app.model.ProxyHealthUi> = emptyMap(),
        activeGroupPrimary: Map<String, String> = emptyMap(),
    ): Set<String> {
        val wifiDnsChanged = oldSnap.wifiDnsMode != newSnap.wifiDnsMode ||
            oldSnap.wifiCustomDns != newSnap.wifiCustomDns
        val cellDnsChanged = oldSnap.cellularDnsMode != newSnap.cellularDnsMode ||
            oldSnap.cellularCustomDns != newSnap.cellularCustomDns
        val proxyDnsChanged = oldSnap.proxyIpv6Enabled != newSnap.proxyIpv6Enabled ||
            oldSnap.proxyDnsMode != newSnap.proxyDnsMode ||
            oldSnap.proxyCustomDns != newSnap.proxyCustomDns
        val lanBypassChanged = oldSnap.lanBypassEnabled != newSnap.lanBypassEnabled

        val affected = LinkedHashSet<String>()
        for ((pkg, newRule) in newSnap.rules) {
            val oldRule = oldSnap.rules[pkg]
            if (oldRule == null) {
                affected.add(pkg)
                continue
            }
            val oldSig = effectiveSignatureForRule(oldRule, oldSnap, nodeHealth, activeGroupPrimary)
            val newSig = effectiveSignatureForRule(newRule, newSnap, nodeHealth, activeGroupPrimary)
            if (oldSig != newSig) {
                affected.add(pkg)
                continue
            }
            val usesWifi = newRule.policy.usesWifiOutbound
            val usesCell = newRule.policy.usesCellularOutbound
            val usesProxy = newSnap.proxyFeatureEnabled &&
                (newSig.wifi.type == OutboundType.PROXY || newSig.cellular.type == OutboundType.PROXY)

            if ((wifiDnsChanged && usesWifi) ||
                (cellDnsChanged && usesCell) ||
                (proxyDnsChanged && usesProxy) ||
                (lanBypassChanged && usesWifi)
            ) {
                affected.add(pkg)
            }
        }
        return affected
    }

    /**
     * Resolves group candidate node IDs strictly from the currently [applied] snapshot so
     * unapplied pending edits in ProxyNodeStore can never leak into runtime probing.
     */
    fun resolveAppliedGroupProbeCandidates(
        applied: AppliedRuntimeSnapshot,
        groupId: String,
        nodeHealth: Map<String, com.dualroute.app.model.ProxyHealthUi>,
    ): List<String> {
        if (!applied.proxyFeatureEnabled) return emptyList()
        val grp = applied.groups.firstOrNull { it.id == groupId } ?: return emptyList()
        return resolveGroupNodeIds(grp, applied.nodes, nodeHealth, maxAutoNodes = 200)
    }
}

internal fun applyPendingRestartMark(state: ServiceUiState, reason: String?): ServiceUiState {
    if (!state.running) return state
    return state.copy(
        pendingConfigRestart = true,
        pendingConfigRestartReason = reason?.takeIf { it.isNotBlank() } ?: state.pendingConfigRestartReason,
    )
}

internal fun clearPendingRestartMark(state: ServiceUiState): ServiceUiState {
    if (!state.pendingConfigRestart && state.pendingConfigRestartReason == null) return state
    return state.copy(
        pendingConfigRestart = false,
        pendingConfigRestartReason = null,
    )
}

class DualRouteVpnService : VpnService() {

    companion object {
        // Native state is process-wide. Serialize teardown with replacement service startup.
        private val serviceMutex = Mutex()
        private val editRevision = java.util.concurrent.atomic.AtomicLong()
        const val ACTION_START = "com.dualroute.app.START"
        const val ACTION_STOP = "com.dualroute.app.STOP"
        const val ACTION_RELOAD = "com.dualroute.app.RELOAD"
        const val ACTION_PROBE_EXIT_IP = "com.dualroute.app.PROBE_EXIT_IP"
        const val ACTION_PROBE_PROXIES = "com.dualroute.app.PROBE_PROXIES"
        const val ACTION_PROBE_NODE = "com.dualroute.app.PROBE_NODE"
        const val ACTION_REFRESH_LOCKDOWN = "com.dualroute.app.REFRESH_LOCKDOWN"
        const val EXTRA_NODE_ID = "node_id"
        const val EXTRA_USER_RESTART = "user_restart"
        const val EXTRA_CONFIRMED_ALLOWLIST = "confirmed_allowlist"
        const val EXTRA_CONFIRMED_LOCKDOWN = "confirmed_lockdown"
        const val ACTION_REFRESH_WIFI_SSID = "com.dualroute.app.REFRESH_WIFI_SSID"

        private const val TAG = "DualRouteVpn"
        private const val CHANNEL_ID = "dualroute_status"
        private const val NOTIF_ID = 1001
        private const val TUN_MTU = 1500
        private const val TUN_IPV4 = "198.18.0.1"
        private const val TUN_DNS_V4 = "198.18.0.2"
        private const val TUN_IPV6 = "fd6e:6d65:7267::1"
        private const val TUN_DNS_V6 = "fd6e:6d65:7267::2"

        private val WILDCARD_V4: InetSocketAddress =
            InetSocketAddress(InetAddress.getByName("0.0.0.0"), 0)
        private val WILDCARD_V6: InetSocketAddress =
            InetSocketAddress(InetAddress.getByName("::"), 0)

        private val _uiState = MutableStateFlow(ServiceUiState())
        val uiState: StateFlow<ServiceUiState> = _uiState.asStateFlow()

        private val _uiVisible = MutableStateFlow(false)
        private val confirmReqSeq = java.util.concurrent.atomic.AtomicLong(0L)
        private val applyFeedbackSeq = java.util.concurrent.atomic.AtomicLong(0L)

        fun setUiVisible(visible: Boolean) {
            _uiVisible.value = visible
        }

        fun refreshLockdownState(context: Context) {
            if (_uiState.value.running) {
                context.startService(
                    Intent(context, DualRouteVpnService::class.java).setAction(ACTION_REFRESH_LOCKDOWN)
                )
            }
        }

        fun dismissAllowlistConfirmation() {
            if (_uiState.value.pendingAllowlistConfirmation != null) {
                _uiState.update { it.copy(pendingAllowlistConfirmation = null) }
            }
        }

        private const val EXTRA_TRANSITION = "transition_ticket"
        private val target = ToggleTarget()

        // Widget and tile callbacks run on the main thread. Keep the displayed state factual.
        internal fun runningForToggle() = target.running(uiState.value.running)

        fun start(context: Context) = requestRunning(context, true)
        fun stop(context: Context) = requestRunning(context, false)

        private fun requestRunning(context: Context, running: Boolean) {
            BootDelayJobService.cancel(context)
            target.submit(running) { ticket ->
                val intent = Intent(context, DualRouteVpnService::class.java)
                    .setAction(if (running) ACTION_START else ACTION_STOP)
                    .putExtra(EXTRA_TRANSITION, ticket)
                val result = if (running) context.startForegroundService(intent) else context.startService(intent)
                result != null
            }
        }

        fun reload(context: Context) {
            if (_uiState.value.running) {
                context.startService(
                    Intent(context, DualRouteVpnService::class.java).setAction(ACTION_RELOAD)
                )
            }
        }

        fun markConfigPendingRestart(reason: String? = null) {
            editRevision.incrementAndGet()
            _uiState.update { applyPendingRestartMark(it, reason).copy(pendingAllowlistConfirmation = null) }
        }

        fun restartToApplyConfig(
            context: Context,
            confirmedAllowlist: Set<String>? = null,
            confirmedLockdownEnabled: Boolean? = null,
        ) {
            if (_uiState.value.running) {
                val intent = Intent(context, DualRouteVpnService::class.java)
                    .setAction(ACTION_RELOAD)
                    .putExtra(EXTRA_USER_RESTART, true)
                if (confirmedAllowlist != null) {
                    intent.putStringArrayListExtra(EXTRA_CONFIRMED_ALLOWLIST, ArrayList(confirmedAllowlist))
                    intent.putExtra(EXTRA_CONFIRMED_LOCKDOWN, confirmedLockdownEnabled ?: false)
                }
                context.startService(intent)
            } else {
                _uiState.update { clearPendingRestartMark(it).copy(pendingAllowlistConfirmation = null) }
            }
        }

        fun probeExitIps(context: Context) {
            if (_uiState.value.running) {
                context.startService(
                    Intent(context, DualRouteVpnService::class.java).setAction(ACTION_PROBE_EXIT_IP)
                )
            }
        }

        private const val VERIFY_LINK = "com.dualroute.app.VERIFY_LINK"
        fun verifyLink(context: Context, mobile: Boolean) {
            if (_uiState.value.running) context.startService(
                Intent(context, DualRouteVpnService::class.java).setAction(VERIFY_LINK).putExtra("mobile", mobile))
        }

        fun probeProxies(context: Context) {
            if (_uiState.value.running) {
                context.startService(
                    Intent(context, DualRouteVpnService::class.java).setAction(ACTION_PROBE_PROXIES)
                )
            }
        }

        fun probeNode(context: Context, nodeId: String) {
            if (_uiState.value.running && nodeId.isNotBlank()) {
                context.startService(
                    Intent(context, DualRouteVpnService::class.java)
                        .setAction(ACTION_PROBE_NODE)
                        .putExtra(EXTRA_NODE_ID, nodeId)
                )
            }
        }

        fun refreshWifiSsid(context: Context) {
            if (_uiState.value.running) {
                context.startService(
                    Intent(context, DualRouteVpnService::class.java).setAction(ACTION_REFRESH_WIFI_SSID)
                )
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var destroyed = false
    private lateinit var cm: ConnectivityManager
    private lateinit var policyStore: PolicyStore
    private lateinit var nodeStore: ProxyNodeStore

    private var tracker: NetworkTracker? = null
    // Single source of truth for Android's live TUN allowlist & blackhole state, shared by
    // AllowlistConfirmationGate and TunHandoverCoordinator old-member protection.
    private var activeTunState: ActiveTunState<ParcelFileDescriptor> = ActiveTunState()
    private var statsJob: Job? = null
    private var widgetSyncJob: Job? = null
    private var urlTestJob: Job? = null
    private var initialProbeJob: Job? = null
    private var lastWidgetPushKey: String = ""
    private val activeGroupPrimary = ConcurrentHashMap<String, String>()
    private val probeMutex = Mutex()
    private var appliedSnapshot: AppliedRuntimeSnapshot = AppliedRuntimeSnapshot()
    private var lastNativeNetKey: String = ""
    private var lastUnderlyingHandles: List<Long> = emptyList()
    @Volatile
    private var stoppingOrStopped: Boolean = false
    private var latestSnapshot: DualNetworkSnapshot = DualNetworkSnapshot()
    private var latestUnderlying: List<Network> = emptyList()

    private fun readLockdownEnabled(): Boolean = runCatching {
        isLockdownEnabled
    }.getOrDefault(false)

    private fun commitAppliedSnapshot(snap: AppliedRuntimeSnapshot) {
        appliedSnapshot = snap
        tracker?.configureChecks(snap.links)
        _uiState.update { state ->
            state.copy(appliedDns = if (snap.probeEpoch == 0L) null else AppliedDns(
                snap.wifiDnsMode, snap.wifiCustomDns, snap.cellularDnsMode, snap.cellularCustomDns,
                snap.proxyDnsMode, snap.proxyCustomDns,
            ))
        }
        urlTestJob?.cancel()
        urlTestJob = null
        activeGroupPrimary.keys.retainAll(snap.boundUrlGroups().flatMap {
            listOf("WIFI:${it.group.id}", "CELLULAR:${it.group.id}")
        }.toSet())
        if (snap.rules.isEmpty()) {
            _uiState.update { it.copy(proxyDemand = false, boundNodes = emptyList(), widgetProxySummary = WidgetProxySummary()) }
            if (!stoppingOrStopped && snap.probeEpoch != 0L) {
                // Standby has no TUN, but user-initiated tests still need protected sockets.
                NativeEngine.nativeAttachCallback(nativeCallback)
                pushNetworksToNative(latestSnapshot, cfg = snap, force = true)
                pushUidRulesToNative(snap)
            }
        }
        if (!stoppingOrStopped) startUrlTestLoop(snap)
    }

    private suspend fun buildPreparedSnapshot(): AppliedRuntimeSnapshot =
        nodeStore.runtimeSnapshot { settings, loadNodes, loadGroups ->
        val stored = settings.rules.filterValues { it.policy != AppNetworkPolicy.SYSTEM_DEFAULT }
            .filterKeys { it != packageName && resolveUid(it) != null }
        // Preserve the old user's explicit opt-out only until the migration choice is committed.
        val managed = if (!settings.legacyProxyPending) stored else stored.mapValues { (_, rule) ->
            rule.copy(wifiOutbound = OutboundRef(), cellularOutbound = OutboundRef())
        }
        val demand = !settings.legacyProxyPending && managed.values.any { it.requiresProxy() }
        val nodes = if (demand) loadNodes() else emptyList()
        val groups = if (demand) loadGroups() else emptyList()
        AppliedRuntimeSnapshot(
            probeEpoch = android.os.SystemClock.elapsedRealtimeNanos(),
            links = settings.links,
            probeUrl = settings.probeUrl,
            probeMinutes = settings.probeMinutes,
            catalogRevision = nodeStore.catalogRevision,
            rules = managed,
            managedPackages = managed.keys.toSet(),
            nodes = nodes,
            groups = groups,
            resetFallbackOnRecovery = settings.resetFallbackOnRecovery,
            lanBypassEnabled = settings.lanBypassEnabled,
            proxyFeatureEnabled = demand,
            wifiDnsMode = settings.wifiDnsMode,
            wifiCustomDns = settings.wifiCustomDns,
            cellularDnsMode = settings.cellularDnsMode,
            cellularCustomDns = settings.cellularCustomDns,
            proxyIpv6Enabled = settings.proxyIpv6Enabled,
            proxyDnsMode = settings.proxyDnsMode,
            proxyCustomDns = settings.proxyCustomDns,
        )
    }

    private val nativeCallback = object : NativeCallback {
        override fun protectFd(fd: Int): Boolean = this@DualRouteVpnService.protect(fd)

        override fun resolveOwnerUid(
            proto: Int,
            srcIp: String,
            srcPort: Int,
            dstIp: String,
            dstPort: Int,
        ): Int {
            return try {
                val localAddr = InetSocketAddress(InetAddress.getByName(srcIp), srcPort)
                val remoteAddr = InetSocketAddress(InetAddress.getByName(dstIp), dstPort)
                var uid = cm.getConnectionOwnerUid(proto, localAddr, remoteAddr)
                if ((uid <= 0 || uid == Process.INVALID_UID) && proto == OsConstants.IPPROTO_UDP) {
                    val wildcardRemote = if (srcIp.contains(':')) WILDCARD_V6 else WILDCARD_V4
                    uid = cm.getConnectionOwnerUid(proto, localAddr, wildcardRemote)
                }
                if (uid == Process.INVALID_UID) -1 else uid
            } catch (e: Exception) {
                Log.w(TAG, "getConnectionOwnerUid error: ${e.message}")
                -1
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        cm = getSystemService(ConnectivityManager::class.java)
        policyStore = PolicyStore(applicationContext)
        nodeStore = ProxyNodeStore(applicationContext)
    }

    private val commands = ServiceCommands()
    private var activeStart = 0L

    // Acquire or enqueue on the main thread in delivery order. Heavy work stays on IO.
    private fun enqueueTransition(ticket: Long = 0L, block: suspend () -> Unit) {
        scope.launch(Dispatchers.Main.immediate) {
            serviceMutex.withLock { kotlinx.coroutines.withContext(Dispatchers.IO) { block() } }
        }.invokeOnCompletion { target.complete(ticket) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = synchronized(commands) {
        handleCommand(intent, startId)
    }

    private fun handleCommand(intent: Intent?, startId: Int): Int {
        commands.delivered(startId)
        val ticket = intent?.getLongExtra(EXTRA_TRANSITION, 0L) ?: 0L
        when (intent?.action) {
            ACTION_STOP -> {
                _uiState.update { it.copy(statusText = "正在停止...") }
                val token = commands.transition()
                enqueueTransition(ticket) { stopAllLocked(stopSelfNow = true, token = token) }
                return START_NOT_STICKY
            }
            ACTION_RELOAD -> {
                val userRestart = intent.getBooleanExtra(EXTRA_USER_RESTART, false)
                val confirmedList = intent.getStringArrayListExtra(EXTRA_CONFIRMED_ALLOWLIST)?.toSet()
                val confirmedLockdown = if (confirmedList != null) {
                    intent.getBooleanExtra(EXTRA_CONFIRMED_LOCKDOWN, false)
                } else {
                    null
                }
                scope.launch {
                    serviceMutex.withLock {
                        if (destroyed || stoppingOrStopped || !_uiState.value.running) return@withLock
                        val revision = editRevision.get()
                        applyPolicyReload(
                            userRestart = userRestart,
                            confirmedAllowlist = confirmedList,
                            confirmedLockdownEnabled = confirmedLockdown,
                        )
                        if (revision != editRevision.get()) markConfigPendingRestart("另有新配置待生效")
                    }
                }
                return START_STICKY
            }
            ACTION_REFRESH_LOCKDOWN -> {
                if (_uiState.value.running) {
                    val lockdown = readLockdownEnabled()
                    _uiState.update { if (it.running) it.copy(isSystemLockdownEnabled = lockdown) else it }
                }
                return START_STICKY
            }
            VERIFY_LINK -> {
                if (!com.dualroute.app.data.ConfigLock.locked.value && !_uiState.value.pendingConfigRestart)
                    tracker?.verifyLink(intent.getBooleanExtra("mobile", false))
                return START_STICKY
            }
            ACTION_PROBE_EXIT_IP -> {
                scope.launch { tracker?.probePublicExitIps() }
                return START_STICKY
            }
            ACTION_PROBE_PROXIES, ACTION_PROBE_NODE -> {
                val nodeId = if (intent.action == ACTION_PROBE_NODE)
                    intent.getStringExtra(EXTRA_NODE_ID)?.takeIf { it.isNotBlank() } ?: return START_STICKY
                else null
                scope.launch {
                    val snap = serviceMutex.withLock { appliedSnapshot }
                    runCatalogProbe(snap, null, nodeId = nodeId)
                }
                return START_STICKY
            }
            ACTION_REFRESH_WIFI_SSID -> {
                scope.launch { tracker?.refreshWifiSsid() }
                return START_STICKY
            }
            else -> {
                if (destroyed) {
                    target.complete(ticket)
                    return START_NOT_STICKY
                }
                val token = commands.transition {
                    startInForeground(if (_uiState.value.running) _uiState.value.statusText else "正在启动双网分应用路由...")
                }
                enqueueTransition(ticket) {
                    if (destroyed || !commands.current(token)) return@enqueueTransition
                    activeStart = token
                    if (tracker != null) return@enqueueTransition
                    stoppingOrStopped = false
                    val revision = editRevision.get()
                    startRouting()
                    if (revision != editRevision.get()) markConfigPendingRestart("另有新配置待生效")
                }
                return START_STICKY
            }
        }
    }

    private suspend fun startRouting() {
        val prepared = buildPreparedSnapshot()
        val needsCellular = prepared.rules.values.any { it.policy.needsCellularKeepAlive }

        if (tracker == null) {
            tracker = NetworkTracker(
                context = applicationContext,
                scope = scope,
                onSnapshotChanged = { snap, underlying -> handleNetworkSnapshot(snap, underlying) },
                onNetworkLost = { kind, lostHandle ->
                    Log.i(TAG, "Network lost: $kind handle=$lostHandle -> resetting bound connections")
                    NativeEngine.nativeResetConnectionsForNetwork(lostHandle)
                },
                onNetworkStabilized = { kind, readyHandle ->
                    handlePreferredNetworkStabilized(kind, readyHandle)
                },
            )
            tracker?.configureChecks(prepared.links)
            tracker?.start(needsCellular)
        } else {
            tracker?.updateCellularKeepAlive(needsCellular)
        }

        if (prepared.rules.isEmpty()) {
            closeTunAndEngine()
            commitAppliedSnapshot(prepared.copy(managedPackages = emptySet()))
            val lockdownNow = readLockdownEnabled()
            _uiState.update { state ->
                state.copy(
                    running = true,
                    statusText = "待机中 · 全部应用遵循系统默认，零拦截开销",
                    managedAppCount = 0,
                    failedPolicies = emptyMap(),
                    appliedManagedPackages = emptySet(),
                    isSystemLockdownEnabled = lockdownNow,
                    lastError = null,
                    pendingConfigRestart = false,
                    pendingConfigRestartReason = null,
                )
            }
            updateNotification("待机中 · 0 个受管应用")
            DualRouteTileService.requestSync(applicationContext)
            startStatsLoop()
            return
        }

        establishOrRebuildTun(prepared)
        DualRouteTileService.requestSync(applicationContext)
        startStatsLoop()
        scheduleInitialConnectivityProbe()
    }

    private suspend fun applyPolicyReload(
        userRestart: Boolean = false,
        confirmedAllowlist: Set<String>? = null,
        confirmedLockdownEnabled: Boolean? = null,
    ) {
        val prepared = buildPreparedSnapshot()
        val liveLockdown = readLockdownEnabled()

        val storeHealth = nodeStore.storeHealthFlow.value
        val vaultWarning = if (prepared.proxyFeatureEnabled && storeHealth.isLocked) {
            storeHealth.message ?: "加密节点仓库暂不可用，代理绑定保持失败关闭，请重试解锁"
        } else {
            null
        }

        // Authoritative service-side allowlist gate: compares the ACTUAL allowlist currently held
        // by Android's live TUN (including FailClosedBlackhole) against preparedManaged with LIVE
        // isLockdownEnabled() before touching TUN or Native.
        val currentTun = activeTunState
        val gate = AllowlistConfirmationGate.evaluate(
            actualTunManaged = currentTun.managedPackages,
            preparedManaged = prepared.rules.keys,
            hasActiveTun = currentTun.hasActiveTun,
            inBlackhole = currentTun.inBlackhole,
            liveSystemLockdownEnabled = liveLockdown,
            confirmedTargetPackages = confirmedAllowlist,
            confirmedLockdownEnabled = confirmedLockdownEnabled,
        )

        if (gate is AllowlistGateDecision.RequireConfirmation) {
            val confirmationId = confirmReqSeq.incrementAndGet()
            _uiState.update { state ->
                state.copy(
                    isSystemLockdownEnabled = liveLockdown,
                    appliedManagedPackages = currentTun.managedPackages,
                    pendingAllowlistConfirmation = AllowlistConfirmationRequest(
                        requestId = confirmationId,
                        targetManagedPackages = gate.targetManagedPackages,
                        appliedManagedPackages = currentTun.managedPackages,
                    ),
                )
            }
            return
        }

        // Clear any superseded confirmation prompt once gate approves proceeding.
        if (_uiState.value.pendingAllowlistConfirmation != null) {
            _uiState.update { it.copy(pendingAllowlistConfirmation = null) }
        }

        // Case 1: User removed all managed apps -> enter zero-overhead standby cleanly.
        if (prepared.rules.isEmpty()) {
            closeTunAndEngine()
            commitAppliedSnapshot(prepared.copy(managedPackages = emptySet()))
            tracker?.updateCellularKeepAlive(false)
            val feedbackId = if (userRestart) applyFeedbackSeq.incrementAndGet() else 0L
            _uiState.update { state ->
                state.copy(
                    running = true,
                    statusText = "待机中 · 全部应用遵循系统默认，零拦截开销",
                    managedAppCount = 0,
                    failedPolicies = emptyMap(),
                    appliedManagedPackages = emptySet(),
                    isSystemLockdownEnabled = liveLockdown,
                    pendingAllowlistConfirmation = null,
                    lastApplyFeedback = if (userRestart) {
                        ConfigApplyFeedback(feedbackId, true, "已应用配置：当前 0 个受管应用，进入零拦截待机")
                    } else {
                        state.lastApplyFeedback
                    },
                    lastError = vaultWarning,
                    pendingConfigRestart = false,
                    pendingConfigRestartReason = null,
                )
            }
            updateNotification("待机中 · 0 个受管应用")
            DualRouteTileService.requestSync(applicationContext)
            DualRouteWidgetUpdater.requestUpdate(applicationContext)
            return
        }

        // Reuse only the Android interface. Every explicit apply starts a fresh stack.
        establishOrRebuildTun(prepared, extraWarning = vaultWarning, emitUserFeedback = userRestart)
        DualRouteTileService.requestSync(applicationContext)
        DualRouteWidgetUpdater.requestUpdate(applicationContext)
    }

    private data class BuiltVpnResult(
        val builder: Builder,
        val addedPackages: Set<String>,
        val failedPackages: Set<String>,
    )

    private fun establishOrRebuildTun(
        prepared: AppliedRuntimeSnapshot,
        extraWarning: String? = null,
        emitUserFeedback: Boolean = false,
    ) {
        val currentTun = activeTunState
        val oldPfd = currentTun.tun
        val oldManaged = currentTun.managedPackages
        val requestedPkgs = prepared.rules.keys
        val attempts = listOf(true, false)

        val reuse = oldPfd != null && oldManaged == requestedPkgs
        var installed = if (reuse) prepared.copy(managedPackages = oldManaged) else prepared
        val outcome = TunHandoverCoordinator.execute(
            requestedPackages = requestedPkgs,
            existingTun = oldPfd,
            reuseExisting = reuse,
            existingManaged = oldManaged,
            attempts = attempts,
            establishAttempt = { excludeMulticast ->
                val built = buildVpnBuilder(requestedPkgs, excludeMulticast)
                val failedProtected = TunHandoverCoordinator.findFailedProtectedMembers(
                    existingManaged = oldManaged,
                    requestedPackages = requestedPkgs,
                    failedPackages = built.failedPackages,
                )
                if (failedProtected.isNotEmpty()) {
                    TunAttemptResult.ProtectedMembersFailed(
                        failedProtectedPackages = failedProtected,
                        message = "仍需受保护的已接管应用添加失败，已中止切换并保留原配置：${failedProtected.joinToString(", ")}",
                    )
                } else if (built.addedPackages.isEmpty()) {
                    TunAttemptResult.NoValidApps("未找到有效的已安装受管应用")
                } else {
                    try {
                        val established = built.builder.establish()
                        if (established != null) {
                            installed = prepared.copy(managedPackages = built.addedPackages)
                            TunAttemptResult.Established(
                                tun = established,
                                addedPackages = built.addedPackages,
                                failedPackages = built.failedPackages,
                            )
                        } else {
                            TunAttemptResult.EstablishDenied("VPN 权限未授予或被系统拒绝")
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "establish(excludeMulticast=$excludeMulticast) threw: ${e.message}")
                        TunAttemptResult.EstablishThrew(e.message ?: "establish() 异常")
                    }
                }
            },
            beforeNativeStart = {
                // The service owns the original FD. Native owns only a dup, even on restart.
                urlTestJob?.cancel()
                urlTestJob = null
                activeGroupPrimary.clear()
                NativeEngine.nativeStop()
                NativeEngine.nativeUpdatePolicies("{}")
                pushNetworksToNative(latestSnapshot, cfg = prepared, force = true)
                pushUidRulesToNative(installed)
            },
            startNativeEngine = { newPfd ->
                val dupFd = runCatching { ParcelFileDescriptor.dup(newPfd.fileDescriptor) }.getOrNull()
                    ?: return@execute -2
                NativeEngine.nativeStart(dupFd.detachFd(), TUN_MTU, nativeCallback)
            },
            closeTun = { pfd -> runCatching { pfd.close() } },
        )

        activeTunState = TunHandoverCoordinator.applyOutcome(currentTun, outcome)

        when (outcome) {
            is TunHandoverOutcome.Active -> {
                commitAppliedSnapshot(installed)
                val needsCellular = prepared.rules.values.any { it.policy.needsCellularKeepAlive }
                tracker?.updateCellularKeepAlive(needsCellular)
                val actualCount = activeTunState.managedPackages.size
                val status = if (outcome.failedPackages.isNotEmpty()) {
                    "运行中 · 实际托管 $actualCount 个应用（${outcome.failedPackages.size} 个未添加）"
                } else {
                    "运行中 · 已托管 $actualCount 个应用，其余应用绕过 VPN"
                }
                val lockdownNow = readLockdownEnabled()
                val feedbackId = if (emitUserFeedback) applyFeedbackSeq.incrementAndGet() else 0L
                _uiState.update { state ->
                    state.copy(
                        running = true,
                        statusText = status,
                        managedAppCount = actualCount,
                        failedPolicies = failedPolicySummary(prepared.rules, outcome.failedPackages),
                        appliedManagedPackages = activeTunState.managedPackages,
                        isSystemLockdownEnabled = lockdownNow,
                        pendingAllowlistConfirmation = null,
                        lastApplyFeedback = if (emitUserFeedback) {
                            val msg = if (reuse) {
                                "已重启内部路由并应用最新配置"
                            } else if (outcome.failedPackages.isNotEmpty()) {
                                "已重建 VPN（实际接管 $actualCount 个，${outcome.failedPackages.size} 个添加失败）"
                            } else {
                                "已重建 VPN 并应用最新受管名单（$actualCount 个应用）"
                            }
                            ConfigApplyFeedback(feedbackId, true, msg)
                        } else {
                            state.lastApplyFeedback
                        },
                        lastError = extraWarning,
                        pendingConfigRestart = false,
                        pendingConfigRestartReason = null,
                    )
                }
                updateNotification("运行中 · $actualCount 个受管应用")
                startWidgetSyncLoop()
                DualRouteWidgetUpdater.requestUpdate(applicationContext)
            }
            is TunHandoverOutcome.PreservedExisting -> {
                // Establish/allowlist failed BEFORE Android replaced the old TUN:
                // Old TUN, old allowlist, old blackhole state, old Native rules, and old DNS remain 100% untouched!
                val count = activeTunState.managedPackages.size
                val preservedStatus = if (activeTunState.inBlackhole) {
                    "引擎异常 · 已保持黑洞隔离 ($count 应用)"
                } else {
                    "运行中 · 保留原接管 ($count 应用)，新配置未生效"
                }
                val lockdownNow = readLockdownEnabled()
                val feedbackId = if (emitUserFeedback) applyFeedbackSeq.incrementAndGet() else 0L
                _uiState.update { state ->
                    state.copy(
                        running = true,
                        statusText = preservedStatus,
                        managedAppCount = count,
                        appliedManagedPackages = activeTunState.managedPackages,
                        isSystemLockdownEnabled = lockdownNow,
                        pendingAllowlistConfirmation = null,
                        lastApplyFeedback = if (emitUserFeedback) {
                            ConfigApplyFeedback(
                                feedbackId,
                                false,
                                "重建 VPN 失败，已保留原配置与接管：${outcome.errorMessage}",
                            )
                        } else {
                            state.lastApplyFeedback
                        },
                        lastError = "重建 VPN 失败，已完整保留原规则与原接管：${outcome.errorMessage}",
                        pendingConfigRestart = true,
                        pendingConfigRestartReason = "新配置未生效，点击重试",
                    )
                }
                updateNotification(if (activeTunState.inBlackhole) "引擎异常 · 已保持隔离防泄漏 ($count 应用)" else "运行中 · 保留原接管 ($count 应用)")
                DualRouteWidgetUpdater.requestUpdate(applicationContext)
            }
            is TunHandoverOutcome.FailClosedBlackhole -> {
                urlTestJob?.cancel()
                NativeEngine.nativeUpdatePolicies("{}")
                _uiState.update { it.copy(proxyDemand = false, boundNodes = emptyList(), widgetProxySummary = WidgetProxySummary("代理出站 · 已隔离", "阻断")) }
                // Android ALREADY handed over routes to newTun (B), but native engine failed to start.
                // activeTunState now holds (newTun, B, inBlackhole=true) as the single source of truth,
                // so any subsequent request (e.g. B -> A) compares against B and enforces confirmation & protection.
                val count = activeTunState.managedPackages.size
                val lockdownNow = readLockdownEnabled()
                val feedbackId = if (emitUserFeedback) applyFeedbackSeq.incrementAndGet() else 0L
                _uiState.update { state ->
                    state.copy(
                        running = true,
                        statusText = "引擎异常 · 已保持黑洞隔离 ($count 应用)",
                        failedPolicies = failedPolicySummary(prepared.rules, outcome.failedPackages),
                        managedAppCount = count,
                        appliedManagedPackages = activeTunState.managedPackages,
                        isSystemLockdownEnabled = lockdownNow,
                        pendingAllowlistConfirmation = null,
                        lastApplyFeedback = if (emitUserFeedback) {
                            ConfigApplyFeedback(
                                feedbackId,
                                false,
                                "原生引擎启动失败 (code=${outcome.nativeErrorCode})，已保持黑洞隔离，请重试",
                            )
                        } else {
                            state.lastApplyFeedback
                        },
                        lastError = "Go 原生引擎启动失败 (code=${outcome.nativeErrorCode})，已保持 TUN 隔离防止流量泄漏，请重试或停止服务",
                        pendingConfigRestart = true,
                        pendingConfigRestartReason = "引擎启动失败，点击重试",
                    )
                }
                updateNotification("引擎异常 · 已保持隔离防泄漏 ($count 应用)")
                DualRouteWidgetUpdater.requestUpdate(applicationContext)
            }
            is TunHandoverOutcome.InitialFailed -> {
                _uiState.update { state ->
                    state.copy(
                        running = false,
                        statusText = "启动失败",
                        appliedManagedPackages = emptySet(),
                        lastError = outcome.errorMessage,
                    )
                }
                stopAllLocked(stopSelfNow = true)
            }
        }
    }

    private fun buildVpnBuilder(pkgs: Set<String>, excludeMulticast: Boolean): BuiltVpnResult {
        val builder = Builder()
            .setSession("双网路由 DualRoute")
            .setMtu(TUN_MTU)
            .addAddress(TUN_IPV4, 24)
            .addRoute("0.0.0.0", 0)
            .addDnsServer(TUN_DNS_V4)
            .addAddress(TUN_IPV6, 64)
            .addRoute("::", 0)
            .addDnsServer(TUN_DNS_V6)
            .setConfigureIntent(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
                )
            )

        builder.setMetered(false)
        if (latestUnderlying.isNotEmpty()) {
            builder.setUnderlyingNetworks(latestUnderlying.toTypedArray())
        }

        if (excludeMulticast) {
            runCatching {
                builder.excludeRoute(IpPrefix(InetAddress.getByName("224.0.0.0"), 4))
                builder.excludeRoute(IpPrefix(InetAddress.getByName("255.255.255.255"), 32))
                builder.excludeRoute(IpPrefix(InetAddress.getByName("ff00::"), 8))
            }.onFailure { Log.w(TAG, "excludeRoute skipped: ${it.message}") }
        }

        val added = LinkedHashSet<String>()
        val failed = LinkedHashSet<String>()
        for (pkg in pkgs) {
            if (pkg == packageName) continue
            runCatching {
                builder.addAllowedApplication(pkg)
                added.add(pkg)
            }.onFailure {
                Log.w(TAG, "addAllowedApplication failed for $pkg: ${it.message}")
                failed.add(pkg)
            }
        }
        return BuiltVpnResult(builder, added, failed)
    }

    private fun handleNetworkSnapshot(snap: DualNetworkSnapshot, underlying: List<Network>) {
        latestSnapshot = snap
        latestUnderlying = underlying
        pushNetworksToNative(snap)
        if (activeTunState.hasActiveTun) {
            val handles = underlying.map { it.networkHandle }
            if (handles != lastUnderlyingHandles) {
                lastUnderlyingHandles = handles
                runCatching {
                    setUnderlyingNetworks(if (underlying.isEmpty()) null else underlying.toTypedArray())
                }
            }
        }
        _uiState.update { it.copy(networks = snap) }
        val widgetNetKey = "${snap.wifi.isReady}|${snap.wifi.publicIp}|${snap.wifi.publicRegion}|${snap.cellular.isReady}|${snap.cellular.publicIp}|${snap.cellular.publicRegion}"
        if (widgetNetKey != lastWidgetPushKey) {
            lastWidgetPushKey = widgetNetKey
            DualRouteWidgetUpdater.requestUpdate(applicationContext)
        }
    }

    private fun pushNetworksToNative(
        snap: DualNetworkSnapshot,
        cfg: AppliedRuntimeSnapshot = appliedSnapshot,
        force: Boolean = false,
    ) {
        val w = snap.wifi
        val c = snap.cellular
        val o = snap.other
        val effectiveWifiDns = when {
            cfg.wifiDnsMode == WifiDnsMode.CUSTOM ->
                parseCustomDnsServers(cfg.wifiCustomDns)
            cfg.wifiDnsMode.servers.isNotEmpty() -> cfg.wifiDnsMode.servers
            else -> w.dnsServers
        }
        val effectiveCellDns = when {
            cfg.cellularDnsMode == CellularDnsMode.CUSTOM ->
                parseCustomDnsServers(cfg.cellularCustomDns)
            cfg.cellularDnsMode.servers.isNotEmpty() -> cfg.cellularDnsMode.servers
            else -> c.dnsServers
        }
        val wHandle = if (w.isReady) w.handle else 0L
        val cHandle = if (c.isReady) c.handle else 0L
        val oHandle = if (o.isReady) o.handle else 0L
        val netKey = buildString {
            append(wHandle).append('|').append(w.hasV4).append('|').append(w.hasV6).append('|')
            append(cfg.wifiDnsMode.name).append(effectiveWifiDns.joinToString(",")).append('#')
            append(cHandle).append('|').append(c.hasV4).append('|').append(c.hasV6).append('|')
            append(cfg.cellularDnsMode.name).append(effectiveCellDns.joinToString(",")).append('#')
            append(oHandle).append('|').append(o.hasV4).append('|').append(o.hasV6)
        }
        if (!force && netKey == lastNativeNetKey) {
            return
        }
        lastNativeNetKey = netKey
        NativeEngine.nativeUpdateNetworks(
            wifiHandle = wHandle,
            wifiV4 = w.hasV4,
            wifiV6 = w.hasV6,
            wifiDnsJson = NativeEngine.encodeDnsList(effectiveWifiDns, cfg.wifiDnsMode == WifiDnsMode.CUSTOM || cfg.wifiDnsMode.servers.isNotEmpty()),
            cellHandle = cHandle,
            cellV4 = c.hasV4,
            cellV6 = c.hasV6,
            cellDnsJson = NativeEngine.encodeDnsList(effectiveCellDns, cfg.cellularDnsMode == CellularDnsMode.CUSTOM || cfg.cellularDnsMode.servers.isNotEmpty()),
            otherHandle = oHandle,
            otherV4 = o.hasV4,
            otherV6 = o.hasV6,
        )
    }

    private fun handlePreferredNetworkStabilized(recoveredKind: String, readyHandle: Long) {
        if (recoveredKind != "WIFI" && recoveredKind != "CELLULAR") return
        Log.i(TAG, "$recoveredKind stabilized (handle=$readyHandle); resetting only fallback connections")
        NativeEngine.nativeResetFallbackForKind(recoveredKind)
    }

    private fun primariesFor(network: String) = activeGroupPrimary.filterKeys { it.startsWith("$network:") }
        .mapKeys { it.key.substringAfter(':') }

    private fun pushUidRulesToNative(cfg: AppliedRuntimeSnapshot) {
        pushUidRulesToNative(
            probeEpoch = cfg.probeEpoch,
            probeUrl = cfg.probeUrl, probeMinutes = cfg.probeMinutes,
            rules = cfg.rules.filterKeys { it in cfg.managedPackages },
            nodes = cfg.nodes,
            groups = cfg.groups,
            lanBypass = cfg.lanBypassEnabled,
            resetFallbackOnRecovery = cfg.resetFallbackOnRecovery,
            proxyEnabled = cfg.proxyFeatureEnabled,
            proxyIpv6Enabled = cfg.proxyIpv6Enabled,
            proxyDnsModeVal = cfg.proxyDnsMode,
            proxyCustomDnsVal = cfg.proxyCustomDns,
        )
    }

    private fun pushUidRulesToNative(
        probeEpoch: Long,
        probeUrl: String, probeMinutes: Int,
        rules: Map<String, AppRoutingRule>,
        nodes: List<ProxyNodeConfig>,
        groups: List<ProxyGroupConfig>,
        lanBypass: Boolean = appliedSnapshot.lanBypassEnabled,
        resetFallbackOnRecovery: Boolean = appliedSnapshot.resetFallbackOnRecovery,
        proxyEnabled: Boolean = appliedSnapshot.proxyFeatureEnabled,
        proxyIpv6Enabled: Boolean = appliedSnapshot.proxyIpv6Enabled,
        proxyDnsModeVal: ProxyDnsMode = appliedSnapshot.proxyDnsMode,
        proxyCustomDnsVal: String = appliedSnapshot.proxyCustomDns,
    ) {
        val currentHealth = NativeEngine.getStats().nodeHealth
        val uidRules = linkedMapOf<Int, AppRoutingRule>()
        val autoGroups = groups.filter { it.mode == ProxyGroupMode.URL_TEST }.mapTo(hashSetOf()) { it.refId }
        val wifiHealth by lazy { currentHealth.filterKeys { it.startsWith("WIFI:") } }
        val cellHealth by lazy { currentHealth.filterKeys { it.startsWith("CELLULAR:") } }
        val wifiPrimary = primariesFor("WIFI")
        val cellPrimary = primariesFor("CELLULAR")
        for ((pkg, storedRule) in rules) {
            val uid = resolveUid(pkg) ?: continue
            val r = storedRule.effectiveOutboundConfig()
            val expandedWifi = if (r.wifiOutbound.type == OutboundType.PROXY) {
                expandOutboundRef(
                    ref = r.wifiOutbound,
                    nodes = nodes,
                    groups = groups,
                    nodeHealth = wifiHealth,
                    activeGroupPrimary = wifiPrimary,
                    onGroupResolved = { gid, id -> activeGroupPrimary["WIFI:$gid"] = id },
                ).let { expanded ->
                    val binding = r.wifiOutbound.nodeIds.singleOrNull().orEmpty()
                    expanded.copy(binding = binding, autoGroup = binding in autoGroups)
                }
            } else {
                r.wifiOutbound
            }
            val expandedCell = if (r.cellularOutbound.type == OutboundType.PROXY) {
                expandOutboundRef(
                    ref = r.cellularOutbound,
                    nodes = nodes,
                    groups = groups,
                    nodeHealth = cellHealth,
                    activeGroupPrimary = cellPrimary,
                    onGroupResolved = { gid, id -> activeGroupPrimary["CELLULAR:$gid"] = id },
                ).let { expanded ->
                    val binding = r.cellularOutbound.nodeIds.singleOrNull().orEmpty()
                    expanded.copy(binding = binding, autoGroup = binding in autoGroups)
                }
            } else {
                r.cellularOutbound
            }
            val resolved = r.copy(wifiOutbound = expandedWifi, cellularOutbound = expandedCell)
            val previous = uidRules[uid]
            uidRules[uid] = if (previous != null && previous != resolved) {
                AppRoutingRule(policy = AppNetworkPolicy.BLOCK_ALL)
            } else resolved
        }
        val effectiveProxyDns = when {
            proxyDnsModeVal == ProxyDnsMode.CUSTOM ->
                parseCustomDnsServers(proxyCustomDnsVal)
            else -> proxyDnsModeVal.servers
        }
        val demand = proxyEnabled && uidRules.values.any { it.requiresProxy() }
        val candidates = if (demand) runtimeNodes(nodes, uidRules.values) else emptyList()
        val payload = NativeEngine.encodePoliciesEnvelope(
            probeEpoch = probeEpoch,
            lanBypass = lanBypass,
            resetFallbackOnRecovery = resetFallbackOnRecovery,
            proxyFeatureEnabled = demand,
            proxyIpv6Enabled = proxyIpv6Enabled,
            proxyDns = effectiveProxyDns,
            proxyNodes = candidates,
            uidRules = uidRules,
            probeUrl = probeUrl,
            fallbackWaitSec = probeMinutes * 60,
        )
        NativeEngine.nativeUpdatePolicies(payload)
        val bound = boundNodeLabels(candidates, uidRules.values, proxyIpv6Enabled)
        val summary = computeWidgetProxySummary(bound, _uiState.value.stats, demand)
        _uiState.update { it.copy(widgetProxySummary = summary, proxyDemand = demand, boundNodes = bound) }
        DualRouteWidgetUpdater.requestUpdate(applicationContext)
    }

    private fun computeWidgetProxySummary(
        nodes: List<BoundNodeLabel>,
        stats: EngineStatsUi,
        proxyEnabled: Boolean,
    ): WidgetProxySummary {
        if (!proxyEnabled) return WidgetProxySummary()
        val primaryNode = nodes.firstOrNull { it.restriction == null }
            ?: return if (nodes.isEmpty()) WidgetProxySummary("代理出站 · 无可用节点", "不可用")
            else if (nodes.all { it.restriction == "需要 IPv6" }) WidgetProxySummary("代理出站 · 需要 IPv6", "不可用")
            else WidgetProxySummary("代理出站 · 无兼容入口", "不可用")
        val health = stats.nodeHealth[primaryNode.healthKey]
        val badge = when {
            health == null -> "待测"
            health.status == "HEALTHY" && health.latencyMs > 0L -> "${health.latencyMs} ms"
            health.status == "HEALTHY" -> "正常"
            health.status == "RECOVERING" -> "恢复中"
            health.status == "DEGRADED" -> "波动"
            else -> "异常"
        }
        return WidgetProxySummary("候选 · ${primaryNode.name}", badge)
    }

    private fun startWidgetSyncLoop() {
        widgetSyncJob?.cancel()
        widgetSyncJob = scope.launch {
            var lastWifiBytes = -1L
            var lastCellBytes = -1L
            var lastProxySummary = WidgetProxySummary()
            val pm = getSystemService(PowerManager::class.java)
            while (isActive) {
                delay(20_000)
                if (stoppingOrStopped) break
                // Zero wakeups / zero IPC when screen is OFF or no widget is placed on home screen.
                if (pm != null && !pm.isInteractive) continue
                if (!DualRouteWidgetUpdater.hasAnyWidgets(applicationContext)) continue

                val stats = if (_uiVisible.value) _uiState.value.stats else NativeEngine.getStats()
                val finalSummary = if (activeTunState.inBlackhole) _uiState.value.widgetProxySummary
                    else computeWidgetProxySummary(_uiState.value.boundNodes, stats, _uiState.value.proxyDemand)

                if (stats.wifiBytes != lastWifiBytes || stats.cellularBytes != lastCellBytes || finalSummary != lastProxySummary) {
                    lastWifiBytes = stats.wifiBytes
                    lastCellBytes = stats.cellularBytes
                    lastProxySummary = finalSummary
                    _uiState.update { it.copy(stats = stats, widgetProxySummary = finalSummary) }
                    DualRouteWidgetUpdater.requestUpdate(applicationContext)
                }
            }
        }
    }

    private fun resolveUid(pkg: String): Int? = runCatching {
        packageManager.getApplicationInfo(pkg, 0).uid
    }.getOrNull()

    private fun startStatsLoop() {
        statsJob?.cancel()
        statsJob = scope.launch {
            while (isActive) {
                if (!_uiVisible.value) {
                    _uiVisible.first { it }
                }
                val stats = NativeEngine.getStats()
                if (stats != _uiState.value.stats) {
                    _uiState.update { it.copy(stats = stats) }
                }
                delay(1000)
            }
        }
    }

    private fun scheduleInitialConnectivityProbe() {
        initialProbeJob?.cancel()
        initialProbeJob = scope.launch {
            // Public IP metadata is display-only. Network readiness probes run independently.
            delay(2_000)
            _uiVisible.first { it }
            if (stoppingOrStopped) return@launch
            tracker?.probePublicExitIps()
        }
    }

    private suspend fun runCatalogProbe(snap: AppliedRuntimeSnapshot, groupId: String?, auto: GroupProbe? = null, nodeId: String? = null) {
        probeMutex.withLock {
            val valid = serviceMutex.withLock {
                !stoppingOrStopped && !activeTunState.inBlackhole && appliedSnapshot === snap && snap.probeEpoch != 0L &&
                    (auto != null || (!com.dualroute.app.data.ConfigLock.locked.value && !_uiState.value.pendingConfigRestart))
            }
            if (!valid) return
            val catalog = if (snap.proxyFeatureEnabled) snap.nodes else nodeStore.currentNodes()
            val group = if (groupId == null) null else auto?.group ?:
                (if (snap.proxyFeatureEnabled) snap.groups else nodeStore.currentGroups())
                    .firstOrNull { it.id == groupId } ?: return
            if (!snap.proxyFeatureEnabled && snap.catalogRevision != nodeStore.catalogRevision) return
            val targets = if (nodeId != null) catalog.filter { it.id == nodeId } else if (group == null) catalog else {
                val ids = resolveGroupNodeIds(group, catalog, maxAutoNodes = Int.MAX_VALUE).toHashSet()
                catalog.filter { it.id in ids }
            }
            if (targets.isEmpty()) return
            val paths = auto ?: snap.boundUrlGroups().firstOrNull { it.group.id == groupId }
            val payload = NativeEngine.encodePoliciesEnvelope(
                lanBypass = false, resetFallbackOnRecovery = false, proxyFeatureEnabled = true,
                proxyDns = emptyList(), uidRules = emptyMap(), proxyNodes = targets,
                manual = auto == null, probeEpoch = snap.probeEpoch, probeWifi = paths?.wifi == true, probeCellular = paths?.cellular == true,
                probeUrl = snap.probeUrl,
            )
            NativeEngine.nativeProbeCatalog(payload)
            serviceMutex.withLock {
                if (stoppingOrStopped || appliedSnapshot !== snap || activeTunState.inBlackhole) return
                val stats = NativeEngine.getStats()
                _uiState.update { it.copy(stats = stats) }
                if (auto != null && snap.boundUrlGroups().any { it.group.id == groupId }) pushUidRulesToNative(snap)
            }
        }
    }

    private fun startUrlTestLoop(snap: AppliedRuntimeSnapshot) {
        val groups = snap.automaticGroups()
        if (groups.isEmpty()) return
        urlTestJob = scope.launch {
            delay(2_000)
            val clock = GroupProbeClock(snap.probeMinutes * 60_000L)
            while (isActive) {
                val activity = NativeEngine.getStats().groupActivity
                for (task in groups) {
                    if (!isActive) return@launch
                    val due = clock.take(task, activity, android.os.SystemClock.elapsedRealtime()) ?: continue
                    runCatalogProbe(snap, due.group.id, due)
                }
                delay(30_000)
            }
        }
    }

    private fun closeTunAndEngine() {
        urlTestJob?.cancel()
        runCatching { NativeEngine.nativeUpdatePolicies("{}") }
        runCatching { NativeEngine.nativeStop() }
        runCatching { activeTunState.tun?.close() }
        activeTunState = ActiveTunState()
    }

    private fun stopAllLocked(stopSelfNow: Boolean, token: Long = activeStart) {
        if (stoppingOrStopped && !stopSelfNow) return
        stoppingOrStopped = true
        statsJob?.cancel()
        statsJob = null
        widgetSyncJob?.cancel()
        widgetSyncJob = null
        urlTestJob?.cancel()
        urlTestJob = null
        initialProbeJob?.cancel()
        initialProbeJob = null
        activeGroupPrimary.clear()
        lastWidgetPushKey = ""
        closeTunAndEngine()
        tracker?.stop()
        tracker = null
        commitAppliedSnapshot(AppliedRuntimeSnapshot())
        lastNativeNetKey = ""
        lastUnderlyingHandles = emptyList()
        _uiState.update { state ->
            state.copy(
                running = false,
                statusText = "已停止",
                managedAppCount = 0,
                failedPolicies = emptyMap(),
                appliedManagedPackages = emptySet(),
                isSystemLockdownEnabled = false,
                pendingAllowlistConfirmation = null,
                pendingConfigRestart = false,
                pendingConfigRestartReason = null,
                stats = EngineStatsUi(),
                widgetProxySummary = WidgetProxySummary(),
            )
        }
        DualRouteTileService.requestSync(applicationContext)
        DualRouteWidgetUpdater.requestUpdate(applicationContext)
        if (stopSelfNow) commands.finish(token) { lastId ->
            if (stopSelfResult(lastId)) stopForeground(STOP_FOREGROUND_REMOVE)
        } else stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onRevoke() {
        Log.w(TAG, "VPN revoked by system or another VPN app")
        _uiState.update { it.copy(lastError = "VPN 权限被撤销或已被其他 VPN 应用接管") }
        val token = commands.transition()
        enqueueTransition { stopAllLocked(stopSelfNow = true, token = token) }
    }

    override fun onDestroy() {
        destroyed = true
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            try {
                serviceMutex.withLock { stopAllLocked(stopSelfNow = false) }
            } finally {
                scope.cancel()
            }
        }
        super.onDestroy()
    }

    private fun startInForeground(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "双网路由服务状态", NotificationManager.IMPORTANCE_LOW)
        )
        val notif = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val openPi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stopPi = PendingIntent.getService(
            this, 1, Intent(this, DualRouteVpnService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_dualroute)
            .setContentTitle("双网路由 DualRoute")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPi)
            .addAction(0, "停止", stopPi)
            .build()
    }
}

internal fun failedPolicySummary(rules: Map<String, AppRoutingRule>, failed: Set<String>): Map<String, AppNetworkPolicy> =
    failed.mapNotNull { pkg -> rules[pkg]?.let { pkg to it.policy } }.toMap()
