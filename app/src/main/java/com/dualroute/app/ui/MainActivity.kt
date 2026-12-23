package com.dualroute.app.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.dualroute.app.BuildConfig
import com.dualroute.app.data.AppSettings
import com.dualroute.app.data.PolicyStore
import com.dualroute.app.data.ProxyNodeStore
import com.dualroute.app.data.ProxyUriParser
import com.dualroute.app.model.AppNetworkPolicy
import com.dualroute.app.model.AppRoutingRule
import com.dualroute.app.model.CellularDnsMode
import com.dualroute.app.model.DualNetworkSnapshot
import com.dualroute.app.model.InstalledAppItem
import com.dualroute.app.model.OutboundRef
import com.dualroute.app.model.OutboundType
import com.dualroute.app.model.PhysicalNetworkInfo
import com.dualroute.app.model.ProxyDnsMode
import com.dualroute.app.model.ProxyGroupConfig
import com.dualroute.app.model.ProxyHealthUi
import com.dualroute.app.model.ProxyNodeConfig
import com.dualroute.app.model.UidTrafficStatsUi
import com.dualroute.app.model.WifiDnsMode
import com.dualroute.app.model.expandOutboundNodeIds
import com.dualroute.app.model.parseCustomDnsServers
import com.dualroute.app.ui.components.AppIconMemoryCache
import com.dualroute.app.ui.components.InstalledAppIcon
import com.dualroute.app.ui.theme.DualRouteTheme
import com.dualroute.app.ui.theme.policyVisualFor
import com.dualroute.app.vpn.DualRouteVpnService
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private lateinit var policyStore: PolicyStore
    private lateinit var nodeStore: ProxyNodeStore

    private val vpnConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            DualRouteVpnService.start(this)
        }
    }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    private val locationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted.values.any { it }) {
            DualRouteVpnService.refreshWifiSsid(this)
        }
    }

    private var pendingQrCallback: ((String) -> Unit)? = null

    private val qrScanLauncher = registerForActivityResult(ScanContract()) { result ->
        val contents = result.contents
        if (!contents.isNullOrBlank()) {
            pendingQrCallback?.invoke(contents)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        policyStore = PolicyStore(applicationContext)
        nodeStore = ProxyNodeStore(applicationContext)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContent {
            DualRouteTheme {
                DualRouteApp(
                    policyStore = policyStore,
                    nodeStore = nodeStore,
                    onToggleService = { start ->
                        if (start) {
                            val consent = VpnService.prepare(this)
                            if (consent != null) {
                                vpnConsentLauncher.launch(consent)
                            } else {
                                DualRouteVpnService.start(this)
                            }
                        } else {
                            DualRouteVpnService.stop(this)
                        }
                    },
                    onConfigChanged = { reason -> DualRouteVpnService.markConfigPendingRestart(reason) },
                    onRequestApplyConfig = { confirmedPkgs, confirmedLockdown ->
                        DualRouteVpnService.restartToApplyConfig(
                            context = this,
                            confirmedAllowlist = confirmedPkgs,
                            confirmedLockdownEnabled = confirmedLockdown,
                        )
                    },
                    onDismissAllowlistConfirm = { DualRouteVpnService.dismissAllowlistConfirmation() },
                    onRequestLocationPerm = {
                        locationPermLauncher.launch(
                            arrayOf(
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION,
                            )
                        )
                    },
                    onLaunchQrScanner = { callback ->
                        pendingQrCallback = callback
                        val opts = ScanOptions().apply {
                            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                            setPrompt("请对准节点分享二维码（vless / hy2 / ss / trojan / vmess）")
                            setBeepEnabled(false)
                            setOrientationLocked(false)
                        }
                        qrScanLauncher.launch(opts)
                    },
                    loadRawInstalledApps = { includeSystemLabels, managedPackages ->
                        withContext(Dispatchers.IO) { queryRawApps(includeSystemLabels, managedPackages) }
                    },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        DualRouteVpnService.setUiVisible(true)
        DualRouteVpnService.refreshLockdownState(this)
    }

    override fun onStop() {
        DualRouteVpnService.setUiVisible(false)
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            AppIconMemoryCache.clear()
        }
    }

    private fun queryRawApps(
        includeSystemLabels: Boolean,
        managedPackages: Set<String>,
    ): List<RawInstalledApp> {
        val pm = packageManager
        val launchablePkgs = pm.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0,
        ).map { it.activityInfo.packageName }.toSet()

        return pm.getInstalledApplications(0)
            .asSequence()
            .filter { it.packageName != packageName }
            .map { app ->
                val isSys = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                val isLaunchable = app.packageName in launchablePkgs
                // Avoid opening AssetManager2 on hundreds of hidden system/overlay APKs during cold start;
                // only resolve localized labels for visible/managed apps or when showSystemApps is enabled.
                val shouldResolveLabel = includeSystemLabels || !isSys || isLaunchable || app.packageName in managedPackages
                val label = if (shouldResolveLabel) {
                    pm.getApplicationLabel(app)?.toString() ?: app.packageName
                } else {
                    app.packageName
                }
                RawInstalledApp(
                    packageName = app.packageName,
                    label = label,
                    labelLower = label.lowercase(),
                    uid = app.uid,
                    isSystem = isSys,
                    isLaunchable = isLaunchable,
                )
            }
            .toList()
    }
}

private data class RawInstalledApp(
    val packageName: String,
    val label: String,
    val labelLower: String,
    val uid: Int,
    val isSystem: Boolean,
    val isLaunchable: Boolean,
)

private enum class AppFilterMode(val labelZh: String) {
    ALL("全部"),
    MANAGED("已配置"),
    CELLULAR_ONLY("仅数据"),
    WIFI_ONLY("仅 Wi-Fi"),
    PRIORITY("优先切换"),
    BLOCK("禁止"),
}

private data class RestartBannerState(
    val running: Boolean = false,
    val pending: Boolean = false,
    val reason: String? = null,
    val appliedManagedPackages: Set<String> = emptySet(),
    val isSystemLockdownEnabled: Boolean = false,
    val pendingAllowlistConfirmation: com.dualroute.app.vpn.AllowlistConfirmationRequest? = null,
    val lastApplyFeedback: com.dualroute.app.vpn.ConfigApplyFeedback? = null,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DualRouteApp(
    policyStore: PolicyStore,
    nodeStore: ProxyNodeStore,
    onToggleService: (Boolean) -> Unit,
    onConfigChanged: (String) -> Unit,
    onRequestApplyConfig: (confirmedPackages: Set<String>?, confirmedLockdown: Boolean?) -> Unit,
    onDismissAllowlistConfirm: () -> Unit,
    onRequestLocationPerm: () -> Unit,
    onLaunchQrScanner: ((String) -> Unit) -> Unit,
    loadRawInstalledApps: suspend (includeSystemLabels: Boolean, managedPackages: Set<String>) -> List<RawInstalledApp>,
) {
    val context = LocalContext.current
    val settings by policyStore.settingsFlow.collectAsState(initial = AppSettings())
    val proxyNodes by nodeStore.nodesFlow.collectAsState()
    val proxyGroups by nodeStore.groupsFlow.collectAsState()
    val subscriptions by nodeStore.subscriptionsFlow.collectAsState()
    val storeHealth by nodeStore.storeHealthFlow.collectAsState()
    val restartBanner by remember {
        DualRouteVpnService.uiState
            .map {
                RestartBannerState(
                    running = it.running,
                    pending = it.pendingConfigRestart,
                    reason = it.pendingConfigRestartReason,
                    appliedManagedPackages = it.appliedManagedPackages,
                    isSystemLockdownEnabled = it.isSystemLockdownEnabled,
                    pendingAllowlistConfirmation = it.pendingAllowlistConfirmation,
                    lastApplyFeedback = it.lastApplyFeedback,
                )
            }
            .distinctUntilChanged()
    }.collectAsState(initial = RestartBannerState())
    val pendingManagedPackages = remember(settings.rules, context.packageName) {
        settings.rules.filterKeys { it != context.packageName }
            .filterValues { it.policy != AppNetworkPolicy.SYSTEM_DEFAULT }
            .keys
    }
    val allowlistChanged = restartBanner.running && pendingManagedPackages != restartBanner.appliedManagedPackages
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    // Wait for authoritative service feedback before showing apply result to the user.
    var lastShownFeedbackId by remember { mutableStateOf(restartBanner.lastApplyFeedback?.id ?: 0L) }
    LaunchedEffect(restartBanner.lastApplyFeedback?.id) {
        val fb = restartBanner.lastApplyFeedback ?: return@LaunchedEffect
        if (fb.id > lastShownFeedbackId) {
            lastShownFeedbackId = fb.id
            snackbarHostState.showSnackbar(fb.message)
        }
    }

    LaunchedEffect(storeHealth.status, storeHealth.message) {
        if (storeHealth.isLocked) {
            val actionText = if (storeHealth.status == com.dualroute.app.data.EncryptedStoreStatus.BACKUP_READ_ONLY) {
                "重试修复"
            } else {
                "重试解锁"
            }
            val res = snackbarHostState.showSnackbar(
                message = storeHealth.message ?: "加密节点仓库暂不可用，已保护原有密文并阻止覆盖",
                actionLabel = actionText,
                duration = androidx.compose.material3.SnackbarDuration.Long,
            )
            if (res == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                val retryRes = nodeStore.retryUnlock()
                if (retryRes.isSuccess) {
                    // Vault recovery ONLY restores encrypted data and preserves any existing pending
                    // allowlist/config changes without bypassing allowlist confirmation or rebuilding TUN.
                    if (restartBanner.running) {
                        onConfigChanged("加密仓库已恢复，请确认应用配置")
                        snackbarHostState.showSnackbar("加密仓库已恢复（原受管名单保持不变，请点击下方应用生效）")
                    } else {
                        snackbarHostState.showSnackbar("加密仓库已恢复")
                    }
                } else {
                    snackbarHostState.showSnackbar(retryRes.exceptionOrNull()?.message ?: "重试失败，原有密文与备份已保留")
                }
            }
        }
    }

    var selectedTab by remember { mutableIntStateOf(0) }
    var rawApps by remember { mutableStateOf<List<RawInstalledApp>>(emptyList()) }
    var refreshingSubId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        nodeStore.currentNodes()
        nodeStore.currentGroups()
        nodeStore.currentSubscriptions()
    }

    LaunchedEffect(settings.showSystemApps) {
        rawApps = loadRawInstalledApps(settings.showSystemApps, settings.rules.keys)
    }

    val apps = remember(rawApps, settings.showSystemApps, settings.rules) {
        rawApps.asSequence()
            .filter { app ->
                settings.showSystemApps || !app.isSystem || app.isLaunchable || app.packageName in settings.rules
            }
            .map { app ->
                val rule = settings.rules[app.packageName] ?: AppRoutingRule()
                InstalledAppItem(
                    packageName = app.packageName,
                    label = app.label,
                    uid = app.uid,
                    isSystem = app.isSystem,
                    policy = rule.policy,
                    rule = rule,
                )
            }
            .sortedWith(
                compareBy<InstalledAppItem> { it.policy == AppNetworkPolicy.SYSTEM_DEFAULT }
                    .thenBy { it.label.lowercase() }
            )
            .toList()
    }

    val uidToLabel = remember(rawApps) {
        rawApps.associate { it.uid to it.label }
    }

    Scaffold(
        snackbarHost = {
            SnackbarHost(snackbarHostState) { data ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    tonalElevation = 4.dp,
                    shadowElevation = 3.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = data.visuals.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                        val actionLabel = data.visuals.actionLabel
                        if (actionLabel != null) {
                            Spacer(Modifier.width(8.dp))
                            Button(
                                onClick = { data.performAction() },
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            ) {
                                Text(actionLabel)
                            }
                        }
                    }
                }
            }
        },
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = when (selectedTab) {
                                0 -> "双网路由"
                                1 -> "分应用策略"
                                2 -> "代理节点"
                                3 -> "实时路由日志"
                                else -> "设置"
                            },
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (selectedTab == 0) {
                            Spacer(Modifier.width(8.dp))
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                            ) {
                                Text(
                                    text = "v${BuildConfig.VERSION_NAME}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
        bottomBar = {
            Column(modifier = Modifier.fillMaxWidth()) {
                AnimatedVisibility(
                    visible = restartBanner.running && restartBanner.pending,
                    enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                    exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
                ) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (allowlistChanged) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        },
                        tonalElevation = 4.dp,
                        shadowElevation = 3.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        val contentTint = if (allowlistChanged) {
                            MaterialTheme.colorScheme.onTertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f).padding(end = 10.dp),
                            ) {
                                Icon(
                                    imageVector = if (allowlistChanged) Icons.Rounded.WarningAmber else Icons.Rounded.RestartAlt,
                                    contentDescription = null,
                                    tint = contentTint,
                                )
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = if (allowlistChanged) "受管名单已变化，需重建 VPN" else "规则/配置已修改，热应用生效",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = contentTint,
                                    )
                                    val reasonText = restartBanner.reason
                                    val detailText = when {
                                        allowlistChanged && !restartBanner.isSystemLockdownEnabled ->
                                            "未开系统阻断，切换瞬间受管应用可能短暂走默认网络"
                                        !reasonText.isNullOrBlank() -> reasonText
                                        else -> "点击右侧在现有 VPN 内直接应用"
                                    }
                                    Text(
                                        text = detailText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = contentTint.copy(alpha = 0.85f),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Button(
                                onClick = {
                                    // Always go through the service-authoritative allowlist & live-lockdown gate.
                                    onRequestApplyConfig(null, null)
                                },
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            ) {
                                Text(if (allowlistChanged) "重建应用" else "应用")
                            }
                        }
                    }
                }
                NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = {
                        Icon(
                            imageVector = if (selectedTab == 0) Icons.Rounded.Dashboard else Icons.Outlined.Dashboard,
                            contentDescription = "状态",
                        )
                    },
                    label = { Text("状态") },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = {
                        BadgedBox(
                            badge = {
                                if (settings.policies.isNotEmpty()) {
                                    Badge { Text("${settings.policies.size}") }
                                }
                            }
                        ) {
                            Icon(
                                imageVector = if (selectedTab == 1) Icons.Rounded.Apps else Icons.Outlined.Apps,
                                contentDescription = "应用",
                            )
                        }
                    },
                    label = { Text("应用") },
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = {
                        BadgedBox(
                            badge = {
                                if (settings.proxyFeatureEnabled && proxyNodes.isNotEmpty()) {
                                    Badge { Text("${proxyNodes.size}") }
                                }
                            }
                        ) {
                            Icon(
                                imageVector = if (selectedTab == 2) Icons.Rounded.Hub else Icons.Outlined.Hub,
                                contentDescription = "节点",
                            )
                        }
                    },
                    label = { Text("节点") },
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = {
                        Icon(
                            imageVector = if (selectedTab == 3) Icons.AutoMirrored.Rounded.ReceiptLong else Icons.AutoMirrored.Outlined.ReceiptLong,
                            contentDescription = "日志",
                        )
                    },
                    label = { Text("日志") },
                )
                NavigationBarItem(
                    selected = selectedTab == 4,
                    onClick = { selectedTab = 4 },
                    icon = {
                        Icon(
                            imageVector = if (selectedTab == 4) Icons.Rounded.Tune else Icons.Outlined.Tune,
                            contentDescription = "设置",
                        )
                    },
                    label = { Text("设置") },
                )
            }
            }
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when (selectedTab) {
                0 -> HomeScreen(
                    settings = settings,
                    proxyNodes = proxyNodes,
                    proxyGroups = proxyGroups,
                    onToggle = onToggleService,
                    onRequestLocationPerm = onRequestLocationPerm,
                    onGoApps = { selectedTab = 1 },
                    onGoNodes = { selectedTab = 2 },
                )
                1 -> AppsScreen(
                    apps = apps,
                    proxyFeatureEnabled = settings.proxyFeatureEnabled,
                    proxyNodes = proxyNodes,
                    proxyGroups = proxyGroups,
                    showSystemApps = settings.showSystemApps,
                    onRefreshApps = {
                        scope.launch {
                            rawApps = loadRawInstalledApps(settings.showSystemApps, settings.rules.keys)
                            snackbarHostState.showSnackbar("已刷新应用列表 (${apps.size})")
                        }
                    },
                    onSaveRule = { pkg, rule ->
                        scope.launch {
                            policyStore.setRule(pkg, rule)
                            onConfigChanged("应用分流策略已更新")
                        }
                    },
                    onBatchUpdatePolicy = { pkgs, policy ->
                        scope.launch {
                            policyStore.setPoliciesBatch(pkgs, policy)
                            onConfigChanged("已批量更新 ${pkgs.size} 个应用策略")
                            snackbarHostState.showSnackbar("已批量将 ${pkgs.size} 个应用设为「${policy.labelZh}」")
                        }
                    },
                )
                2 -> NodesScreen(
                    proxyFeatureEnabled = settings.proxyFeatureEnabled,
                    nodes = proxyNodes,
                    groups = proxyGroups,
                    subscriptions = subscriptions,
                    refreshingSubId = refreshingSubId,
                    onToggleProxyFeature = { enabled ->
                        scope.launch {
                            policyStore.setProxyFeatureEnabled(enabled)
                            onConfigChanged(if (enabled) "已启用代理出站功能" else "已关闭代理出站功能")
                            snackbarHostState.showSnackbar(
                                if (enabled) "已启用代理出站功能（可添加节点并绑定应用）"
                                else "已关闭代理出站功能（恢复纯基础策略，零代理开销）"
                            )
                        }
                    },
                    onSaveNode = { node ->
                        scope.launch {
                            runCatching { nodeStore.saveNode(node) }.onSuccess {
                                onConfigChanged("代理节点「${node.name}」已更新")
                                snackbarHostState.showSnackbar("已加密保存节点：${node.name}")
                            }.onFailure { err ->
                                snackbarHostState.showSnackbar("保存被阻止：${err.message}")
                            }
                        }
                    },
                    onDeleteNode = { id ->
                        scope.launch {
                            runCatching {
                                nodeStore.deleteNode(id)
                                nodeStore.pruneNodeIdsFromGroups(setOf(id))
                            }.onSuccess {
                                policyStore.removeNodeReferences(id)
                                onConfigChanged("代理节点已删除")
                                snackbarHostState.showSnackbar("已删除节点（原代理绑定保持失败关闭，不静默直连）")
                            }.onFailure { err ->
                                snackbarHostState.showSnackbar("删除被阻止：${err.message}")
                            }
                        }
                    },
                    onSaveGroup = { grp ->
                        scope.launch {
                            runCatching { nodeStore.saveGroup(grp) }.onSuccess {
                                onConfigChanged("策略组「${grp.name}」已更新")
                                snackbarHostState.showSnackbar("已保存策略组：${grp.name}")
                            }.onFailure { err ->
                                snackbarHostState.showSnackbar("保存被阻止：${err.message}")
                            }
                        }
                    },
                    onDeleteGroup = { gid ->
                        scope.launch {
                            runCatching { nodeStore.deleteGroup(gid) }.onSuccess {
                                policyStore.removeNodeReferences("group:$gid")
                                onConfigChanged("策略组已删除")
                                snackbarHostState.showSnackbar("已删除策略组")
                            }.onFailure { err ->
                                snackbarHostState.showSnackbar("删除被阻止：${err.message}")
                            }
                        }
                    },
                    onImportRawLinks = { raw ->
                        scope.launch {
                            val res = ProxyUriParser.parseBatch(raw)
                            if (res.nodes.isNotEmpty()) {
                                runCatching { nodeStore.addNodesBatch(res.nodes) }.onSuccess {
                                    onConfigChanged("已导入 ${res.nodes.size} 个代理节点")
                                    val extra = if (res.warnings.isNotEmpty()) "（${res.warnings.joinToString("；")}）" else ""
                                    snackbarHostState.showSnackbar("已加密导入 ${res.nodes.size} 个节点$extra")
                                }.onFailure { err ->
                                    snackbarHostState.showSnackbar("导入被阻止：${err.message}")
                                }
                            } else {
                                val msg = res.warnings.firstOrNull() ?: "未识别到支持的节点链接"
                                snackbarHostState.showSnackbar("导入失败：$msg")
                            }
                        }
                    },
                    onScanQr = {
                        onLaunchQrScanner { scanned ->
                            scope.launch {
                                val res = ProxyUriParser.parseBatch(scanned)
                                if (res.nodes.isNotEmpty()) {
                                    runCatching { nodeStore.addNodesBatch(res.nodes) }.onSuccess {
                                        onConfigChanged("已扫码导入 ${res.nodes.size} 个节点")
                                        snackbarHostState.showSnackbar("扫码导入 ${res.nodes.size} 个节点：${res.nodes.first().name}")
                                    }.onFailure { err ->
                                        snackbarHostState.showSnackbar("扫码导入被阻止：${err.message}")
                                    }
                                } else {
                                    val msg = res.warnings.firstOrNull() ?: "二维码不是支持的代理节点链接"
                                    snackbarHostState.showSnackbar("扫码失败：$msg")
                                }
                            }
                        }
                    },
                    onSaveSubscription = { sub ->
                        scope.launch {
                            runCatching { nodeStore.saveSubscription(sub) }.onFailure { err ->
                                snackbarHostState.showSnackbar("保存订阅被阻止：${err.message}")
                            }
                        }
                    },
                    onRefreshSubscription = { sub ->
                        scope.launch {
                            refreshingSubId = sub.id
                            try {
                                val fetched = ProxyUriParser.fetchSubscription(sub.url, sub.userAgent)
                                fetched.onSuccess { subResult ->
                                    val res = ProxyUriParser.parseBatch(subResult.body, sub.id, sub.name)
                                    if (res.nodes.isNotEmpty()) {
                                        val updatedSub = sub.copy(
                                            uploadBytes = subResult.uploadBytes,
                                            downloadBytes = subResult.downloadBytes,
                                            totalBytes = subResult.totalBytes,
                                            expireEpochSec = subResult.expireEpochSec,
                                        )
                                        runCatching {
                                            val removedIds = nodeStore.replaceSubscriptionNodes(updatedSub, res.nodes)
                                            nodeStore.pruneNodeIdsFromGroups(removedIds.toSet())
                                            removedIds
                                        }.onSuccess { removedIds ->
                                            for (rid in removedIds) {
                                                policyStore.removeNodeReferences(rid)
                                            }
                                            onConfigChanged("订阅「${sub.name}」已刷新")
                                            val warn = if (res.warnings.isNotEmpty()) "，${res.warnings.joinToString("；")}" else ""
                                            snackbarHostState.showSnackbar("订阅「${sub.name}」已更新：${res.nodes.size} 个节点$warn")
                                        }.onFailure { err ->
                                            snackbarHostState.showSnackbar("刷新写入被阻止：${err.message}")
                                        }
                                    } else {
                                        snackbarHostState.showSnackbar("订阅「${sub.name}」未解析出有效节点")
                                    }
                                }.onFailure { err ->
                                    snackbarHostState.showSnackbar("拉取订阅失败：${err.message}")
                                }
                            } finally {
                                refreshingSubId = null
                            }
                        }
                    },
                    onDeleteSubscription = { subId ->
                        scope.launch {
                            runCatching {
                                val removedIds = nodeStore.deleteSubscription(subId)
                                nodeStore.pruneNodeIdsFromGroups(removedIds.toSet())
                                removedIds
                            }.onSuccess { removedIds ->
                                for (rid in removedIds) {
                                    policyStore.removeNodeReferences(rid)
                                }
                                onConfigChanged("订阅及其节点已删除")
                                snackbarHostState.showSnackbar("已删除订阅及其 ${removedIds.size} 个节点")
                            }.onFailure { err ->
                                snackbarHostState.showSnackbar("删除被阻止：${err.message}")
                            }
                        }
                    },
                    onProbeGroup = { grp ->
                        DualRouteVpnService.probeGroup(context, grp.id)
                        scope.launch { snackbarHostState.showSnackbar("已触发策略组「${grp.name}」专属测速") }
                    },
                    onProbeAll = {
                        DualRouteVpnService.probeProxies(context)
                        scope.launch { snackbarHostState.showSnackbar("已触发代理节点健康探测") }
                    },
                )
                3 -> LogsScreen(uidToLabel = uidToLabel)
                4 -> SettingsScreen(
                    settings = settings,
                    onToggleResetFallback = { enabled ->
                        scope.launch {
                            policyStore.setResetFallbackOnRecovery(enabled)
                            onConfigChanged("网络恢复重连设置已更新")
                        }
                    },
                    onToggleAutoStart = { enabled ->
                        scope.launch {
                            policyStore.setAutoStartOnBoot(enabled)
                            if (!enabled) {
                                com.dualroute.app.vpn.BootDelayJobService.cancel(context)
                            }
                            snackbarHostState.showSnackbar(
                                if (enabled) "已开启开机自动恢复（解锁后延迟 ${settings.autoStartDelaySec} 秒拉起，需已授予 VPN 权限与系统自启）"
                                else "已关闭开机自动恢复"
                            )
                        }
                    },
                    onSelectAutoStartDelay = { delaySec ->
                        scope.launch {
                            policyStore.setAutoStartDelaySec(delaySec)
                            snackbarHostState.showSnackbar("开机解锁后延迟启动已设为 $delaySec 秒")
                        }
                    },
                    onToggleLanBypass = { enabled ->
                        scope.launch {
                            policyStore.setLanBypassEnabled(enabled)
                            onConfigChanged("局域网直连绕过设置已更新")
                        }
                    },
                    onSelectWifiDns = { mode, customRaw ->
                        scope.launch {
                            policyStore.setWifiDns(mode, customRaw)
                            onConfigChanged("Wi-Fi 直连 DNS 已修改")
                            snackbarHostState.showSnackbar("Wi-Fi 直连 DNS 已保存：${formatWifiDnsLabel(mode, customRaw)}")
                        }
                    },
                    onSelectProxyDns = { mode, customRaw ->
                        scope.launch {
                            policyStore.setProxyDns(mode, customRaw)
                            onConfigChanged("代理远程 DNS 已修改")
                            snackbarHostState.showSnackbar("代理远程 DNS 已保存：${formatProxyDnsLabel(mode, customRaw)}")
                        }
                    },
                    onSelectCellularDns = { mode, customRaw ->
                        scope.launch {
                            policyStore.setCellularDns(mode, customRaw)
                            onConfigChanged("漫游 / 移动数据 DNS 已修改")
                            snackbarHostState.showSnackbar("移动数据 DNS 已保存：${formatCellularDnsLabel(mode, customRaw)}")
                        }
                    },
                    onToggleSystemApps = { enabled ->
                        scope.launch { policyStore.setShowSystemApps(enabled) }
                    },
                    onExportBackup = { ctx, includeSubs ->
                        scope.launch {
                            val json = policyStore.exportBackupJson(
                                groups = nodeStore.currentGroups(),
                                subscriptions = nodeStore.currentSubscriptions(),
                                includeSubscriptions = includeSubs,
                            )
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("DualRoute Backup", json))
                            val extra = if (includeSubs) "（含 ${subscriptions.size} 个订阅与 ${proxyGroups.size} 个策略组）" else "（脱敏，含 ${proxyGroups.size} 个策略组，不含订阅令牌）"
                            snackbarHostState.showSnackbar("已复制 ${settings.policies.size} 条规则备份 JSON 到剪贴板$extra")
                        }
                    },
                    onImportBackup = { raw ->
                        scope.launch {
                            val res = policyStore.importBackupJson(raw)
                            res.onSuccess { summary ->
                                for (g in summary.groups) {
                                    nodeStore.saveGroup(g)
                                }
                                for (s in summary.subscriptions) {
                                    nodeStore.saveSubscription(s)
                                }
                                onConfigChanged("已导入规则备份")
                                val parts = buildList {
                                    add("${summary.ruleCount} 条规则")
                                    if (summary.groupCount > 0) add("${summary.groupCount} 个策略组")
                                    if (summary.subscriptionCount > 0) add("${summary.subscriptionCount} 个订阅（请到节点页刷新拉取）")
                                }
                                snackbarHostState.showSnackbar("成功导入 ${parts.joinToString("、")}")
                            }.onFailure { err ->
                                snackbarHostState.showSnackbar("导入失败：${err.message}")
                            }
                        }
                    },
                    onResetAll = {
                        scope.launch {
                            policyStore.resetAllPolicies()
                            onConfigChanged("全部应用规则已重置")
                            snackbarHostState.showSnackbar("已重置全部应用为系统默认")
                        }
                    },
                )
            }
        }
    }

    val confirmReq = restartBanner.pendingAllowlistConfirmation
    if (confirmReq != null) {
        AlertDialog(
            onDismissRequest = onDismissAllowlistConfirm,
            icon = { Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("确认替换系统 VPN 白名单？") },
            text = {
                Text(
                    "受管应用名单将从 ${confirmReq.appliedManagedPackages.size} 个变更为 ${confirmReq.targetManagedPackages.size} 个，Android 需要重新建立 VPN 接口。\n\n" +
                        "当前系统未开启「阻止不使用 VPN 的连接」：在重建切换瞬间（由 Android 系统控制），仍应受管的应用（例如禁止联网、仅移动数据）也可能短暂使用系统默认网络。\n\n" +
                        "提示：若仅修改已受管应用的策略、代理节点或 DNS，不会重建 VPN，可在现有 TUN 内零空窗应用。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDismissAllowlistConfirm()
                        onRequestApplyConfig(confirmReq.targetManagedPackages, false)
                    },
                ) {
                    Text("确认重启")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissAllowlistConfirm) {
                    Text("取消")
                }
            },
        )
    }
}

private data class HomeHeaderAndNetSlice(
    val running: Boolean = false,
    val statusText: String = "未运行",
    val lastError: String? = null,
    val networks: DualNetworkSnapshot = DualNetworkSnapshot(),
    val nodeHealth: Map<String, ProxyHealthUi> = emptyMap(),
)

private data class HomeMetricsSlice(
    val activeTcp: Long = 0L,
    val activeUdp: Long = 0L,
    val wifiBytes: Long = 0L,
    val cellularBytes: Long = 0L,
    val dnsWifiCount: Long = 0L,
    val dnsCellCount: Long = 0L,
    val blockedFlows: Long = 0L,
    val uidUnresolved: Long = 0L,
)

@Composable
private fun HomeScreen(
    settings: AppSettings,
    proxyNodes: List<ProxyNodeConfig>,
    proxyGroups: List<ProxyGroupConfig>,
    onToggle: (Boolean) -> Unit,
    onRequestLocationPerm: () -> Unit,
    onGoApps: () -> Unit,
    onGoNodes: () -> Unit,
) {
    val context = LocalContext.current
    val hasLocPerm = remember {
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }
    val state by remember {
        DualRouteVpnService.uiState
            .map {
                HomeHeaderAndNetSlice(
                    running = it.running,
                    statusText = it.statusText,
                    lastError = it.lastError,
                    networks = it.networks,
                    nodeHealth = it.stats.nodeHealth,
                )
            }
            .distinctUntilChanged()
    }.collectAsState(initial = HomeHeaderAndNetSlice())
    LazyColumn(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        // Hero Service Control Card
        item {
            ElevatedCard(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.elevatedCardColors(
                    containerColor = if (state.running) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(20.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (state.running) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
                                    ),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Shield,
                                    contentDescription = null,
                                    tint = if (state.running) MaterialTheme.colorScheme.onPrimary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = if (state.running) "双网路由运行中" else "双网路由未启动",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    text = if (state.running) state.statusText else "点击下方按钮启用分应用网络分流",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    state.lastError?.let { err ->
                        Spacer(Modifier.height(10.dp))
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(10.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.WarningAmber,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    err,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { onToggle(!state.running) },
                            shape = RoundedCornerShape(14.dp),
                            colors = if (state.running) ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ) else ButtonDefaults.buttonColors(),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (state.running) "停止服务" else "启动路由服务")
                        }
                        FilledTonalButton(
                            onClick = onGoApps,
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text("规则 (${settings.policies.size})")
                        }
                    }
                }
            }
        }

        // Private DNS strict-mode warning banner
        if (state.networks.privateDnsMode == "hostname") {
            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        modifier = Modifier.padding(14.dp),
                    ) {
                        Icon(
                            Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(
                                "检测到系统私人 DNS 处于指定主机模式",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Text(
                                "系统级 DoT 可能绕过分应用 DNS 分流导致跨网解析或污染，建议在系统设置中改为「关闭」或「自动」。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }
            }
        }

        // 3 Status Cards Header + Unified One-Tap Connectivity/Exit Probe
        item {
            val isProbing = state.networks.wifi.probingPublicIp || state.networks.cellular.probingPublicIp
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
            ) {
                Text(
                    "链路与代理状态",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(
                    onClick = {
                        DualRouteVpnService.probeExitIps(context)
                        if (settings.proxyFeatureEnabled) {
                            DualRouteVpnService.probeProxies(context)
                        }
                    },
                    enabled = state.running && !isProbing,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (isProbing) "探测中..." else "一键测连通", style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        // Card 1: Wi-Fi 状态（含可选 Wi-Fi 名称、网卡、实际 V4/V6、信号强度）
        item {
            val wifiInfo = state.networks.wifi
            val wifiTitle = if (wifiInfo.wifiSsid.isNotBlank()) "Wi-Fi · ${wifiInfo.wifiSsid}" else "Wi-Fi"
            PhysicalNetCard(
                title = wifiTitle,
                icon = Icons.Rounded.Wifi,
                info = wifiInfo,
                extraTag = null,
                showSsidAction = wifiInfo.handle != 0L && wifiInfo.wifiSsid.isBlank() && !hasLocPerm,
                onRequestSsid = onRequestLocationPerm,
                overrideDnsLabel = if (settings.wifiDnsMode != WifiDnsMode.ROUTER_AUTO) {
                    formatWifiDnsLabel(settings.wifiDnsMode, settings.wifiCustomDns)
                } else null,
            )
        }
        // Card 2: SIM / 移动数据状态（含运营商 · 国家代码、网卡、实际 V4/V6、信号强度）
        item {
            val cellInfo = state.networks.cellular
            val carrier = cellInfo.carrierBadgeZh()
            val cellTitle = if (carrier.isNotEmpty()) "移动数据 · $carrier" else "SIM / 移动数据"
            PhysicalNetCard(
                title = cellTitle,
                icon = Icons.Rounded.SignalCellularAlt,
                info = cellInfo,
                isCellular = true,
                extraTag = if (state.networks.cellularRequested) "双网保活" else null,
                showSsidAction = false,
                onRequestSsid = {},
                overrideDnsLabel = if (settings.cellularDnsMode != CellularDnsMode.CARRIER_AUTO) {
                    formatCellularDnsLabel(settings.cellularDnsMode, settings.cellularCustomDns)
                } else null,
            )
        }
        // Card 3: 代理出站状态（实际 V4/V6 连通、延迟、代理出口 IP）
        item {
            val rawBoundRefs = remember(settings.rules) {
                buildList {
                    for (r in settings.rules.values) {
                        if (r.wifiOutbound.type == OutboundType.PROXY) addAll(r.wifiOutbound.nodeIds)
                        if (r.cellularOutbound.type == OutboundType.PROXY) addAll(r.cellularOutbound.nodeIds)
                    }
                }.distinct()
            }
            val expandedBoundIds = remember(rawBoundRefs, proxyNodes, proxyGroups, state.nodeHealth) {
                expandOutboundNodeIds(rawBoundRefs, proxyNodes, proxyGroups, state.nodeHealth)
            }
            ProxyStatusCard(
                proxyEnabled = settings.proxyFeatureEnabled,
                nodes = proxyNodes,
                groups = proxyGroups,
                boundNodeIds = expandedBoundIds,
                nodeHealth = state.nodeHealth,
                serviceRunning = state.running,
                proxyDnsLabel = formatProxyDnsLabel(settings.proxyDnsMode, settings.proxyCustomDns),
                onProbeProxies = { DualRouteVpnService.probeProxies(context) },
                onClick = onGoNodes,
            )
        }

        // Real-time Go gVisor Engine Metrics (isolated recomposition scope)
        item(key = "home_metrics_card") {
            HomeMetricsCard(privateDnsMode = state.networks.privateDnsMode)
        }
    }
}

@Composable
private fun HomeMetricsCard(privateDnsMode: String) {
    val metrics by remember {
        DualRouteVpnService.uiState
            .map { s ->
                val st = s.stats
                HomeMetricsSlice(
                    activeTcp = st.activeTcp,
                    activeUdp = st.activeUdp,
                    wifiBytes = st.wifiBytes,
                    cellularBytes = st.cellularBytes,
                    dnsWifiCount = st.dnsWifiCount,
                    dnsCellCount = st.dnsCellCount,
                    blockedFlows = st.blockedFlows,
                    uidUnresolved = st.uidUnresolved,
                )
            }
            .distinctUntilChanged()
    }.collectAsState(initial = HomeMetricsSlice())

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "实时流量与引擎指标",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "TCP ${metrics.activeTcp} · UDP ${metrics.activeUdp}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                MetricTile(
                    title = "Wi-Fi 通道",
                    value = formatBytes(metrics.wifiBytes),
                    sub = "DNS ${metrics.dnsWifiCount} 次",
                    icon = Icons.Rounded.Wifi,
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    title = "移动数据通道",
                    value = formatBytes(metrics.cellularBytes),
                    sub = "DNS ${metrics.dnsCellCount} 次",
                    icon = Icons.Rounded.SignalCellularAlt,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "已阻断连接：${metrics.blockedFlows}（UID 拦截 ${metrics.uidUnresolved}）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "私人DNS: $privateDnsMode",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun MetricTile(
    title: String,
    value: String,
    sub: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier,
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp))
                Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(6.dp))
            Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PhysicalNetCard(
    title: String,
    icon: ImageVector,
    info: PhysicalNetworkInfo,
    isCellular: Boolean = false,
    extraTag: String? = null,
    showSsidAction: Boolean = false,
    onRequestSsid: () -> Unit = {},
    overrideDnsLabel: String? = null,
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (info.isReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (info.isReady) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                ) {
                    Text(
                        text = info.state.labelZh,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (info.isReady) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }

            if (info.handle != 0L) {
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (info.isRoaming) {
                        AccentTag("漫游中", MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
                    }
                    val sigText = formatSignalBadge(info.signalDbm, info.signalLevel, isCellular)
                    if (sigText != null) {
                        SmallTag(sigText)
                    }
                    SmallTag(info.interfaceName.ifEmpty { "-" })
                    if (info.effectiveHasV4) {
                        val v4Lbl = if (info.v4Reachable == true) "IPv4 ✓" else "IPv4"
                        AccentTag(v4Lbl, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                    if (info.effectiveHasV6) {
                        val v6Lbl = if (info.v6Reachable == true) "IPv6 ✓" else "IPv6"
                        AccentTag(v6Lbl, MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
                    }
                    if (extraTag != null) SmallTag(extraTag)
                    if (info.validatedByProbe) SmallTag("204探针")
                    if (showSsidAction) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onRequestSsid),
                        ) {
                            Text(
                                text = "显示 Wi-Fi 名",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }

                val localIp = listOf(info.localIpv4, info.localIpv6.takeIf { it.isNotBlank() }?.let { shortIpv6(it) })
                    .filterNotNull()
                    .filter { it.isNotBlank() }
                    .joinToString(" / ")
                val publicPart = when {
                    info.probingPublicIp -> "公网 探测中..."
                    info.publicIp.isNotBlank() -> buildString {
                        append("公网 ").append(info.publicIp)
                        if (info.publicRegion.isNotBlank()) append(" (${info.publicRegion})")
                    }
                    else -> ""
                }
                if (publicPart.isNotEmpty() && info.localIpv6.isNotBlank()) {
                    Text(
                        text = publicPart,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = if (info.publicIp != "探测失败" && !info.probingPublicIp) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "本机 ${localIp.ifEmpty { "获取中" }}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    val ipSummary = buildString {
                        append("本机 ").append(localIp.ifEmpty { "获取中" })
                        if (publicPart.isNotEmpty()) append(" · ").append(publicPart)
                    }
                    Text(
                        text = ipSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (info.publicIp.isNotBlank() && info.publicIp != "探测失败") MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                val dnsText = overrideDnsLabel ?: info.dnsServers.take(2).joinToString(", ").ifEmpty { "自动回退" }
                Text(
                    text = "DNS：$dnsText",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun AccentTag(text: String, container: Color, content: Color) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = container,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = content,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun ProxyStatusCard(
    proxyEnabled: Boolean,
    nodes: List<ProxyNodeConfig>,
    groups: List<ProxyGroupConfig>,
    boundNodeIds: List<String>,
    nodeHealth: Map<String, ProxyHealthUi>,
    serviceRunning: Boolean,
    proxyDnsLabel: String,
    onProbeProxies: () -> Unit,
    onClick: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(
                        imageVector = Icons.Rounded.Hub,
                        contentDescription = null,
                        tint = if (proxyEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    val hdr = buildString {
                        append("代理出站")
                        if (proxyEnabled) {
                            append(" · ${nodes.size} 节点")
                            if (groups.isNotEmpty()) append(" · ${groups.size} 组")
                        }
                    }
                    Text(
                        hdr,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (proxyEnabled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                ) {
                    Text(
                        text = if (proxyEnabled) "已启用" else "未启用",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (proxyEnabled) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }

            if (proxyEnabled && nodes.isNotEmpty()) {
                val nodeById = remember(nodes) { nodes.associateBy { it.id } }
                val primaryNode = remember(nodes, boundNodeIds) {
                    boundNodeIds.firstNotNullOfOrNull { nodeById[it] }
                        ?: nodes.firstOrNull { !it.isInfoPlaceholder }
                        ?: nodes.first()
                }
                val h = nodeHealth["WIFI:node:${primaryNode.id}"] ?: nodeHealth["CELLULAR:node:${primaryNode.id}"]

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                ) {
                    SmallTag("主 ${primaryNode.name}")
                    if (h != null) {
                        val isBad = h.status == "UNHEALTHY"
                        AccentTag(
                            text = healthLabel(h),
                            container = if (isBad) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer,
                            content = if (isBad) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        if (h.exitChecked) {
                            if (h.hasV4) AccentTag("IPv4 ✓", MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
                            if (h.hasV6) AccentTag("IPv6 ✓", MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
                        }
                    } else {
                        SmallTag("待测连通")
                    }
                }

                if (h != null && h.exitChecked) {
                    val exitIpStr = buildString {
                        val ip = h.exitIpv4.ifBlank { h.exitIpv6 }
                        append("出口 IP：").append(ip)
                        if (h.exitLoc.isNotBlank()) append(" (${h.exitLoc})")
                        if (h.exitIpv4.isNotBlank() && h.exitIpv6.isNotBlank()) {
                            append(" · V6 ").append(shortIpv6(h.exitIpv6))
                        }
                    }
                    Text(
                        text = exitIpStr,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else if (!proxyEnabled) {
                Text(
                    "默认关闭 · 零代理开销，点击可管理节点与策略组",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "远程 DNS：$proxyDnsLabel",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (proxyEnabled && serviceRunning && nodes.isNotEmpty()) {
                    Text(
                        text = "测出口/节点",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onProbeProxies)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

private fun formatSignalBadge(dbm: Int?, level: Int?, isCellular: Boolean): String? {
    if (dbm != null) {
        val grade = if (isCellular) {
            when {
                dbm >= -85 -> "优"
                dbm >= -100 -> "良"
                dbm >= -112 -> "一般"
                else -> "弱"
            }
        } else {
            when {
                dbm >= -65 -> "优"
                dbm >= -78 -> "良"
                dbm >= -92 -> "一般"
                else -> "弱"
            }
        }
        return "信号 $dbm dBm ($grade)"
    }
    if (level != null && level in 0..4) {
        val grade = when (level) {
            4 -> "优"
            3 -> "良"
            2 -> "一般"
            else -> "弱"
        }
        return "信号 $level/4格 ($grade)"
    }
    return null
}

private fun shortIpv6(ip: String): String =
    if (ip.length <= 20) ip else ip.take(12) + "…" + ip.takeLast(6)

@Composable
private fun SmallTag(text: String) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppsScreen(
    apps: List<InstalledAppItem>,
    proxyFeatureEnabled: Boolean,
    proxyNodes: List<ProxyNodeConfig>,
    proxyGroups: List<ProxyGroupConfig>,
    showSystemApps: Boolean,
    onRefreshApps: () -> Unit,
    onSaveRule: (String, AppRoutingRule) -> Unit,
    onBatchUpdatePolicy: (Set<String>, AppNetworkPolicy) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var filterMode by remember { mutableStateOf(AppFilterMode.ALL) }
    var editingApp by remember { mutableStateOf<InstalledAppItem?>(null) }
    var batchMode by remember { mutableStateOf(false) }
    var selectedPkgs by remember { mutableStateOf<Set<String>>(emptySet()) }

    val filtered = remember(apps, query, filterMode) {
        apps.filter { app ->
            val matchFilter = when (filterMode) {
                AppFilterMode.ALL -> true
                AppFilterMode.MANAGED -> app.policy != AppNetworkPolicy.SYSTEM_DEFAULT
                AppFilterMode.CELLULAR_ONLY -> app.policy == AppNetworkPolicy.CELLULAR_ONLY
                AppFilterMode.WIFI_ONLY -> app.policy == AppNetworkPolicy.WIFI_ONLY
                AppFilterMode.PRIORITY -> app.policy == AppNetworkPolicy.WIFI_FIRST || app.policy == AppNetworkPolicy.CELLULAR_FIRST
                AppFilterMode.BLOCK -> app.policy == AppNetworkPolicy.BLOCK_ALL
            }
            val matchQuery = query.isBlank() ||
                app.label.contains(query, ignoreCase = true) ||
                app.packageName.contains(query, ignoreCase = true)
            matchFilter && matchQuery
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("搜索应用名称或包名...") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Rounded.Close, contentDescription = "清除")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = {
                    batchMode = !batchMode
                    if (!batchMode) selectedPkgs = emptySet()
                },
            ) {
                Icon(
                    Icons.Rounded.Checklist,
                    contentDescription = "批量设置策略",
                    tint = if (batchMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onRefreshApps) {
                Icon(Icons.Rounded.Refresh, contentDescription = "刷新应用列表")
            }
        }

        if (batchMode) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "批量模式 · 已选 ${selectedPkgs.size} 个应用",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                onClick = {
                                    val visibleIds = filtered.mapTo(HashSet()) { it.packageName }
                                    selectedPkgs = if (selectedPkgs.containsAll(visibleIds)) emptySet() else selectedPkgs + visibleIds
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) { Text("全选当前") }
                            TextButton(
                                onClick = {
                                    batchMode = false
                                    selectedPkgs = emptySet()
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) { Text("完成") }
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                    ) {
                        AppNetworkPolicy.entries.forEach { p ->
                            FilledTonalButton(
                                enabled = selectedPkgs.isNotEmpty(),
                                onClick = {
                                    onBatchUpdatePolicy(selectedPkgs, p)
                                    selectedPkgs = emptySet()
                                    batchMode = false
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text(p.shortZh, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            AppFilterMode.entries.forEach { mode ->
                val count = when (mode) {
                    AppFilterMode.ALL -> apps.size
                    AppFilterMode.MANAGED -> apps.count { it.policy != AppNetworkPolicy.SYSTEM_DEFAULT }
                    AppFilterMode.CELLULAR_ONLY -> apps.count { it.policy == AppNetworkPolicy.CELLULAR_ONLY }
                    AppFilterMode.WIFI_ONLY -> apps.count { it.policy == AppNetworkPolicy.WIFI_ONLY }
                    AppFilterMode.PRIORITY -> apps.count {
                        it.policy == AppNetworkPolicy.WIFI_FIRST || it.policy == AppNetworkPolicy.CELLULAR_FIRST
                    }
                    AppFilterMode.BLOCK -> apps.count { it.policy == AppNetworkPolicy.BLOCK_ALL }
                }
                FilterChip(
                    selected = filterMode == mode,
                    onClick = { filterMode = mode },
                    label = { Text("${mode.labelZh} ($count)") },
                )
            }
        }

        if (showSystemApps) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Rounded.Info, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "提示：若海外 App 登录/推送异常，可搜索并配置 Google Play Services (GMS)。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        LazyColumn(
            contentPadding = PaddingValues(bottom = 24.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(filtered, key = { it.packageName }) { app ->
                val visual = policyVisualFor(app.policy, MaterialTheme.colorScheme)
                val isChecked = app.packageName in selectedPkgs
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            if (batchMode) {
                                selectedPkgs = if (isChecked) selectedPkgs - app.packageName else selectedPkgs + app.packageName
                            } else {
                                editingApp = app
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    if (batchMode) {
                        Checkbox(checked = isChecked, onCheckedChange = null)
                        Spacer(Modifier.width(6.dp))
                    }
                    InstalledAppIcon(
                        packageName = app.packageName,
                        label = app.label,
                        size = 44.dp,
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = app.label,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = app.packageName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (app.policy != AppNetworkPolicy.SYSTEM_DEFAULT) {
                            AppLiveTrafficLine(uid = app.uid)
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = visual.containerColor,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                        ) {
                            Icon(
                                imageVector = visual.icon,
                                contentDescription = null,
                                tint = visual.contentColor,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = if (proxyFeatureEnabled && app.rule.hasProxyOutbound) {
                                    "${app.policy.shortZh}·代理"
                                } else {
                                    app.policy.shortZh
                                },
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = visual.contentColor,
                            )
                        }
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(start = 72.dp, end = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                )
            }
        }
    }

    editingApp?.let { app ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        var draftPolicy by remember(app.packageName) { mutableStateOf(app.rule.policy) }
        var draftWifiIds by remember(app.packageName) {
            mutableStateOf(
                if (app.rule.wifiOutbound.type == OutboundType.PROXY) app.rule.wifiOutbound.nodeIds else emptyList()
            )
        }
        var draftCellIds by remember(app.packageName) {
            mutableStateOf(
                if (app.rule.cellularOutbound.type == OutboundType.PROXY) app.rule.cellularOutbound.nodeIds else emptyList()
            )
        }
        var draftFallback by remember(app.packageName) { mutableStateOf(app.rule.fallbackOnProxyFailure) }

        val showWifiSlot = proxyFeatureEnabled && draftPolicy in setOf(
            AppNetworkPolicy.WIFI_ONLY, AppNetworkPolicy.WIFI_FIRST, AppNetworkPolicy.CELLULAR_FIRST
        )
        val showCellSlot = proxyFeatureEnabled && draftPolicy in setOf(
            AppNetworkPolicy.CELLULAR_ONLY, AppNetworkPolicy.WIFI_FIRST, AppNetworkPolicy.CELLULAR_FIRST
        )
        val showFallbackToggle = proxyFeatureEnabled && (
            (draftPolicy == AppNetworkPolicy.WIFI_FIRST && draftWifiIds.isNotEmpty()) ||
                (draftPolicy == AppNetworkPolicy.CELLULAR_FIRST && draftCellIds.isNotEmpty())
            )

        ModalBottomSheet(
            onDismissRequest = { editingApp = null },
            sheetState = sheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    InstalledAppIcon(packageName = app.packageName, label = app.label, size = 44.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(app.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            "${app.packageName} · UID ${app.uid}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                AppNetworkPolicy.entries.forEach { policy ->
                    val vis = policyVisualFor(policy, MaterialTheme.colorScheme)
                    val selected = draftPolicy == policy
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) vis.containerColor.copy(alpha = 0.55f) else Color.Transparent,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                if (!proxyFeatureEnabled) {
                                    onSaveRule(app.packageName, AppRoutingRule(policy = policy))
                                    editingApp = null
                                } else {
                                    draftPolicy = policy
                                }
                            },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Icon(
                                imageVector = vis.icon,
                                contentDescription = null,
                                tint = vis.contentColor,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(policy.labelZh, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                Text(
                                    policy.descriptionZh,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (selected) {
                                Icon(
                                    Icons.Rounded.CheckCircle,
                                    contentDescription = "已选",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }

                if (showWifiSlot || showCellSlot) {
                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "分网卡出站绑定（独立于基础策略）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(6.dp))
                    if (showWifiSlot) {
                        NodePickerInline(
                            label = "Wi-Fi 出站方式",
                            nodes = proxyNodes,
                            groups = proxyGroups,
                            selectedNodeIds = draftWifiIds,
                            onChange = { draftWifiIds = it },
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                    if (showCellSlot) {
                        NodePickerInline(
                            label = "移动数据 / 漫游出站方式",
                            nodes = proxyNodes,
                            groups = proxyGroups,
                            selectedNodeIds = draftCellIds,
                            onChange = { draftCellIds = it },
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                    if (showFallbackToggle) {
                        SettingSwitchRow(
                            title = "代理故障时允许回退备选网络",
                            subtitle = "开启：代理全故障时自动切到漫游/备选网络；关闭：直接断网，不走直连也不耗备选流量",
                            checked = draftFallback,
                            onCheckedChange = { draftFallback = it },
                        )
                    }
                }

                if (proxyFeatureEnabled) {
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = {
                            val wifiRef = if (draftWifiIds.isNotEmpty()) {
                                OutboundRef(OutboundType.PROXY, draftWifiIds)
                            } else OutboundRef(OutboundType.DIRECT)
                            val cellRef = if (draftCellIds.isNotEmpty()) {
                                OutboundRef(OutboundType.PROXY, draftCellIds)
                            } else OutboundRef(OutboundType.DIRECT)
                            onSaveRule(
                                app.packageName,
                                AppRoutingRule(
                                    policy = draftPolicy,
                                    wifiOutbound = wifiRef,
                                    cellularOutbound = cellRef,
                                    fallbackOnProxyFailure = draftFallback,
                                ),
                            )
                            editingApp = null
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("保存策略")
                    }
                }
            }
        }
    }
}

@Composable
private fun AppLiveTrafficLine(uid: Int) {
    val uStat by remember(uid) {
        DualRouteVpnService.uiState
            .map { if (it.running) it.stats.uidStats[uid] else null }
            .distinctUntilChanged()
    }.collectAsState(initial = null)
    val stat = uStat ?: return
    if (stat.wifiBytes <= 0 && stat.cellularBytes <= 0 && stat.blockedFlows <= 0) return
    val liveSummary = buildString {
        if (stat.lastExit.isNotEmpty()) append("当前 ${exitLabelZh(stat.lastExit)}")
        val total = stat.wifiBytes + stat.cellularBytes
        if (total > 0) append(" · ${formatBytes(total)}")
        if (stat.blockedFlows > 0) append(" · 阻断 ${stat.blockedFlows}")
    }
    Text(
        text = liveSummary,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}

private data class DeduplicatedRouteEvent(
    val stableKey: String,
    val proto: String,
    val uid: Int,
    val target: String,
    val result: String,
    val reason: String,
    val count: Int,
)

private enum class LogFilterMode(val labelZh: String) {
    ALL("全部"),
    WIFI("Wi-Fi"),
    CELLULAR("数据"),
    PROXY("代理"),
    BLOCKED("阻断"),
}

@Composable
private fun LogsScreen(uidToLabel: Map<Int, String>) {
    val context = LocalContext.current
    val recentEvents by remember {
        DualRouteVpnService.uiState
            .map { it.stats.recentEvents }
            .distinctUntilChanged()
    }.collectAsState(initial = emptyList())
    var filterMode by remember { mutableStateOf(LogFilterMode.ALL) }
    var mergeDuplicates by remember { mutableStateOf(true) }
    val resolvedExtra = remember { mutableStateMapOf<Int, String>() }

    // Resolve any rare UID missing from uidToLabel off the main thread.
    LaunchedEffect(recentEvents, uidToLabel) {
        val missingUids = recentEvents.asSequence()
            .map { it.uid }
            .filter { it > 0 && it !in uidToLabel && it !in resolvedExtra }
            .distinct()
            .toList()
        if (missingUids.isNotEmpty()) {
            val resolved = withContext(Dispatchers.IO) {
                val pm = context.packageManager
                missingUids.associateWith { uid ->
                    runCatching {
                        val pkg = pm.getPackagesForUid(uid)?.firstOrNull()
                        if (pkg != null) {
                            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                        } else {
                            "UID $uid"
                        }
                    }.getOrDefault("UID $uid")
                }
            }
            resolvedExtra.putAll(resolved)
        }
    }

    val filteredRaw = remember(recentEvents, filterMode) {
        recentEvents.filter { ev ->
            when (filterMode) {
                LogFilterMode.ALL -> true
                LogFilterMode.WIFI -> ev.result == "WIFI" || ev.result == "WIFI_PROXY"
                LogFilterMode.CELLULAR -> ev.result == "CELLULAR" || ev.result == "CELLULAR_PROXY"
                LogFilterMode.PROXY -> ev.result.contains("PROXY") || ev.reason.contains("proxy", ignoreCase = true)
                LogFilterMode.BLOCKED -> ev.result == "DENY" || ev.result == "ERR"
            }
        }
    }

    val displayItems = remember(filteredRaw, mergeDuplicates) {
        val out = ArrayList<DeduplicatedRouteEvent>()
        val occurrences = HashMap<String, Int>()
        for (ev in filteredRaw) {
            val prev = out.lastOrNull()
            if (mergeDuplicates &&
                prev != null &&
                prev.proto == ev.proto &&
                prev.uid == ev.uid &&
                prev.target == ev.target &&
                prev.result == ev.result &&
                prev.reason == ev.reason
            ) {
                out[out.lastIndex] = prev.copy(count = prev.count + 1)
            } else {
                val baseKey = "${ev.proto}|${ev.uid}|${ev.target}|${ev.result}|${ev.reason}"
                val occ = (occurrences[baseKey] ?: 0) + 1
                occurrences[baseKey] = occ
                out.add(
                    DeduplicatedRouteEvent(
                        stableKey = "$baseKey#$occ",
                        proto = ev.proto,
                        uid = ev.uid,
                        target = ev.target,
                        result = ev.result,
                        reason = ev.reason,
                        count = 1,
                    )
                )
            }
        }
        out
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            LogFilterMode.entries.forEach { mode ->
                FilterChip(
                    selected = filterMode == mode,
                    onClick = { filterMode = mode },
                    label = { Text(mode.labelZh) },
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            val summaryText = if (recentEvents.isNotEmpty() && filteredRaw.size != recentEvents.size) {
                "原始 ${filteredRaw.size}/${recentEvents.size} 条 · 显示 ${displayItems.size} 条"
            } else {
                "脱敏事件 · 原始 ${filteredRaw.size} 条 · 显示 ${displayItems.size} 条"
            }
            Text(
                text = summaryText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (mergeDuplicates) MaterialTheme.colorScheme.secondaryContainer
                else MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { mergeDuplicates = !mergeDuplicates },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    if (mergeDuplicates) {
                        Icon(
                            Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(13.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        text = "合并重复",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = if (mergeDuplicates) MaterialTheme.colorScheme.onSecondaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (displayItems.isEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxSize().padding(32.dp),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        Icons.AutoMirrored.Outlined.ReceiptLong,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.size(40.dp),
                    )
                    Text(
                        if (recentEvents.isEmpty()) "暂无路由日志" else "当前筛选条件下无记录",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        if (recentEvents.isEmpty()) "启动服务并打开受管应用后，将在此实时显示 TCP/UDP/DNS 路由决策。"
                        else "请切换筛选标签查看其他通道事件。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(
                    items = displayItems,
                    key = { it.stableKey },
                    contentType = { "route_event" },
                ) { ev ->
                    val appName = uidToLabel[ev.uid] ?: when {
                        ev.uid <= 0 -> "系统/未知"
                        else -> resolvedExtra[ev.uid] ?: "UID ${ev.uid}"
                    }
                    val (badgeBg, badgeFg) = when (ev.result) {
                        "WIFI", "WIFI_PROXY" -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
                        "CELLULAR", "CELLULAR_PROXY" -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
                        "DENY", "ERR" -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
                        else -> MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Surface(shape = RoundedCornerShape(6.dp), color = badgeBg) {
                                Text(
                                    text = "${ev.proto}·${exitLabelZh(ev.result)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = badgeFg,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "$appName → ${ev.target}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    ev.reason,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (ev.count > 1) {
                                Spacer(Modifier.width(6.dp))
                                SmallTag("×${ev.count}")
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(
    settings: AppSettings,
    onToggleResetFallback: (Boolean) -> Unit,
    onToggleAutoStart: (Boolean) -> Unit,
    onSelectAutoStartDelay: (Int) -> Unit,
    onToggleLanBypass: (Boolean) -> Unit,
    onSelectWifiDns: (WifiDnsMode, String) -> Unit,
    onSelectProxyDns: (ProxyDnsMode, String) -> Unit,
    onSelectCellularDns: (CellularDnsMode, String) -> Unit,
    onToggleSystemApps: (Boolean) -> Unit,
    onExportBackup: (Context, Boolean) -> Unit,
    onImportBackup: (String) -> Unit,
    onResetAll: () -> Unit,
) {
    val context = LocalContext.current
    var showWifiDnsDialog by remember { mutableStateOf(false) }
    var showProxyDnsDialog by remember { mutableStateOf(false) }
    var showCellularDnsDialog by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }
    var showLicensesDialog by remember { mutableStateOf(false) }
    var includeSubsInBackup by remember { mutableStateOf(false) }
    var importText by remember { mutableStateOf("") }
    var batteryRefreshTick by remember { mutableStateOf(0) }
    val isIgnoringBattery = remember(batteryRefreshTick) {
        val pm = context.getSystemService(PowerManager::class.java)
        pm?.isIgnoringBatteryOptimizations(context.packageName) == true
    }

    LazyColumn(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        // Routing settings
        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("路由与显示设置", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

                    SettingSwitchRow(
                        title = "首选网络恢复后重置旧连接",
                        subtitle = "Wi-Fi 优先类应用在 Wi-Fi 稳定恢复 3 秒后，主动断开漫游备选长连接以止损流量",
                        checked = settings.resetFallbackOnRecovery,
                        onCheckedChange = onToggleResetFallback,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    SettingSwitchRow(
                        title = "局域网直连绕过 (LAN Bypass)",
                        subtitle = "允许 Wi-Fi 类策略直连 192.168.x.x 等局域网（便于访问随身 Wi-Fi 后台；不影响「仅移动数据」与「禁止联网」）",
                        checked = settings.lanBypassEnabled,
                        onCheckedChange = onToggleLanBypass,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    SettingSwitchRow(
                        title = "显示系统应用",
                        subtitle = "用于配置 Google Play Services (GMS)、下载管理器等后台组件",
                        checked = settings.showSystemApps,
                        onCheckedChange = onToggleSystemApps,
                    )
                }
            }
        }

        // 3-Channel Isolated DNS settings
        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("分通道 DNS 设置", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        "三条通道完全隔离绑定，互不串网污染。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    DnsSettingRow(
                        icon = Icons.Rounded.Wifi,
                        title = "Wi-Fi 直连 DNS",
                        value = formatWifiDnsLabel(settings.wifiDnsMode, settings.wifiCustomDns),
                        note = "仅作用于受管 Wi-Fi 直连应用（系统默认绕过 VPN）",
                        onClick = { showWifiDnsDialog = true },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    DnsSettingRow(
                        icon = Icons.Rounded.Dns,
                        title = "代理远程 DNS",
                        value = formatProxyDnsLabel(settings.proxyDnsMode, settings.proxyCustomDns),
                        note = "启用代理后生效，经代理隧道远端解析",
                        onClick = { showProxyDnsDialog = true },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    DnsSettingRow(
                        icon = Icons.Rounded.SignalCellularAlt,
                        title = "漫游 / 移动数据 DNS",
                        value = formatCellularDnsLabel(settings.cellularDnsMode, settings.cellularCustomDns),
                        note = "仅经物理漫游 / 移动数据网卡直出解析",
                        onClick = { showCellularDnsDialog = true },
                    )
                }
            }
        }

        // HyperOS keep-alive, Battery Exemption & Auto-Start
        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("HyperOS 保活与开机恢复", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        AccentTag(
                            text = if (isIgnoringBattery) "省电已豁免" else "未豁免省电",
                            container = if (isIgnoringBattery) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
                            content = if (isIgnoringBattery) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                    Text(
                        "小米 HyperOS 建议开启「省电无限制」+「自启动」+ 后台卡片加锁，并在控制中心添加「双网路由」快捷磁贴。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SettingSwitchRow(
                        title = "开机自动恢复路由服务",
                        subtitle = "解锁手机后按设定延迟由系统调度最早尝试拉起（等待基带、Wi-Fi 与 Keystore 就绪）",
                        checked = settings.autoStartOnBoot,
                        onCheckedChange = onToggleAutoStart,
                    )
                    if (settings.autoStartOnBoot) {
                        var delayMenuExpanded by remember { mutableStateOf(false) }
                        val delayLabel = { sec: Int ->
                            if (sec == PolicyStore.DEFAULT_AUTO_START_DELAY_SEC) "最早约 $sec 秒（推荐）" else "最早约 $sec 秒"
                        }
                        ExposedDropdownMenuBox(
                            expanded = delayMenuExpanded,
                            onExpandedChange = { delayMenuExpanded = it },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            OutlinedTextField(
                                value = delayLabel(settings.autoStartDelaySec),
                                onValueChange = {},
                                readOnly = true,
                                singleLine = true,
                                label = { Text("解锁后最早尝试时间") },
                                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = delayMenuExpanded) },
                                colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
                                modifier = Modifier
                                    .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                    .fillMaxWidth(),
                            )
                            ExposedDropdownMenu(
                                expanded = delayMenuExpanded,
                                onDismissRequest = { delayMenuExpanded = false },
                            ) {
                                PolicyStore.AUTO_START_DELAY_OPTIONS_SEC.forEach { sec ->
                                    DropdownMenuItem(
                                        text = { Text(delayLabel(sec)) },
                                        onClick = {
                                            delayMenuExpanded = false
                                            onSelectAutoStartDelay(sec)
                                        },
                                    )
                                }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        FilledTonalButton(
                            onClick = {
                                val opened = runCatching {
                                    val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                        data = Uri.parse("package:${context.packageName}")
                                    }
                                    context.startActivity(i)
                                    true
                                }.getOrDefault(false)
                                if (!opened) {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                                data = Uri.fromParts("package", context.packageName, null)
                                            }
                                        )
                                    }
                                }
                                batteryRefreshTick++
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.BatteryChargingFull, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (isIgnoringBattery) "省电状态" else "无限制省电", maxLines = 1)
                        }
                        FilledTonalButton(
                            onClick = {
                                val miuiOpened = runCatching {
                                    context.startActivity(
                                        Intent().apply {
                                            component = ComponentName(
                                                "com.miui.securitycenter",
                                                "com.miui.permcenter.autostart.AutoStartManagementActivity",
                                            )
                                        }
                                    )
                                    true
                                }.getOrDefault(false)
                                if (!miuiOpened) {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                                data = Uri.fromParts("package", context.packageName, null)
                                            }
                                        )
                                    }
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("自启动", maxLines = 1)
                        }
                        FilledTonalButton(
                            onClick = {
                                runCatching { context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) }
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.VpnKey, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("系统 VPN", maxLines = 1)
                        }
                    }
                }
            }
        }

        // Backup & Reset
        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("配置备份与恢复", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        "支持备份/恢复应用规则、三通道 DNS 与代理策略组；默认脱敏不含订阅令牌，绝不导出单个节点密码。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SettingSwitchRow(
                        title = "导出时包含订阅链接（完整迁移）",
                        subtitle = "关闭则严格脱敏；开启后可一键迁移订阅列表（含订阅令牌，请勿公开分享）",
                        checked = includeSubsInBackup,
                        onCheckedChange = { includeSubsInBackup = it },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { onExportBackup(context, includeSubsInBackup) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Upload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("导出 JSON")
                        }
                        OutlinedButton(
                            onClick = {
                                importText = ""
                                showImportDialog = true
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("导入 JSON")
                        }
                    }
                    OutlinedButton(
                        onClick = { showResetConfirm = true },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("重置全部应用为系统默认")
                    }
                }
            }
        }

        // Open-Source Licenses & About
        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showLicensesDialog = true }
                        .padding(16.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.Gavel, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text("开源许可与第三方声明", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                "DualRoute v${BuildConfig.VERSION_NAME} · Apache-2.0 / MPL-2.0 洁净室实现",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Text("查看", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }

    if (showWifiDnsDialog) {
        DnsSelectorDialog(
            title = "Wi-Fi 直连 DNS",
            options = WifiDnsMode.entries.map { DnsOptionItem(it.key, it.labelZh, it.descZh, it == WifiDnsMode.CUSTOM) },
            initialSelectedKey = settings.wifiDnsMode.key,
            initialCustomRaw = settings.wifiCustomDns,
            customPlaceholder = "例如：223.5.5.5, 2400:3200::1",
            onDismiss = { showWifiDnsDialog = false },
            onConfirm = { key, customRaw ->
                onSelectWifiDns(WifiDnsMode.fromKey(key), customRaw)
                showWifiDnsDialog = false
            },
        )
    }

    if (showProxyDnsDialog) {
        DnsSelectorDialog(
            title = "代理远程 DNS",
            options = ProxyDnsMode.entries.map { DnsOptionItem(it.key, it.labelZh, it.descZh, it == ProxyDnsMode.CUSTOM) },
            initialSelectedKey = settings.proxyDnsMode.key,
            initialCustomRaw = settings.proxyCustomDns,
            customPlaceholder = "例如：1.1.1.1, 2606:4700:4700::1111",
            onDismiss = { showProxyDnsDialog = false },
            onConfirm = { key, customRaw ->
                onSelectProxyDns(ProxyDnsMode.fromKey(key), customRaw)
                showProxyDnsDialog = false
            },
        )
    }

    if (showCellularDnsDialog) {
        DnsSelectorDialog(
            title = "漫游 / 移动数据 DNS",
            options = CellularDnsMode.entries.map { DnsOptionItem(it.key, it.labelZh, it.descZh, it == CellularDnsMode.CUSTOM) },
            initialSelectedKey = settings.cellularDnsMode.key,
            initialCustomRaw = settings.cellularCustomDns,
            customPlaceholder = "例如：94.140.14.14, 2a10:50c0::ad1:ff",
            onDismiss = { showCellularDnsDialog = false },
            onConfirm = { key, customRaw ->
                onSelectCellularDns(CellularDnsMode.fromKey(key), customRaw)
                showCellularDnsDialog = false
            },
        )
    }

    if (showLicensesDialog) {
        AlertDialog(
            onDismissRequest = { showLicensesDialog = false },
            title = { Text("开源许可与第三方声明") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        "DualRoute（双网路由）v${BuildConfig.VERSION_NAME} 采用洁净室原生架构开发，不含任何 GPL 代码与闭源追踪 SDK：",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        "• Google gVisor (netstack) — Apache License 2.0\n" +
                            "• XTLS / Xray-core v26.3.27 — Mozilla Public License 2.0 (MPL-2.0，按 build tag 隔离编译)\n" +
                            "• Google Tink (tink-android) — Apache License 2.0\n" +
                            "• AndroidX Jetpack Compose & Material 3 — Apache License 2.0\n" +
                            "• Kotlinx Coroutines & DataStore — Apache License 2.0\n" +
                            "• SnakeYAML (SafeConstructor) — Apache License 2.0\n" +
                            "• ZXing Android Embedded — Apache License 2.0",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "隐私边界：全部路由策略、节点凭据、策略组与订阅地址仅加密保存在本机（Android Keystore + Tink AES256-GCM），无任何远程遥测或云端上报。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showLicensesDialog = false }) { Text("关闭") }
            },
        )
    }

    if (showImportDialog) {
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            title = { Text("导入规则备份 JSON") },
            text = {
                OutlinedTextField(
                    value = importText,
                    onValueChange = { importText = it },
                    placeholder = { Text("粘贴导出的 DualRoute JSON...") },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onImportBackup(importText)
                        showImportDialog = false
                    },
                    enabled = importText.isNotBlank(),
                ) { Text("导入") }
            },
            dismissButton = {
                TextButton(onClick = { showImportDialog = false }) { Text("取消") }
            },
        )
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text("确认重置全部规则？") },
            text = { Text("所有已配置的应用策略都将恢复为「系统默认」，并立即停止拦截其流量。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onResetAll()
                        showResetConfirm = false
                    },
                ) { Text("确认重置", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private data class DnsOptionItem(
    val key: String,
    val label: String,
    val desc: String,
    val isCustom: Boolean,
)

@Composable
private fun DnsSettingRow(
    icon: ImageVector,
    title: String,
    value: String,
    note: String,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Text(
                    value,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    note,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text("更改", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun DnsSelectorDialog(
    title: String,
    options: List<DnsOptionItem>,
    initialSelectedKey: String,
    initialCustomRaw: String,
    customPlaceholder: String,
    onDismiss: () -> Unit,
    onConfirm: (key: String, customRaw: String) -> Unit,
) {
    var selectedKey by remember { mutableStateOf(initialSelectedKey) }
    var customText by remember { mutableStateOf(initialCustomRaw) }
    val selectedOption = options.firstOrNull { it.key == selectedKey }
    val parsedIps = remember(customText) { parseCustomDnsServers(customText) }
    val isCustomSelected = selectedOption?.isCustom == true

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                options.forEach { opt ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                if (opt.isCustom) {
                                    selectedKey = opt.key
                                } else {
                                    onConfirm(opt.key, customText)
                                }
                            }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                    ) {
                        RadioButton(selected = selectedKey == opt.key, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(opt.label, fontWeight = FontWeight.Medium)
                            Text(
                                opt.desc,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (isCustomSelected) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = customText,
                        onValueChange = { customText = it },
                        label = { Text("自定义 DNS 地址（支持 IPv4 / IPv6）") },
                        placeholder = { Text(customPlaceholder) },
                        supportingText = {
                            if (parsedIps.isNotEmpty()) {
                                Text(
                                    "已识别 ${parsedIps.size} 个有效 IP：${parsedIps.take(3).joinToString(", ")}",
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            } else {
                                Text(
                                    "请输入至少 1 个有效 IPv4 或 IPv6 地址",
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        },
                        isError = customText.isNotBlank() && parsedIps.isEmpty(),
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            if (isCustomSelected) {
                TextButton(
                    onClick = { onConfirm(selectedKey, customText) },
                    enabled = parsedIps.isNotEmpty(),
                ) { Text("保存") }
            } else {
                TextButton(onClick = onDismiss) { Text("关闭") }
            }
        },
        dismissButton = if (isCustomSelected) {
            { TextButton(onClick = onDismiss) { Text("取消") } }
        } else null,
    )
}

private fun formatWifiDnsLabel(mode: WifiDnsMode, customRaw: String): String =
    if (mode == WifiDnsMode.CUSTOM) {
        val ips = parseCustomDnsServers(customRaw)
        if (ips.isEmpty()) "自定义（未填写）" else "自定义：${ips.take(2).joinToString(", ")}"
    } else {
        mode.labelZh
    }

private fun formatCellularDnsLabel(mode: CellularDnsMode, customRaw: String): String =
    if (mode == CellularDnsMode.CUSTOM) {
        val ips = parseCustomDnsServers(customRaw)
        if (ips.isEmpty()) "自定义（未填写）" else "自定义：${ips.take(2).joinToString(", ")}"
    } else {
        mode.labelZh
    }

private fun formatProxyDnsLabel(mode: ProxyDnsMode, customRaw: String): String =
    if (mode == ProxyDnsMode.CUSTOM) {
        val ips = parseCustomDnsServers(customRaw)
        if (ips.isEmpty()) "自定义（未填写）" else "自定义：${ips.take(2).joinToString(", ")}"
    } else {
        mode.labelZh
    }

private fun exitLabelZh(code: String): String = when (code) {
    "WIFI" -> "Wi-Fi"
    "WIFI_PROXY" -> "Wi-Fi·代理"
    "CELLULAR" -> "数据"
    "CELLULAR_PROXY" -> "数据·代理"
    "OTHER" -> "其他"
    "DENY" -> "阻断"
    "ERR" -> "异常"
    else -> code
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format("%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format("%.2f MB", mb)
    return String.format("%.2f GB", mb / 1024.0)
}
