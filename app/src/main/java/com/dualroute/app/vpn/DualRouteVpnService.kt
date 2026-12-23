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
import com.dualroute.app.ui.MainActivity
import com.dualroute.app.widget.DualRouteWidgetUpdater
import org.json.JSONArray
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.InetAddress
import java.net.InetSocketAddress

data class WidgetProxySummary(
    val label: String = "代理出站 · 未启用",
    val badge: String = "关闭",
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

data class ServiceUiState(
    val running: Boolean = false,
    val statusText: String = "未运行",
    val managedAppCount: Int = 0,
    val appliedManagedPackages: Set<String> = emptySet(),
    val isSystemLockdownEnabled: Boolean = false,
    val pendingAllowlistConfirmation: AllowlistConfirmationRequest? = null,
    val lastApplyFeedback: ConfigApplyFeedback? = null,
    val lastError: String? = null,
    val pendingConfigRestart: Boolean = false,
    val pendingConfigRestartReason: String? = null,
    val networks: DualNetworkSnapshot = DualNetworkSnapshot(),
    val stats: EngineStatsUi = EngineStatsUi(),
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
        fun expandSig(ref: OutboundRef): EffectiveSlotSignature {
            if (!snap.proxyFeatureEnabled || ref.type != OutboundType.PROXY) {
                return EffectiveSlotSignature(OutboundType.DIRECT, emptyList())
            }
            val expanded = expandOutboundRef(
                ref = ref,
                nodes = snap.nodes,
                groups = snap.groups,
                nodeHealth = nodeHealth,
                activeGroupPrimary = activeGroupPrimary,
            )
            val fps = expanded.nodeIds.map { id ->
                nodeMap[id]?.let(::nodeConnectionFingerprint) ?: "missing:$id"
            }
            return EffectiveSlotSignature(expanded.type, fps)
        }
        return EffectivePackageSignature(
            policy = rule.policy,
            fallbackOnProxyFailure = rule.fallbackOnProxyFailure,
            wifi = expandSig(rule.wifiOutbound),
            cellular = expandSig(rule.cellularOutbound),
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
        val proxyDnsChanged = oldSnap.proxyDnsMode != newSnap.proxyDnsMode ||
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
            val usesWifi = newRule.policy == AppNetworkPolicy.WIFI_ONLY ||
                newRule.policy == AppNetworkPolicy.WIFI_FIRST ||
                newRule.policy == AppNetworkPolicy.CELLULAR_FIRST
            val usesCell = newRule.policy == AppNetworkPolicy.CELLULAR_ONLY ||
                newRule.policy == AppNetworkPolicy.CELLULAR_FIRST ||
                newRule.policy == AppNetworkPolicy.WIFI_FIRST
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
        const val ACTION_START = "com.dualroute.app.START"
        const val ACTION_STOP = "com.dualroute.app.STOP"
        const val ACTION_RELOAD = "com.dualroute.app.RELOAD"
        const val ACTION_PROBE_EXIT_IP = "com.dualroute.app.PROBE_EXIT_IP"
        const val ACTION_PROBE_PROXIES = "com.dualroute.app.PROBE_PROXIES"
        const val ACTION_PROBE_GROUP = "com.dualroute.app.PROBE_GROUP"
        const val ACTION_REFRESH_LOCKDOWN = "com.dualroute.app.REFRESH_LOCKDOWN"
        const val EXTRA_GROUP_ID = "group_id"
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
                _uiState.value = _uiState.value.copy(pendingAllowlistConfirmation = null)
            }
        }

        fun start(context: Context) {
            BootDelayJobService.cancel(context)
            context.startForegroundService(
                Intent(context, DualRouteVpnService::class.java).setAction(ACTION_START)
            )
        }

        fun stop(context: Context) {
            BootDelayJobService.cancel(context)
            context.startService(
                Intent(context, DualRouteVpnService::class.java).setAction(ACTION_STOP)
            )
        }

        fun reload(context: Context) {
            if (_uiState.value.running) {
                context.startService(
                    Intent(context, DualRouteVpnService::class.java).setAction(ACTION_RELOAD)
                )
            }
        }

        fun markConfigPendingRestart(reason: String? = null) {
            val marked = applyPendingRestartMark(_uiState.value, reason)
            _uiState.value = marked.copy(pendingAllowlistConfirmation = null)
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
                _uiState.value = clearPendingRestartMark(_uiState.value)
                    .copy(pendingAllowlistConfirmation = null)
            }
        }

        fun probeExitIps(context: Context) {
            if (_uiState.value.running) {
                context.startService(
                    Intent(context, DualRouteVpnService::class.java).setAction(ACTION_PROBE_EXIT_IP)
                )
            }
        }

        fun probeProxies(context: Context) {
            if (_uiState.value.running) {
                context.startService(
                    Intent(context, DualRouteVpnService::class.java).setAction(ACTION_PROBE_PROXIES)
                )
            }
        }

        fun probeGroup(context: Context, groupId: String) {
            if (_uiState.value.running && groupId.isNotBlank()) {
                context.startService(
                    Intent(context, DualRouteVpnService::class.java)
                        .setAction(ACTION_PROBE_GROUP)
                        .putExtra(EXTRA_GROUP_ID, groupId)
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
    private val serviceMutex = Mutex()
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
    private var cachedProxyNodes: List<ProxyNodeConfig> = emptyList()
    private var lastWidgetPushKey: String = ""
    private val activeGroupPrimary = ConcurrentHashMap<String, String>()
    private var lastPeriodicProbeMs: Long = 0L
    private var lastObservedTrafficBytes: Long = 0L
    private var lastTrafficActiveMs: Long = 0L
    private var appliedSnapshot: AppliedRuntimeSnapshot = AppliedRuntimeSnapshot()
    private val proxyFeatureEnabled: Boolean get() = appliedSnapshot.proxyFeatureEnabled
    private var lastRules: Map<String, AppRoutingRule> = emptyMap()
    private var lastNativeNetKey: String = ""
    private var lastUnderlyingHandles: List<Long> = emptyList()
    @Volatile
    private var stoppingOrStopped: Boolean = false
    private var latestSnapshot: DualNetworkSnapshot = DualNetworkSnapshot()
    private var latestUnderlying: List<Network> = emptyList()

    private fun readLockdownEnabled(): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) isLockdownEnabled else false
    }.getOrDefault(false)

    private fun commitAppliedSnapshot(snap: AppliedRuntimeSnapshot) {
        appliedSnapshot = snap
        lastRules = snap.rules
        cachedProxyNodes = snap.nodes
    }

    private suspend fun buildPreparedSnapshot(): AppliedRuntimeSnapshot {
        val settings = policyStore.currentSettings()
        val managed = settings.rules.filterKeys { it != packageName }
            .filterValues { it.policy != AppNetworkPolicy.SYSTEM_DEFAULT }
        val nodes = if (settings.proxyFeatureEnabled) nodeStore.currentNodes() else emptyList()
        val groups = if (settings.proxyFeatureEnabled) nodeStore.currentGroups() else emptyList()
        return AppliedRuntimeSnapshot(
            rules = managed,
            managedPackages = managed.keys.toSet(),
            nodes = nodes,
            groups = groups,
            resetFallbackOnRecovery = settings.resetFallbackOnRecovery,
            lanBypassEnabled = settings.lanBypassEnabled,
            proxyFeatureEnabled = settings.proxyFeatureEnabled,
            wifiDnsMode = settings.wifiDnsMode,
            wifiCustomDns = settings.wifiCustomDns,
            cellularDnsMode = settings.cellularDnsMode,
            cellularCustomDns = settings.cellularCustomDns,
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

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                _uiState.value = _uiState.value.copy(statusText = "正在停止...")
                scope.launch {
                    serviceMutex.withLock { stopAllLocked(stopSelfNow = true) }
                }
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
                        applyPolicyReload(
                            userRestart = userRestart,
                            confirmedAllowlist = confirmedList,
                            confirmedLockdownEnabled = confirmedLockdown,
                        )
                    }
                }
                return START_STICKY
            }
            ACTION_REFRESH_LOCKDOWN -> {
                if (_uiState.value.running) {
                    _uiState.value = _uiState.value.copy(isSystemLockdownEnabled = readLockdownEnabled())
                }
                return START_STICKY
            }
            ACTION_PROBE_EXIT_IP -> {
                scope.launch { tracker?.probePublicExitIps() }
                return START_STICKY
            }
            ACTION_PROBE_PROXIES -> {
                scope.launch {
                    val hasAppliedProxy = serviceMutex.withLock {
                        !stoppingOrStopped && appliedSnapshot.proxyFeatureEnabled && appliedSnapshot.nodes.isNotEmpty()
                    }
                    if (!hasAppliedProxy) return@launch
                    runCatching { NativeEngine.nativeProbeProxies() }
                    // After probes finish settling, re-expand URL_TEST groups strictly within the APPLIED snapshot.
                    delay(4_500)
                    serviceMutex.withLock {
                        val snap = appliedSnapshot
                        if (!stoppingOrStopped && snap.proxyFeatureEnabled && snap.rules.isNotEmpty() &&
                            snap.groups.any { it.mode == ProxyGroupMode.URL_TEST }
                        ) {
                            pushUidRulesToNative(snap)
                        }
                    }
                }
                return START_STICKY
            }
            ACTION_PROBE_GROUP -> {
                val gid = intent.getStringExtra(EXTRA_GROUP_ID).orEmpty()
                if (gid.isNotBlank()) {
                    scope.launch {
                        val candIds = serviceMutex.withLock {
                            if (stoppingOrStopped) {
                                emptyList()
                            } else {
                                AppliedSnapshotHelper.resolveAppliedGroupProbeCandidates(
                                    applied = appliedSnapshot,
                                    groupId = gid,
                                    nodeHealth = _uiState.value.stats.nodeHealth,
                                )
                            }
                        }
                        if (candIds.isNotEmpty()) {
                            runCatching { NativeEngine.nativeProbeProxyIds(JSONArray(candIds).toString()) }
                            delay(3_500)
                            serviceMutex.withLock {
                                val snap = appliedSnapshot
                                if (!stoppingOrStopped && snap.proxyFeatureEnabled && snap.rules.isNotEmpty()) {
                                    pushUidRulesToNative(snap)
                                }
                            }
                        }
                    }
                }
                return START_STICKY
            }
            ACTION_REFRESH_WIFI_SSID -> {
                scope.launch { tracker?.refreshWifiSsid() }
                return START_STICKY
            }
            else -> {
                stoppingOrStopped = false
                startInForeground("正在启动双网分应用路由...")
                scope.launch {
                    serviceMutex.withLock { startRouting() }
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
            tracker?.start(needsCellular)
        } else {
            tracker?.updateCellularKeepAlive(needsCellular)
        }

        if (prepared.rules.isEmpty()) {
            closeTunAndEngine()
            commitAppliedSnapshot(prepared.copy(managedPackages = emptySet()))
            _uiState.value = _uiState.value.copy(
                running = true,
                statusText = "待机中 · 全部应用遵循系统默认，零拦截开销",
                managedAppCount = 0,
                appliedManagedPackages = emptySet(),
                isSystemLockdownEnabled = readLockdownEnabled(),
                lastError = null,
                pendingConfigRestart = false,
                pendingConfigRestartReason = null,
            )
            updateNotification("待机中 · 0 个受管应用")
            DualRouteTileService.requestSync(applicationContext)
            startStatsLoop()
            return
        }

        establishOrRebuildTun(prepared)
        DualRouteTileService.requestSync(applicationContext)
        startStatsLoop()
        startUrlTestLoop()
        scheduleInitialConnectivityProbe()
    }

    private suspend fun applyPolicyReload(
        userRestart: Boolean = false,
        confirmedAllowlist: Set<String>? = null,
        confirmedLockdownEnabled: Boolean? = null,
    ) {
        val prev = appliedSnapshot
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
            _uiState.value = _uiState.value.copy(
                isSystemLockdownEnabled = liveLockdown,
                appliedManagedPackages = currentTun.managedPackages,
                pendingAllowlistConfirmation = AllowlistConfirmationRequest(
                    requestId = confirmReqSeq.incrementAndGet(),
                    targetManagedPackages = gate.targetManagedPackages,
                    appliedManagedPackages = currentTun.managedPackages,
                ),
            )
            return
        }

        // Clear any superseded confirmation prompt once gate approves proceeding.
        if (_uiState.value.pendingAllowlistConfirmation != null) {
            _uiState.value = _uiState.value.copy(pendingAllowlistConfirmation = null)
        }

        // Case 1: User removed all managed apps -> enter zero-overhead standby cleanly.
        if (prepared.rules.isEmpty()) {
            closeTunAndEngine()
            commitAppliedSnapshot(prepared.copy(managedPackages = emptySet()))
            tracker?.updateCellularKeepAlive(false)
            _uiState.value = _uiState.value.copy(
                running = true,
                statusText = "待机中 · 全部应用遵循系统默认，零拦截开销",
                managedAppCount = 0,
                appliedManagedPackages = emptySet(),
                isSystemLockdownEnabled = liveLockdown,
                pendingAllowlistConfirmation = null,
                lastApplyFeedback = if (userRestart) {
                    ConfigApplyFeedback(applyFeedbackSeq.incrementAndGet(), true, "已应用配置：当前 0 个受管应用，进入零拦截待机")
                } else {
                    _uiState.value.lastApplyFeedback
                },
                lastError = vaultWarning,
                pendingConfigRestart = false,
                pendingConfigRestartReason = null,
            )
            updateNotification("待机中 · 0 个受管应用")
            DualRouteTileService.requestSync(applicationContext)
            DualRouteWidgetUpdater.requestUpdate(applicationContext)
            return
        }

        // Case 2: Allowlist UNCHANGED -> apply atomically inside the existing TUN (0ms gap, no establish()).
        if (gate is AllowlistGateDecision.ApplyInPlace) {
            val dnsChanged = prev.wifiDnsMode != prepared.wifiDnsMode ||
                prev.wifiCustomDns != prepared.wifiCustomDns ||
                prev.cellularDnsMode != prepared.cellularDnsMode ||
                prev.cellularCustomDns != prepared.cellularCustomDns

            val affectedPkgs = AppliedSnapshotHelper.computeAffectedPackagesForReset(
                oldSnap = prev,
                newSnap = prepared,
                nodeHealth = _uiState.value.stats.nodeHealth,
                activeGroupPrimary = activeGroupPrimary,
            )

            val needsCellular = prepared.rules.values.any { it.policy.needsCellularKeepAlive }
            tracker?.updateCellularKeepAlive(needsCellular)
            if (dnsChanged || userRestart) {
                pushNetworksToNative(latestSnapshot, cfg = prepared, force = userRestart || dnsChanged)
            }
            pushUidRulesToNative(prepared)
            commitAppliedSnapshot(prepared.copy(managedPackages = currentTun.managedPackages))

            for (pkg in affectedPkgs) {
                resolveUid(pkg)?.let { NativeEngine.nativeResetConnectionsForUid(it) }
            }

            _uiState.value = _uiState.value.copy(
                managedAppCount = currentTun.managedPackages.size,
                appliedManagedPackages = currentTun.managedPackages,
                isSystemLockdownEnabled = liveLockdown,
                pendingAllowlistConfirmation = null,
                statusText = "运行中 · 已托管 ${currentTun.managedPackages.size} 个应用，其余应用绕过 VPN",
                lastApplyFeedback = if (userRestart) {
                    ConfigApplyFeedback(applyFeedbackSeq.incrementAndGet(), true, "已在现有 VPN 内热应用最新配置")
                } else {
                    _uiState.value.lastApplyFeedback
                },
                lastError = vaultWarning,
                pendingConfigRestart = false,
                pendingConfigRestartReason = null,
            )
            updateNotification("运行中 · ${currentTun.managedPackages.size} 个受管应用")
            DualRouteTileService.requestSync(applicationContext)
            DualRouteWidgetUpdater.requestUpdate(applicationContext)
            return
        }

        // Case 3: Allowlist CHANGED -> strictly transactional handover!
        // DO NOT touch Native rules, Native DNS, appliedSnapshot, or existing connections until establish() succeeds.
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
        val tryExclude = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        val attempts = if (tryExclude) listOf(true, false) else listOf(false)

        val outcome = TunHandoverCoordinator.execute(
            requestedPackages = requestedPkgs,
            existingTun = oldPfd,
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
                // Only reached AFTER establish() succeeded: commit new DNS + rules into Go engine.
                pushNetworksToNative(latestSnapshot, cfg = prepared, force = true)
                pushUidRulesToNative(prepared)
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
                commitAppliedSnapshot(prepared.copy(managedPackages = activeTunState.managedPackages))
                val needsCellular = prepared.rules.values.any { it.policy.needsCellularKeepAlive }
                tracker?.updateCellularKeepAlive(needsCellular)
                val actualCount = activeTunState.managedPackages.size
                val partialErr = if (outcome.failedPackages.isNotEmpty()) {
                    "部分受管应用添加失败 (${outcome.failedPackages.size}): ${outcome.failedPackages.joinToString(", ")}"
                } else {
                    extraWarning
                }
                val status = if (outcome.failedPackages.isNotEmpty()) {
                    "运行中 · 实际托管 $actualCount 个应用（${outcome.failedPackages.size} 个未添加）"
                } else {
                    "运行中 · 已托管 $actualCount 个应用，其余应用绕过 VPN"
                }
                _uiState.value = _uiState.value.copy(
                    running = true,
                    statusText = status,
                    managedAppCount = actualCount,
                    appliedManagedPackages = activeTunState.managedPackages,
                    isSystemLockdownEnabled = readLockdownEnabled(),
                    pendingAllowlistConfirmation = null,
                    lastApplyFeedback = if (emitUserFeedback) {
                        val msg = if (outcome.failedPackages.isNotEmpty()) {
                            "已重建 VPN（实际接管 $actualCount 个，${outcome.failedPackages.size} 个添加失败）"
                        } else {
                            "已重建 VPN 并应用最新受管名单（$actualCount 个应用）"
                        }
                        ConfigApplyFeedback(applyFeedbackSeq.incrementAndGet(), true, msg)
                    } else {
                        _uiState.value.lastApplyFeedback
                    },
                    lastError = partialErr,
                    pendingConfigRestart = false,
                    pendingConfigRestartReason = null,
                )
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
                _uiState.value = _uiState.value.copy(
                    running = true,
                    statusText = preservedStatus,
                    managedAppCount = count,
                    appliedManagedPackages = activeTunState.managedPackages,
                    isSystemLockdownEnabled = readLockdownEnabled(),
                    pendingAllowlistConfirmation = null,
                    lastApplyFeedback = if (emitUserFeedback) {
                        ConfigApplyFeedback(
                            applyFeedbackSeq.incrementAndGet(),
                            false,
                            "重建 VPN 失败，已保留原配置与接管：${outcome.errorMessage}",
                        )
                    } else {
                        _uiState.value.lastApplyFeedback
                    },
                    lastError = "重建 VPN 失败，已完整保留原规则与原接管：${outcome.errorMessage}",
                    pendingConfigRestart = true,
                    pendingConfigRestartReason = "新配置未生效，点击重试",
                )
                updateNotification(if (activeTunState.inBlackhole) "引擎异常 · 已保持隔离防泄漏 ($count 应用)" else "运行中 · 保留原接管 ($count 应用)")
                DualRouteWidgetUpdater.requestUpdate(applicationContext)
            }
            is TunHandoverOutcome.FailClosedBlackhole -> {
                // Android ALREADY handed over routes to newTun (B), but native engine failed to start.
                // activeTunState now holds (newTun, B, inBlackhole=true) as the single source of truth,
                // so any subsequent request (e.g. B -> A) compares against B and enforces confirmation & protection.
                val count = activeTunState.managedPackages.size
                _uiState.value = _uiState.value.copy(
                    running = true,
                    statusText = "引擎异常 · 已保持黑洞隔离 ($count 应用)",
                    managedAppCount = count,
                    appliedManagedPackages = activeTunState.managedPackages,
                    isSystemLockdownEnabled = readLockdownEnabled(),
                    pendingAllowlistConfirmation = null,
                    lastApplyFeedback = if (emitUserFeedback) {
                        ConfigApplyFeedback(
                            applyFeedbackSeq.incrementAndGet(),
                            false,
                            "原生引擎启动失败 (code=${outcome.nativeErrorCode})，已保持黑洞隔离，请重试",
                        )
                    } else {
                        _uiState.value.lastApplyFeedback
                    },
                    lastError = "Go 原生引擎启动失败 (code=${outcome.nativeErrorCode})，已保持 TUN 隔离防止流量泄漏，请重试或停止服务",
                    pendingConfigRestart = true,
                    pendingConfigRestartReason = "引擎启动失败，点击重试",
                )
                updateNotification("引擎异常 · 已保持隔离防泄漏 ($count 应用)")
                DualRouteWidgetUpdater.requestUpdate(applicationContext)
            }
            is TunHandoverOutcome.InitialFailed -> {
                _uiState.value = _uiState.value.copy(
                    running = false,
                    statusText = "启动失败",
                    appliedManagedPackages = emptySet(),
                    lastError = outcome.errorMessage,
                )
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

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }
        if (latestUnderlying.isNotEmpty()) {
            builder.setUnderlyingNetworks(latestUnderlying.toTypedArray())
        }

        if (excludeMulticast && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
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
        _uiState.value = _uiState.value.copy(networks = snap)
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
                parseCustomDnsServers(cfg.wifiCustomDns).ifEmpty { w.dnsServers }
            cfg.wifiDnsMode.servers.isNotEmpty() -> cfg.wifiDnsMode.servers
            else -> w.dnsServers
        }
        val effectiveCellDns = when {
            cfg.cellularDnsMode == CellularDnsMode.CUSTOM ->
                parseCustomDnsServers(cfg.cellularCustomDns).ifEmpty { c.dnsServers }
            cfg.cellularDnsMode.servers.isNotEmpty() -> cfg.cellularDnsMode.servers
            else -> c.dnsServers
        }
        val wHandle = if (w.isReady) w.handle else 0L
        val cHandle = if (c.isReady) c.handle else 0L
        val oHandle = if (o.isReady) o.handle else 0L
        val netKey = buildString {
            append(wHandle).append('|').append(w.hasV4).append('|').append(w.hasV6).append('|')
            append(effectiveWifiDns.joinToString(",")).append('#')
            append(cHandle).append('|').append(c.hasV4).append('|').append(c.hasV6).append('|')
            append(effectiveCellDns.joinToString(",")).append('#')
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
            wifiDnsJson = NativeEngine.encodeDnsList(effectiveWifiDns),
            cellHandle = cHandle,
            cellV4 = c.hasV4,
            cellV6 = c.hasV6,
            cellDnsJson = NativeEngine.encodeDnsList(effectiveCellDns),
            otherHandle = oHandle,
            otherV4 = o.hasV4,
            otherV6 = o.hasV6,
        )
    }

    private fun handlePreferredNetworkStabilized(recoveredKind: String, readyHandle: Long) {
        if (!appliedSnapshot.resetFallbackOnRecovery) return
        if (recoveredKind != "WIFI" && recoveredKind != "CELLULAR") return
        Log.i(TAG, "$recoveredKind stabilized (handle=$readyHandle); resetting only fallback connections")
        NativeEngine.nativeResetFallbackForKind(recoveredKind)
    }

    private fun pushUidRulesToNative(cfg: AppliedRuntimeSnapshot) {
        pushUidRulesToNative(
            rules = cfg.rules,
            nodes = cfg.nodes,
            groups = cfg.groups,
            lanBypass = cfg.lanBypassEnabled,
            proxyEnabled = cfg.proxyFeatureEnabled,
            proxyDnsModeVal = cfg.proxyDnsMode,
            proxyCustomDnsVal = cfg.proxyCustomDns,
        )
    }

    private fun pushUidRulesToNative(
        rules: Map<String, AppRoutingRule>,
        nodes: List<ProxyNodeConfig>,
        groups: List<ProxyGroupConfig>,
        lanBypass: Boolean = appliedSnapshot.lanBypassEnabled,
        proxyEnabled: Boolean = appliedSnapshot.proxyFeatureEnabled,
        proxyDnsModeVal: ProxyDnsMode = appliedSnapshot.proxyDnsMode,
        proxyCustomDnsVal: String = appliedSnapshot.proxyCustomDns,
    ) {
        val currentHealth = _uiState.value.stats.nodeHealth
        val uidRules = HashMap<Int, AppRoutingRule>()
        val referencedGroupIds = HashSet<String>()
        fun collectGroupRefs(ids: List<String>) {
            for (entry in ids) {
                if (entry.startsWith(PROXY_GROUP_REF_PREFIX)) {
                    referencedGroupIds.add(entry.removePrefix(PROXY_GROUP_REF_PREFIX))
                }
            }
        }
        val onGroupResolved: (String, String) -> Unit = { gid, primaryId ->
            activeGroupPrimary[gid] = primaryId
        }
        for ((pkg, r) in rules) {
            val uid = resolveUid(pkg) ?: continue
            val expandedWifi = if (r.wifiOutbound.type == OutboundType.PROXY) {
                collectGroupRefs(r.wifiOutbound.nodeIds)
                expandOutboundRef(
                    ref = r.wifiOutbound,
                    nodes = nodes,
                    groups = groups,
                    nodeHealth = currentHealth,
                    activeGroupPrimary = activeGroupPrimary,
                    onGroupResolved = onGroupResolved,
                )
            } else {
                r.wifiOutbound
            }
            val expandedCell = if (r.cellularOutbound.type == OutboundType.PROXY) {
                collectGroupRefs(r.cellularOutbound.nodeIds)
                expandOutboundRef(
                    ref = r.cellularOutbound,
                    nodes = nodes,
                    groups = groups,
                    nodeHealth = currentHealth,
                    activeGroupPrimary = activeGroupPrimary,
                    onGroupResolved = onGroupResolved,
                )
            } else {
                r.cellularOutbound
            }
            uidRules[uid] = r.copy(wifiOutbound = expandedWifi, cellularOutbound = expandedCell)
        }
        val activeProbeUrl = groups
            .firstOrNull { it.mode == ProxyGroupMode.URL_TEST && it.id in referencedGroupIds && it.urlTestUrl.isNotBlank() }
            ?.urlTestUrl
            ?: groups.firstOrNull { it.mode == ProxyGroupMode.URL_TEST && it.urlTestUrl.isNotBlank() }?.urlTestUrl
            ?: DEFAULT_URL_TEST_URL
        val effectiveProxyDns = when {
            proxyDnsModeVal == ProxyDnsMode.CUSTOM ->
                parseCustomDnsServers(proxyCustomDnsVal).ifEmpty { ProxyDnsMode.CLOUDFLARE.servers }
            else -> proxyDnsModeVal.servers
        }
        val payload = NativeEngine.encodePoliciesEnvelope(
            lanBypass = lanBypass,
            proxyFeatureEnabled = proxyEnabled,
            proxyDns = effectiveProxyDns,
            proxyNodes = nodes,
            uidRules = uidRules,
            probeUrl = activeProbeUrl,
        )
        NativeEngine.nativeUpdatePolicies(payload)
        cachedProxyNodes = nodes
        val summary = computeWidgetProxySummary(nodes, uidRules, _uiState.value.stats, proxyEnabled)
        if (summary != _uiState.value.widgetProxySummary) {
            _uiState.value = _uiState.value.copy(widgetProxySummary = summary)
            DualRouteWidgetUpdater.requestUpdate(applicationContext)
        }
    }

    private fun computeWidgetProxySummary(
        nodes: List<ProxyNodeConfig>,
        uidRules: Map<Int, AppRoutingRule>,
        stats: EngineStatsUi,
        proxyEnabled: Boolean = appliedSnapshot.proxyFeatureEnabled,
    ): WidgetProxySummary {
        if (!proxyEnabled) {
            return WidgetProxySummary("代理出站 · 未启用", "关闭")
        }
        val primaryNodeId = uidRules.values.firstNotNullOfOrNull { r ->
            when {
                r.wifiOutbound.type == OutboundType.PROXY && r.wifiOutbound.nodeIds.isNotEmpty() -> r.wifiOutbound.nodeIds.first()
                r.cellularOutbound.type == OutboundType.PROXY && r.cellularOutbound.nodeIds.isNotEmpty() -> r.cellularOutbound.nodeIds.first()
                else -> null
            }
        }
        val primaryNode = (primaryNodeId?.let { id -> nodes.firstOrNull { it.id == id } }
            ?: nodes.firstOrNull { !it.isInfoPlaceholder })
            ?: return WidgetProxySummary("代理出站 · 暂无节点", "待添加")
        val health = stats.nodeHealth["WIFI:node:${primaryNode.id}"]
            ?: stats.nodeHealth["CELLULAR:node:${primaryNode.id}"]
        val badge = when {
            health == null -> "待测"
            health.status == "HEALTHY" && health.latencyMs > 0L -> "${health.latencyMs} ms"
            health.status == "HEALTHY" -> "正常"
            health.status == "RECOVERING" -> "恢复中"
            health.status == "DEGRADED" -> "波动"
            else -> "异常"
        }
        return WidgetProxySummary("代理 · ${primaryNode.name}", badge)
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
                val proxyEnabledNow = appliedSnapshot.proxyFeatureEnabled
                val summary = if (proxyEnabledNow) {
                    computeWidgetProxySummary(cachedProxyNodes, emptyMap(), stats, true)
                } else {
                    WidgetProxySummary("代理出站 · 未启用", "关闭")
                }
                val finalSummary = if (proxyEnabledNow && _uiState.value.widgetProxySummary.label.startsWith("代理 · ")) {
                    // Refresh badge latency for the currently bound primary node
                    val currentLabel = _uiState.value.widgetProxySummary.label
                    val matched = cachedProxyNodes.firstOrNull { "代理 · ${it.name}" == currentLabel }
                    if (matched != null) {
                        val h = stats.nodeHealth["WIFI:node:${matched.id}"] ?: stats.nodeHealth["CELLULAR:node:${matched.id}"]
                        val b = when {
                            h == null -> "待测"
                            h.status == "HEALTHY" && h.latencyMs > 0L -> "${h.latencyMs} ms"
                            h.status == "HEALTHY" -> "正常"
                            h.status == "RECOVERING" -> "恢复中"
                            h.status == "DEGRADED" -> "波动"
                            else -> "异常"
                        }
                        WidgetProxySummary(currentLabel, b)
                    } else summary
                } else summary

                if (stats.wifiBytes != lastWifiBytes || stats.cellularBytes != lastCellBytes || finalSummary != lastProxySummary) {
                    lastWifiBytes = stats.wifiBytes
                    lastCellBytes = stats.cellularBytes
                    lastProxySummary = finalSummary
                    _uiState.value = _uiState.value.copy(stats = stats, widgetProxySummary = finalSummary)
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
                    _uiState.value = _uiState.value.copy(stats = stats)
                }
                delay(1000)
            }
        }
    }

    private fun scheduleInitialConnectivityProbe() {
        initialProbeJob?.cancel()
        initialProbeJob = scope.launch {
            delay(2_000)
            if (stoppingOrStopped) return@launch
            tracker?.probePublicExitIps()
            val shouldProbe = serviceMutex.withLock {
                !stoppingOrStopped && appliedSnapshot.proxyFeatureEnabled && appliedSnapshot.nodes.isNotEmpty()
            }
            if (shouldProbe) {
                runCatching { NativeEngine.nativeProbeProxies() }
                delay(4_500)
                serviceMutex.withLock {
                    val snap = appliedSnapshot
                    if (!stoppingOrStopped && snap.proxyFeatureEnabled && snap.rules.isNotEmpty() &&
                        snap.groups.any { it.mode == ProxyGroupMode.URL_TEST }
                    ) {
                        pushUidRulesToNative(snap)
                    }
                }
            }
        }
    }

    private fun startUrlTestLoop() {
        urlTestJob?.cancel()
        lastPeriodicProbeMs = System.currentTimeMillis()
        lastTrafficActiveMs = System.currentTimeMillis()
        urlTestJob = scope.launch {
            while (isActive) {
                delay(30_000)
                val snap = serviceMutex.withLock { appliedSnapshot }
                if (stoppingOrStopped || !snap.proxyFeatureEnabled || snap.rules.isEmpty()) continue
                val curStats = _uiState.value.stats
                val totalBytes = curStats.wifiBytes + curStats.cellularBytes
                val now = System.currentTimeMillis()
                if (totalBytes != lastObservedTrafficBytes || curStats.activeTcp > 0 || curStats.activeUdp > 0) {
                    lastObservedTrafficBytes = totalBytes
                    lastTrafficActiveMs = now
                }
                val minIntervalSec = snap.groups
                    .filter { it.mode == ProxyGroupMode.URL_TEST && it.intervalSec > 0 }
                    .minOfOrNull { it.intervalSec }
                    ?: continue
                // Idle-aware battery saver (sing-box idle_timeout style): skip periodic probe if idle > 5 min.
                if (now - lastTrafficActiveMs > 300_000L) continue
                if (now - lastPeriodicProbeMs < minIntervalSec * 1000L) continue
                lastPeriodicProbeMs = now
                runCatching { NativeEngine.nativeProbeProxies() }
                delay(4_500)
                serviceMutex.withLock {
                    val curSnap = appliedSnapshot
                    if (!stoppingOrStopped && curSnap.proxyFeatureEnabled && curSnap.rules.isNotEmpty() &&
                        curSnap.groups.any { it.mode == ProxyGroupMode.URL_TEST }
                    ) {
                        pushUidRulesToNative(curSnap)
                    }
                }
            }
        }
    }

    private fun closeTunAndEngine() {
        runCatching { NativeEngine.nativeStop() }
        runCatching { activeTunState.tun?.close() }
        activeTunState = ActiveTunState()
    }

    private fun stopAllLocked(stopSelfNow: Boolean) {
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
        cachedProxyNodes = emptyList()
        lastWidgetPushKey = ""
        closeTunAndEngine()
        // Scrub any proxy node credentials held in native engine RAM.
        runCatching { NativeEngine.nativeUpdatePolicies("{}") }
        tracker?.stop()
        tracker = null
        commitAppliedSnapshot(AppliedRuntimeSnapshot())
        lastNativeNetKey = ""
        lastUnderlyingHandles = emptyList()
        _uiState.value = _uiState.value.copy(
            running = false,
            statusText = "已停止",
            managedAppCount = 0,
            appliedManagedPackages = emptySet(),
            isSystemLockdownEnabled = false,
            pendingAllowlistConfirmation = null,
            pendingConfigRestart = false,
            pendingConfigRestartReason = null,
            stats = EngineStatsUi(),
            widgetProxySummary = WidgetProxySummary(),
        )
        DualRouteTileService.requestSync(applicationContext)
        DualRouteWidgetUpdater.requestUpdate(applicationContext)
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (stopSelfNow) {
            stopSelf()
        }
    }

    override fun onRevoke() {
        Log.w(TAG, "VPN revoked by system or another VPN app")
        _uiState.value = _uiState.value.copy(lastError = "VPN 权限被撤销或已被其他 VPN 应用接管")
        scope.launch {
            serviceMutex.withLock { stopAllLocked(stopSelfNow = true) }
        }
    }

    override fun onDestroy() {
        if (!stoppingOrStopped) {
            stopAllLocked(stopSelfNow = false)
        }
        scope.cancel()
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
