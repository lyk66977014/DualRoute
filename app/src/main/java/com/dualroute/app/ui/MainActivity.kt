package com.dualroute.app.ui

import androidx.core.content.edit
import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.BroadcastReceiver
import android.content.IntentFilter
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
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.MenuAnchorType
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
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
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.dualroute.app.BuildConfig
import com.dualroute.app.data.AppSettings
import com.dualroute.app.model.sharedRule
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import com.dualroute.app.data.ConfigLock
import com.dualroute.app.data.PolicyStore
import android.hardware.biometrics.BiometricPrompt
import android.hardware.biometrics.BiometricManager
import android.os.CancellationSignal
import com.dualroute.app.data.ProxyNodeStore
import com.dualroute.app.data.ProxyUriParser
import com.dualroute.app.model.AppNetworkPolicy
import com.dualroute.app.model.AppRoutingRule
import com.dualroute.app.model.CellularDnsMode
import com.dualroute.app.model.DualNetworkSnapshot
import com.dualroute.app.model.InstalledAppItem
import com.dualroute.app.model.OutboundType
import com.dualroute.app.model.PhysicalNetworkInfo
import com.dualroute.app.model.ProxyDnsMode
import com.dualroute.app.model.ProxyGroupConfig
import com.dualroute.app.model.ProxyHealthUi
import com.dualroute.app.model.ProxyNodeConfig
import com.dualroute.app.model.RoutingPolicyPatch
import com.dualroute.app.model.RoutingPolicyTemplate
import com.dualroute.app.model.UidTrafficStatsUi
import com.dualroute.app.model.WifiDnsMode
import com.dualroute.app.model.expandOutboundNodeIds
import com.dualroute.app.model.parseCustomDnsServers
import com.dualroute.app.ui.components.AppIconMemoryCache
import com.dualroute.app.ui.components.InstalledAppIcon
import com.dualroute.app.ui.theme.DualRouteTheme
import com.dualroute.app.vpn.DualRouteVpnService
import com.dualroute.app.vpn.BoundNodeLabel
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private var prompt: CancellationSignal? = null

    private fun toggleLock(expectedLocked: Boolean, afterUnlock: () -> Unit = {}) {
        if (prompt != null || expectedLocked != ConfigLock.locked.value) return
        fun message(text: String) = android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show()
        val methods = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        val manager = getSystemService(BiometricManager::class.java)
        if (manager?.canAuthenticate(methods) != BiometricManager.BIOMETRIC_SUCCESS) {
            message("系统身份验证不可用，请检查系统锁屏密码或生物识别设置")
            return
        }
        if (!expectedLocked) {
            if (ConfigLock.change(false, true)) {
                pendingQrCallback = null
                message("配置已锁定，仍可启停 VPN")
            } else message("暂时无法锁定，请稍后重试")
            return
        }
        val request = CancellationSignal()
        prompt = request
        try {
            BiometricPrompt.Builder(this)
                .setTitle("解锁配置")
                .setSubtitle("验证身份后可修改双网路由配置")
                .setAllowedAuthenticators(methods)
                .build()
                .authenticate(request, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (prompt !== request || request.isCanceled || isFinishing || isDestroyed) return
                        prompt = null
                        if (ConfigLock.change(true, false)) {
                            afterUnlock()
                            message("配置已解锁")
                        } else message("解锁失败，请重试")
                    }
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (prompt !== request) return
                        prompt = null
                        message("配置仍已锁定")
                    }
                })
        } catch (_: RuntimeException) {
            prompt = null
            request.cancel()
            message("系统验证不可用，配置仍已锁定")
        }
    }

    override fun onDestroy() {
        prompt?.cancel()
        prompt = null
        super.onDestroy()
    }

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

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContent {
            DualRouteTheme {
                val locked by ConfigLock.locked.collectAsState()
                val tab = remember { mutableIntStateOf(0) }
                // Publish the target only after authentication AND successful lock persistence.
                val pendingEdit = remember { mutableStateOf<String?>(null) }
                LaunchedEffect(locked, tab.intValue) {
                    if (locked || tab.intValue != 1) pendingEdit.value = null
                }
                androidx.compose.runtime.key(locked) {
                    DualRouteApp(
                        locked = locked,
                        tab = tab,
                        onLockClick = { toggleLock(locked) },
                        pendingEdit = pendingEdit,
                        unlockToEdit = { pkg ->
                            toggleLock(true) { if (tab.intValue == 1) pendingEdit.value = pkg }
                        },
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

private data class RestartBannerState(
    val failedPackages: Set<String> = emptySet(),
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
    locked: Boolean,
    tab: androidx.compose.runtime.MutableIntState,
    pendingEdit: androidx.compose.runtime.MutableState<String?>,
    unlockToEdit: (String) -> Unit,
    onLockClick: () -> Unit,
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
    val loadedSettings by policyStore.settingsFlow.collectAsState(initial = null)
    val settings = loadedSettings ?: AppSettings()
    val proxyNodes by nodeStore.nodesFlow.collectAsState()
    val proxyGroups by nodeStore.groupsFlow.collectAsState()
    val subscriptions by nodeStore.subscriptionsFlow.collectAsState()
    val storeHealth by nodeStore.storeHealthFlow.collectAsState()
    val restartBanner by remember {
        DualRouteVpnService.uiState
            .map {
                RestartBannerState(
                    failedPackages = it.failedPolicies.keys,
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
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val backups = rememberBackupActions(nodeStore, onConfigChanged) { snackbarHostState.showSnackbar(it) }

    if (!locked && settings.legacyProxyPending) {
        var migrating by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        fun migrate(restore: Boolean) {
            if (migrating) return
            migrating = true
            scope.launch {
                runCatching { policyStore.resolveLegacyProxies(restore) }
                    .onSuccess { onConfigChanged("已迁移旧版代理设置") }
                    .onFailure { failed = true }
                migrating = false
            }
        }
        AlertDialog(
            onDismissRequest = {},
            title = { Text("如何处理旧版代理绑定？") },
            text = { Text(if (failed) "迁移失败，原配置已保留，请重试。" else
                "旧版未启用代理。新版按应用策略自动使用代理。恢复绑定后，应用配置时会使用原节点。选择继续直连会把旧规则另存为模板，并将应用的代理出站改为直连。") },
            confirmButton = { TextButton(enabled = !migrating, onClick = { migrate(true) }) { Text("恢复绑定") } },
            dismissButton = { TextButton(enabled = !migrating, onClick = { migrate(false) }) { Text("另存并继续直连") } },
        )
    }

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
        if (!locked && storeHealth.isLocked) {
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
                        snackbarHostState.showSnackbar("加密仓库已恢复（原受管名单保持不变，请点击下方「重启」生效）")
                    } else {
                        snackbarHostState.showSnackbar("加密仓库已恢复")
                    }
                } else {
                    snackbarHostState.showSnackbar(retryRes.exceptionOrNull()?.message ?: "重试失败，原有密文与备份已保留")
                }
            }
        }
    }

    var selectedTab by tab
    var rawApps by remember { mutableStateOf<List<RawInstalledApp>>(emptyList()) }
    val pendingManagedPackages = remember(settings.rules, rawApps) {
        rawApps.mapNotNullTo(hashSetOf()) { app ->
            app.packageName.takeIf { it != context.packageName &&
                (settings.rules[it]?.policy ?: AppNetworkPolicy.SYSTEM_DEFAULT) != AppNetworkPolicy.SYSTEM_DEFAULT }
        }
    }
    val allowlistChanged = restartBanner.running && pendingManagedPackages != restartBanner.appliedManagedPackages
    var refreshingSubId by remember { mutableStateOf<String?>(null) }

    val lifecycleState by androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val visible = lifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
    val demand by androidx.compose.runtime.produceState<Boolean?>(null) {
        DualRouteVpnService.uiState.map { it.proxyDemand }.distinctUntilChanged().collect { value = it }
    }
    LaunchedEffect(selectedTab, visible, demand) {
        if (!visible || selectedTab == 0 || selectedTab == 3) {
            if (demand == false) nodeStore.releaseIdleCatalog()
        } else {
            nodeStore.currentNodes()
            nodeStore.currentGroups()
            if (selectedTab != 1) nodeStore.currentSubscriptions()
        }
    }

    // Keep only a dirty revision while the activity is stopped. Re-entering a tab
    // or resuming without package changes should not enumerate installed apps.
    var appRevision by remember { mutableIntStateOf(0) }
    var loadedAppsKey by remember { mutableStateOf<Pair<Int, Boolean>?>(null) }
    var refreshingApps by remember { mutableStateOf(false) }
    DisposableEffect(context) {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_PACKAGE_REMOVED &&
                    intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
                intent.data?.schemeSpecificPart?.let { AppIconMemoryCache.cache.remove(it) }
                appRevision++
            }
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }
    val appLoadKey = appRevision to settings.showSystemApps
    LaunchedEffect(appLoadKey, visible, loadedSettings != null) {
        if (!visible || loadedSettings == null || loadedAppsKey == appLoadKey) return@LaunchedEffect
        try {
            if (loadedAppsKey != null && !refreshingApps) kotlinx.coroutines.delay(300)
            val result = loadRawInstalledApps(settings.showSystemApps, settings.rules.keys)
            if (appRevision == appLoadKey.first) {
                rawApps = result
                loadedAppsKey = appLoadKey
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            scope.launch { snackbarHostState.showSnackbar("应用列表刷新失败，请下拉重试") }
        } finally {
            if (appRevision == appLoadKey.first) refreshingApps = false
        }
    }

    LaunchedEffect(storeHealth.status, settings.rules, settings.routingTemplates) {
        if (!locked && !storeHealth.isLocked && !settings.legacyProxyPending) {
            try {
                if (policyStore.migrateCandidates(nodeStore)) {
                    onConfigChanged("旧版候选节点已按顺序保存为故障转移组")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                snackbarHostState.showSnackbar("旧版组合暂无法迁移，已保留原配置")
            }
        }
    }
    val peers = remember(rawApps) {
        rawApps.groupBy { it.uid }.values.filter { it.size > 1 }.flatMap { group ->
            val names = group.map { it.packageName }.sorted()
            names.map { it to names }
        }.toMap()
    }
    var pendingShared by remember { mutableStateOf<Pair<Set<String>, RoutingPolicyPatch>?>(null) }
    suspend fun saveRules(targets: Set<String>, patch: RoutingPolicyPatch) {
        if (targets.any { it in peers }) {
            pendingShared = targets to patch
        } else {
            policyStore.applyRoutingPatch(targets, patch)
            onConfigChanged("已更新 ${targets.size} 个应用策略")
        }
    }
    pendingShared?.let { (targets, patch) ->
        val linked = targets.flatMap { peers[it].orEmpty() }.toSet()
        val labels = rawApps.filter { it.packageName in linked }.joinToString("\n") {
            if (it.label == it.packageName) it.packageName else "${it.label} · ${it.packageName}"
        }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pendingShared = null },
            title = { Text("共同应用网络策略？") },
            text = { Text("以下应用共享网络身份，同一 UID 下的策略会一起更新。已有冲突的应用在统一前将阻断联网。\n\n$labels",
                modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = {
                pendingShared = null
                scope.launch {
                    runCatching { policyStore.applyRoutingPatch(targets, patch, peers) }
                        .onSuccess { onConfigChanged("共享网络身份策略已更新") }
                        .onFailure { snackbarHostState.showSnackbar("策略保存失败，请重试") }
                }
            }) { Text("一起应用") } },
            dismissButton = { TextButton(onClick = { pendingShared = null }) { Text("取消") } },
        )
    }
    val apps = remember(rawApps, settings.showSystemApps, settings.rules) {
        rawApps.asSequence()
            .filter { app ->
                settings.showSystemApps || !app.isSystem || app.isLaunchable || app.packageName in settings.rules
            }
            .map { app ->
                val members = peers[app.packageName] ?: listOf(app.packageName)
                val memberRules = members.map { settings.rules[it] ?: AppRoutingRule() }
                val shared = sharedRule(memberRules)
                val rule = shared.forMember(settings.rules[app.packageName] ?: AppRoutingRule())
                InstalledAppItem(
                    sharedCount = members.size, sharedConflict = shared.conflict,
                    sharedPartiallyManaged = rule.policy != AppNetworkPolicy.SYSTEM_DEFAULT &&
                        memberRules.any { it.policy == AppNetworkPolicy.SYSTEM_DEFAULT },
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

    var probeEditor by remember(locked) { mutableStateOf<Int?>(null) }
    val recent = remember(context) { context as? android.app.Activity }
    LaunchedEffect(recent) {
        policyStore.settingsFlow.map { it.hideRecent }.distinctUntilChanged().collect { hide ->
            val activity = recent ?: return@collect
            val ok = runCatching {
                val manager = activity.getSystemService(android.app.ActivityManager::class.java)
                val task = manager.appTasks.firstOrNull { it.taskInfo.taskId == activity.taskId }
                task?.setExcludeFromRecents(hide)
                task != null
            }.getOrDefault(false)
            if (!ok && hide) snackbarHostState.showSnackbar("系统未能隐藏最近任务卡片")
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(
        LocalProbeUi provides ProbeUi(settings, locked, restartBanner.pending) { probeEditor = it }
    ) {
    probeEditor?.let { index ->
        val close = { probeEditor = null }
        if (index == 2 && !locked) ProxyEditor(settings, close) { url, minutes ->
            scope.launch {
                policyStore.setProbeOptions(url, minutes)
                onConfigChanged("代理检测设置已更新")
            }
        } else LinkEditor(index, settings, locked, close) { pair ->
            scope.launch {
                policyStore.setLinks(index == 1, pair)
                onConfigChanged("连通验证设置已更新")
            }
        }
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
                actions = {
                    if (locked || selectedTab == 0) {
                        LockButton(locked, onLockClick)
                    }
                },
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
                                        text = if (allowlistChanged) "受管名单已变化，需重建 VPN" else "配置已修改，重启后生效",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = contentTint,
                                    )
                                    val reasonText = restartBanner.reason
                                    val detailText = when {
                                        allowlistChanged && !restartBanner.isSystemLockdownEnabled ->
                                            "未开系统阻断，切换瞬间受管应用可能短暂走默认网络"
                                        !reasonText.isNullOrBlank() -> reasonText
                                        else -> "重启后受管应用将重新连接"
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
                                Text("重启")
                            }
                        }
                    }
                }
                NavigationBar {
                    val position by animateFloatAsState(selectedTab.toFloat(), tween(255), label = "navigation")
                    val indicator = MaterialTheme.colorScheme.secondaryContainer
                    val itemColors = NavigationBarItemDefaults.colors(indicatorColor = Color.Transparent)
                    Row(Modifier.fillMaxWidth().drawBehind {
                        val step = size.width / 5
                        val x = (position + 0.5f) * step
                        val center = if (layoutDirection == LayoutDirection.Rtl) size.width - x else x
                        val width = minOf(step - 4.dp.toPx(), 64.dp.toPx())
                        drawRoundRect(indicator, Offset(center - width / 2, 12.dp.toPx()),
                            Size(width, 32.dp.toPx()), CornerRadius(16.dp.toPx()))
                    }) {
                        NavigationBarItem(
                            colors = itemColors,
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
                            colors = itemColors,
                            selected = selectedTab == 1,
                            onClick = { selectedTab = 1 },
                            icon = {
                                Icon(
                                    imageVector = if (selectedTab == 1) Icons.Rounded.Apps else Icons.Outlined.Apps,
                                    contentDescription = "应用",
                                )
                            },
                            label = { Text("应用") },
                        )
                        NavigationBarItem(
                            colors = itemColors,
                            selected = selectedTab == 2,
                            onClick = { selectedTab = 2 },
                            icon = {
                                Icon(
                                    imageVector = if (selectedTab == 2) Icons.Rounded.Hub else Icons.Outlined.Hub,
                                    contentDescription = "节点",
                                )
                            },
                            label = { Text("节点") },
                        )
                        NavigationBarItem(
                            colors = itemColors,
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
                            colors = itemColors,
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
            }
        },
    ) { padding ->
        AnimatedContent(
            targetState = selectedTab,
            modifier = Modifier.fillMaxSize().padding(padding),
            transitionSpec = {
                val sign = if (targetState > initialState) 1 else -1
                (fadeIn(tween(155)) + slideInHorizontally(tween(180)) { sign * it / 24 }) togetherWith
                    fadeOut(tween(85))
            },
            label = "page",
        ) { page ->
            when (page) {
                0 -> HomeScreen(
                    apps = apps,
                    retry = { onRequestApplyConfig(null, null) },
                    canProbe = !locked && !restartBanner.pending,
                    settings = settings,
                    onToggle = onToggleService,
                    onRequestLocationPerm = onRequestLocationPerm,
                    onGoApps = { selectedTab = 1 },
                    onGoNodes = { selectedTab = 2 },
                )
                1 -> AppsScreen(
                    failedPackages = restartBanner.failedPackages,
                    clockActive = visible && selectedTab == 1,
                    uidPeers = peers,
                    locked = locked,
                    onUnlock = onLockClick,
                    unlockToEdit = unlockToEdit,
                    pendingEdit = pendingEdit,
                    appsReady = loadedSettings != null && loadedAppsKey == appLoadKey,
                    apps = apps,
                    proxyNodes = proxyNodes,
                    proxyGroups = proxyGroups,
                    routingTemplates = settings.routingTemplates,
                    probeMinutes = settings.probeMinutes,
                    refreshingApps = refreshingApps,
                    onRefreshApps = {
                        if (!refreshingApps) {
                            refreshingApps = true
                            appRevision++
                        }
                    },
                    onSaveRule = { pkg, patch -> saveRules(setOf(pkg), patch) },
                    onApplyBatchPatch = { pkgs, patch -> saveRules(pkgs, patch) },
                    onSaveTemplate = policyStore::saveRoutingTemplate,
                    onDeleteTemplate = policyStore::deleteRoutingTemplate,
                )
                2 -> if (locked) {
                    LockedNodes(proxyNodes, proxyGroups, subscriptions, onLockClick)
                } else NodesScreen(
                    usage = CatalogUsage(proxyNodes, proxyGroups, settings.rules, settings.routingTemplates),
                    nodes = proxyNodes,
                    groups = proxyGroups,
                    subscriptions = subscriptions,
                    refreshingSubId = refreshingSubId,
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
                            }.onSuccess {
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
                    onRefreshSubscription = { sub, saveFirst ->
                        scope.launch {
                            refreshingSubId = sub.id
                            try {
                                val ticket = runCatching {
                                    if (saveFirst) nodeStore.saveSubscription(sub)
                                    nodeStore.beginRefresh(sub)
                                }.getOrElse {
                                    snackbarHostState.showSnackbar("订阅已变更或无法读取，请重试")
                                    return@launch
                                }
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
                                            nodeStore.replaceSubscriptionNodes(updatedSub, res.nodes, ticket)
                                        }.onSuccess { removedIds ->
                                            val missing = if (removedIds.isEmpty()) "" else "，有 " + removedIds.size + " 个旧节点无法匹配，请检查绑定"
                                            onConfigChanged("订阅「${sub.name}」已刷新")
                                            val warn = if (res.warnings.isNotEmpty()) "，${res.warnings.joinToString("；")}" else ""
                                            snackbarHostState.showSnackbar("订阅「${sub.name}」已更新：${res.nodes.size} 个节点$missing$warn")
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
                                nodeStore.deleteSubscription(subId)
                            }.onSuccess { removedIds ->
                                onConfigChanged("订阅及其节点已删除")
                                snackbarHostState.showSnackbar("已删除订阅及其 ${removedIds.size} 个节点")
                            }.onFailure { err ->
                                snackbarHostState.showSnackbar("删除被阻止：${err.message}")
                            }
                        }
                    },
                    onProbeNode = { id ->
                        if (restartBanner.pending) scope.launch { snackbarHostState.showSnackbar("请先应用待生效的修改再测速") }
                        else {
                            DualRouteVpnService.probeNode(context, id)
                            scope.launch { snackbarHostState.showSnackbar("已开始测试节点") }
                        }
                    },
                    onProbeAll = {
                        if (restartBanner.pending) scope.launch { snackbarHostState.showSnackbar("请先应用待生效的修改再测速") }
                        else {
                            DualRouteVpnService.probeProxies(context)
                            scope.launch { snackbarHostState.showSnackbar("已开始测速，结果仅供参考") }
                        }
                    },
                )
                3 -> LogsScreen(uidToLabel = uidToLabel)
                4 -> if (locked) {
                    LockedSettings(settings, onLockClick)
                } else SettingsScreen(
                    onHideRecent = { value -> scope.launch {
                        runCatching { policyStore.setHideRecent(value) }.onFailure {
                            if (it is kotlinx.coroutines.CancellationException) throw it
                            snackbarHostState.showSnackbar("最近任务设置未保存，请重试")
                        }
                    } },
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
                    onToggleProxyIpv6 = { enabled ->
                        scope.launch {
                            policyStore.setProxyIpv6Enabled(enabled)
                            onConfigChanged("代理 IPv6 设置已修改")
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
                    backupControls = {
                        BackupControls(backups)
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
    val managedCount: Int = 0,
    val failures: Map<String, AppNetworkPolicy> = emptyMap(),
    val appliedDns: com.dualroute.app.vpn.AppliedDns? = null,
    val running: Boolean = false,
    val statusText: String = "未运行",
    val lastError: String? = null,
    val networks: DualNetworkSnapshot = DualNetworkSnapshot(),
    val nodeHealth: Map<String, ProxyHealthUi> = emptyMap(),
    val demand: Boolean = false,
    val candidates: List<BoundNodeLabel> = emptyList(),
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
    apps: List<InstalledAppItem>,
    retry: () -> Unit,
    canProbe: Boolean,
    settings: AppSettings,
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
                    managedCount = it.managedAppCount,
                    failures = it.failedPolicies,
                    running = it.running,
                    statusText = it.statusText,
                    lastError = it.lastError,
                    networks = it.networks,
                    nodeHealth = it.stats.displayHealth(),
                    appliedDns = it.appliedDns.takeIf { _ -> it.running },
                    demand = it.proxyDemand,
                    candidates = it.boundNodes,
                )
            }
            .distinctUntilChanged()
    }.collectAsState(initial = HomeHeaderAndNetSlice())
    val dnsSettings = state.appliedDns?.let {
        settings.copy(
            wifiDnsMode = it.wifiDnsMode, wifiCustomDns = it.wifiCustomDns,
            cellularDnsMode = it.cellularDnsMode, cellularCustomDns = it.cellularCustomDns,
            proxyDnsMode = it.proxyDnsMode, proxyCustomDns = it.proxyCustomDns,
        )
    } ?: settings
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
                            Text(if (state.running) "停止服务" else "启动路由")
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

        if (state.running && state.failures.isNotEmpty()) {
            item(key = "coverage-warning") {
                CoverageWarning(state.managedCount, state.failures, apps, canProbe, retry)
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
            val wifiTitle = wifiInfo.wifiSsid.ifBlank { "Wi-Fi" }
            PhysicalNetCard(
                title = wifiTitle,
                icon = Icons.Rounded.Wifi,
                info = wifiInfo,
                extraTag = null,
                showSsidAction = wifiInfo.handle != 0L && wifiInfo.wifiSsid.isBlank() && !hasLocPerm,
                onRequestSsid = onRequestLocationPerm,
                overrideDnsLabel = if (dnsSettings.wifiDnsMode != WifiDnsMode.ROUTER_AUTO) {
                    formatWifiDnsLabel(dnsSettings.wifiDnsMode, dnsSettings.wifiCustomDns)
                } else null,
            )
        }
        // Card 2: SIM / 移动数据状态（含运营商 · 国家代码、网卡、实际 V4/V6、信号强度）
        item {
            val cellInfo = state.networks.cellular
            val carrier = cellInfo.carrierBadgeZh()
            val cellTitle = carrier.ifBlank { "移动数据" }
            PhysicalNetCard(
                title = cellTitle,
                icon = Icons.Rounded.SignalCellularAlt,
                info = cellInfo,
                isCellular = true,
                extraTag = if (state.networks.cellularRequested) "双网保活" else null,
                showSsidAction = false,
                onRequestSsid = {},
                overrideDnsLabel = if (dnsSettings.cellularDnsMode != CellularDnsMode.CARRIER_AUTO) {
                    formatCellularDnsLabel(dnsSettings.cellularDnsMode, dnsSettings.cellularCustomDns)
                } else null,
            )
        }
        // Card 3: 代理出站状态（实际 V4/V6 连通、延迟、代理出口 IP）
        item {
            ProxyStatusCard(
                proxyEnabled = state.demand,
                nodes = state.candidates,
                nodeHealth = state.nodeHealth,
                serviceRunning = state.running,
                proxyDnsLabel = formatProxyDnsLabel(dnsSettings.proxyDnsMode, dnsSettings.proxyCustomDns),
                canProbe = canProbe,
                    onProbeProxies = { DualRouteVpnService.probeProxies(context) },
                onOpenNodes = onGoNodes,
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
private fun LinkDetail(label: String, value: String, note: String = "", emphasize: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            label, modifier = Modifier.widthIn(min = 32.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            buildAnnotatedString {
                append(value)
                if (note.isNotBlank()) {
                    withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Normal)) {
                        append("  ·  ")
                        append(note)
                    }
                }
            },
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (emphasize) FontWeight.SemiBold else FontWeight.Normal,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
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
                        contentDescription = if (isCellular) "移动数据" else "Wi-Fi",
                        tint = if (info.isReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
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
                    if (info.interfaceName.isNotBlank()) SmallTag(info.interfaceName)
                    if (info.effectiveHasV4) {
                        val v4Lbl = if (info.v4Reachable == true) "IPv4 ✓" else "IPv4"
                        AccentTag(v4Lbl, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                    if (info.effectiveHasV6) {
                        val v6Lbl = if (info.v6Reachable == true) "IPv6 ✓" else "IPv6"
                        AccentTag(v6Lbl, MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
                    }
                    if (extraTag != null) SmallTag(extraTag)
                    LinkBadge(info, isCellular)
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

                val localIp = listOf(info.localIpv4, shortIpv6(info.localIpv6))
                    .filter { it.isNotBlank() }.joinToString("  /  ").ifEmpty { "获取中" }
                val publicIp = when {
                    info.probingPublicIp -> "探测中…"
                    info.publicIp.isBlank() -> "待检测"
                    else -> info.publicIp
                }
                val showRegion = !info.probingPublicIp && info.publicIp.isNotBlank() && info.publicIp != "探测失败"
                val dnsText = overrideDnsLabel ?: info.dnsServers.take(2).joinToString(", ").ifEmpty { "自动回退" }
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    LinkDetail("公网", publicIp, if (showRegion) info.publicRegion else "", showRegion)
                    LinkDetail("本机", localIp, "")
                    LinkDetail("DNS", dnsText)
                }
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
private fun ProxyExitRow(node: BoundNodeLabel, health: ProxyHealthUi?, onOpenNodes: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val failed = health?.status == "UNHEALTHY" && !health.manualSample
    val measured = health?.exitChecked == true
    var detail by remember(node.healthKey, node.restriction) { mutableStateOf<Int?>(null) }
    detail?.let { ProxyDetails(node, health, it == 1) { detail = null } }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClickLabel = "查看代理节点", onClick = onOpenNodes)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Surface(
            shape = CircleShape,
            color = if (node.wifi) colors.primaryContainer else colors.secondaryContainer,
        ) {
            Icon(
                if (node.wifi) Icons.Rounded.Wifi else Icons.Rounded.SignalCellularAlt,
                contentDescription = if (node.wifi) "Wi-Fi" else "移动数据",
                modifier = Modifier.padding(8.dp).size(18.dp),
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    node.name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (node.restriction != null) V6Notice(node.restriction)
                else Column(Modifier.clickable { detail = 0 }, horizontalAlignment = Alignment.End) {
                    AccentTag(
                        text = health?.let { if (it.manualFailed) liveHealthLabel(it) else healthLabel(it) } ?: "待测",
                        container = when {
                            failed -> colors.errorContainer
                            health?.status == "HEALTHY" -> colors.primaryContainer
                            else -> colors.surfaceContainerHighest
                        },
                        content = when {
                            failed -> colors.onErrorContainer
                            health?.status == "HEALTHY" -> colors.onPrimaryContainer
                            else -> colors.onSurfaceVariant
                        },
                    )
                    health?.latencyAt?.takeIf { it > 0 }?.let { SampleTime(it) }
                }
            }
            if (node.restriction != null) return@Column
            if (health?.manualFailed == true) {
                Text("上次测速失败", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            val addresses = buildList {
                if (measured) {
                    if (health.exitIpv4.isNotBlank()) add("IPv4  " + health.exitIpv4)
                    if (health.exitIpv6.isNotBlank()) add("IPv6  " + shortIpv6(health.exitIpv6))
                }
            }
            Column(Modifier.fillMaxWidth().clickable { detail = 1 }) {
                if (addresses.isEmpty()) {
                    Text(
                        exitStatus(health),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    )
                } else {
                    addresses.forEachIndexed { index, address ->
                        val loc = health?.exitLoc.orEmpty()
                        Text(
                            (if (failed) "上次 " else "") + address + if (index == 0 && loc.isNotBlank()) " · $loc" else "",
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProxyStatusCard(
    proxyEnabled: Boolean,
    nodes: List<BoundNodeLabel>,
    nodeHealth: Map<String, ProxyHealthUi>,
    serviceRunning: Boolean,
    proxyDnsLabel: String,
    canProbe: Boolean,
    onProbeProxies: () -> Unit,
    onOpenNodes: () -> Unit,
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
                        imageVector = Icons.Rounded.Hub,
                        contentDescription = null,
                        tint = if (proxyEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    val hdr = buildString {
                        append("代理出站")
                        if (proxyEnabled) {
                            append(" · ${remember(nodes) { nodes.distinctBy { it.nodeId }.size }} 个节点")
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
                        text = when {
                            !serviceRunning -> "未运行"
                            !proxyEnabled -> "空闲"
                            nodes.isEmpty() -> "不可用"
                            else -> "已绑定"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (proxyEnabled) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }

            if (proxyEnabled && nodes.isNotEmpty()) {
                var expanded by remember(nodes) { mutableStateOf(false) }
                Column(Modifier.fillMaxWidth().animateContentSize(tween(180))) {
                    val visibleRows = if (expanded) nodes else nodes.take(2)
                    visibleRows.forEachIndexed { index, node ->
                        if (index > 0) HorizontalDivider(Modifier.padding(start = 44.dp), color = MaterialTheme.colorScheme.outlineVariant)
                        ProxyExitRow(node, nodeHealth[node.healthKey], onOpenNodes)
                    }
                }
                if (nodes.size > 2) {
                    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (expanded) "收起" else "展开其余 ${nodes.size - 2} 条出站")
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            } else {
                Text(
                    when {
                        !serviceRunning -> "启动后按应用策略加载代理"
                        proxyEnabled -> "代理绑定没有可用节点，请检查节点或策略组"
                        else -> "当前没有生效的代理绑定"
                    },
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
                if (canProbe && proxyEnabled && serviceRunning && nodes.isNotEmpty()) {
                    Text(
                        text = "全部测速",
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
        return "$dbm dBm · $grade"
    }
    if (level != null && level in 0..4) {
        val grade = when (level) {
            4 -> "优"
            3 -> "良"
            2 -> "一般"
            else -> "弱"
        }
        return "$level/4 格 · $grade"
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
    failedPackages: Set<String>,
    clockActive: Boolean,
    uidPeers: Map<String, List<String>>,
    locked: Boolean,
    onUnlock: () -> Unit,
    unlockToEdit: (String) -> Unit,
    pendingEdit: androidx.compose.runtime.MutableState<String?>,
    appsReady: Boolean,
    apps: List<InstalledAppItem>,
    proxyNodes: List<ProxyNodeConfig>,
    proxyGroups: List<ProxyGroupConfig>,
    routingTemplates: List<RoutingPolicyTemplate>,
    probeMinutes: Int,
    refreshingApps: Boolean,
    onRefreshApps: () -> Unit,
    onSaveRule: suspend (String, RoutingPolicyPatch) -> Unit,
    onApplyBatchPatch: suspend (Set<String>, RoutingPolicyPatch) -> Unit,
    onSaveTemplate: suspend (String?, String, AppRoutingRule) -> Unit,
    onDeleteTemplate: suspend (String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val minuteClock = androidx.compose.runtime.produceState(System.currentTimeMillis(), clockActive) {
        while (clockActive) {
            value = System.currentTimeMillis()
            kotlinx.coroutines.delay(60_000L)
        }
    }
    var category by remember { mutableStateOf(AppCategory.ALL) }
    var subfilter by remember { mutableStateOf<AppNetworkPolicy?>(null) }
    var sharedPackage by remember { mutableStateOf<String?>(null) }
    var sessionPackage by remember { mutableStateOf<String?>(null) }
    var editingApp by remember { mutableStateOf<InstalledAppItem?>(null) }
    var batchMode by remember { mutableStateOf(false) }
    var selectedPkgs by remember { mutableStateOf<Set<String>>(emptySet()) }
    var batchEditorSelection by remember { mutableStateOf(emptySet<String>()) }
    var templateSelection by remember { mutableStateOf(emptySet<String>()) }
    var managingTemplates by remember { mutableStateOf(false) }

    LaunchedEffect(apps) {
        // Only prune packages gone from the full list, never from a search or a category.
        val present = apps.mapTo(hashSetOf()) { it.packageName }
        selectedPkgs = selectedPkgs.intersect(present)
        if (!present.containsAll(batchEditorSelection)) batchEditorSelection = emptySet()
        if (!present.containsAll(templateSelection)) templateSelection = emptySet()
        editingApp?.let { if (it.packageName !in present) editingApp = null }
    }
    val referenceNames = remember(proxyNodes, proxyGroups) {
        proxyNodes.associate { it.id to it.name } + proxyGroups.associate { it.refId to it.name }
    }
    val context = LocalContext.current
    val displayPrefs = remember(context) { context.getSharedPreferences("policy_display", 0) }
    var mode by remember { mutableStateOf(AppListMode.entries.firstOrNull {
        it.name == displayPrefs.getString("mode", null)
    } ?: AppListMode.FULL) }
    val folds = remember(mode, category, subfilter, query) { mutableStateMapOf<AppRoutingRule, Boolean>() }
    LaunchedEffect(locked) {
        if (locked) {
            selectedPkgs = emptySet()
            batchMode = false
            templateSelection = emptySet()
            batchEditorSelection = emptySet()
        }
    }
    val filtered = remember(apps, query, category, subfilter) {
        val term = query.trim()
        apps.filter { app ->
            val matchFilter = (category == AppCategory.ALL || app.policy.category() == category) &&
                (subfilter == null || app.policy == subfilter)
            val matchQuery = term.isEmpty() ||
                app.label.contains(term, ignoreCase = true) ||
                app.packageName.contains(term, ignoreCase = true)
            matchFilter && matchQuery
        }
    }
    val sections = remember(filtered, mode) { groupApps(filtered, mode) }
    fun isOpen(group: AppRoutingRule, count: Int) =
        folds[group] ?: (query.isNotBlank() || sections.size == 1 || count <= 5)
    val motions = buildMap {
        for ((group, members) in sections) if (group != null) {
            put(group, androidx.compose.runtime.key(group) { sectionMotion(isOpen(group, members.size), members.size) })
        }
    }
    val visibleIds = remember(filtered) { filtered.mapTo(HashSet()) { it.packageName } }
    val hiddenSelection = selectedPkgs.count { it !in visibleIds }

    fun finishBatch() {
        selectedPkgs = emptySet()
        batchMode = false
    }

    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
        ) {
            IconButton(enabled = !locked, onClick = { if (batchMode) finishBatch() else batchMode = true }) {
                Icon(Icons.Rounded.Checklist,
                    contentDescription = if (batchMode) "退出批量选择" else "批量选择",
                    tint = if (batchMode) colors.primary else colors.onSurfaceVariant)
            }
            TextField(
                value = query,
                onValueChange = { query = it },
                placeholder = {
                    Text("搜索应用或包名", maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Rounded.Close, contentDescription = "清除")
                        }
                    }
                } else null,
                singleLine = true,
                shape = CircleShape,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = colors.surfaceContainerHigh,
                    unfocusedContainerColor = colors.surfaceContainer,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { managingTemplates = true }) {
                Icon(Icons.Rounded.Layers, contentDescription = "策略模板", tint = colors.onSurfaceVariant)
            }
        }
        Column(Modifier.fillMaxWidth().animateContentSize(tween(205))) {
            if (batchMode) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("已选 ${selectedPkgs.size} 个应用", style = MaterialTheme.typography.labelLarge)
                            if (hiddenSelection > 0) {
                                Text("$hiddenSelection 个不在当前结果", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        val allVisibleSelected = visibleIds.isNotEmpty() && selectedPkgs.containsAll(visibleIds)
                        TextButton(
                            enabled = visibleIds.isNotEmpty(),
                            onClick = {
                                selectedPkgs = if (allVisibleSelected) selectedPkgs - visibleIds else selectedPkgs + visibleIds
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp),
                        ) { Text(if (allVisibleSelected) "取消当前全选" else "全选当前") }
                        TextButton(onClick = { finishBatch() }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                            Text("完成")
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = selectedPkgs.isNotEmpty(),
                            onClick = { batchEditorSelection = selectedPkgs },
                            modifier = Modifier.weight(1f),
                        ) { Text("批量配置") }
                        OutlinedButton(
                            enabled = selectedPkgs.isNotEmpty(),
                            onClick = { templateSelection = selectedPkgs },
                            modifier = Modifier.weight(1f),
                        ) { Text("应用模板") }
                    }
                }
            }
        }

        AppPolicyFilters(
            category = category,
            subfilter = subfilter,
            resultCount = filtered.size,
            mode = mode,
            onMode = {
                mode = it
                if (!locked) displayPrefs.edit { putString("mode", it.name) }
            },
            onCategorySelected = {
                category = it
                subfilter = null
            },
            onSubfilterSelected = { subfilter = it },
        )

        PullToRefreshBox(
            isRefreshing = refreshingApps,
            onRefresh = onRefreshApps,
            modifier = Modifier.fillMaxWidth().weight(1f),
        ) {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 24.dp),
                modifier = Modifier.fillMaxSize().semantics {
                    customActions = listOf(CustomAccessibilityAction("刷新应用列表") {
                        onRefreshApps()
                        true
                    })
                },
            ) {
                sections.forEach { (group, members) ->
                    val motion = group?.let { motions.getValue(it) }
                    val shown = motion?.count ?: members.size
                    if (group != null && motion != null) {
                        val expanded = isOpen(group, members.size)
                        item(key = "section:" + members.first().packageName) {
                            val ids = remember(members) { members.mapTo(hashSetOf()) { it.packageName } }
                            val hints = remember(members, probeMinutes) {
                                members.map { groupHint(it.rule, probeMinutes) }.distinct()
                            }
                            val hint = if (hints.size > 1) "回退设置不同" else hints.firstOrNull()
                            val detail = listOfNotNull("${members.size} 个应用", hint).joinToString(" · ")
                            AppSectionHeader(group, referenceNames, expanded, motion, detail, locked,
                                selectedPkgs.containsAll(ids), toggle = { folds[group] = !expanded },
                                select = {
                                    if (!locked) {
                                        selectedPkgs = selectSection(selectedPkgs, ids)
                                        batchMode = selectedPkgs.isNotEmpty()
                                    }
                                })
                        }
                    }
                    itemsIndexed(members.subList(0, shown), key = { _, app -> app.packageName }) { index, app ->
                        val checked = app.packageName in selectedPkgs
                        val toggleSelection = {
                            selectedPkgs = if (checked) selectedPkgs - app.packageName else selectedPkgs + app.packageName
                        }
                        val summary = remember(app.rule, referenceNames) {
                            summarizeAppPolicy(app.rule, true, referenceNames)
                        }
                        val last = index == shown - 1
                        val card = if (motion == null) Modifier.animateItem() else Modifier.padding(horizontal = 12.dp)
                            .sectionBody(motion, index)
                            .background(colors.surfaceContainerLow)
                        Column(card) {
                            ListItem(
                                headlineContent = {
                                    Text(app.label, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                supportingContent = {
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            app.packageName, style = MaterialTheme.typography.bodySmall,
                                            color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        )
                                        if (app.packageName in failedPackages) Text(
                                            "未能加入 VPN 名单", style = MaterialTheme.typography.labelSmall, color = colors.error,
                                        )
                                        if (app.sharedCount > 1) SharedUidChip(app) {
                                            sharedPackage = app.packageName
                                        }
                                        if (group == null) PolicyPills(app.policy, summary)
                                        if (app.policy != AppNetworkPolicy.SYSTEM_DEFAULT) AppLiveTrafficLine(uid = app.uid, clock = minuteClock)
                                    }
                                },
                                leadingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (batchMode) Checkbox(checked = checked, onCheckedChange = { toggleSelection() })
                                        InstalledAppIcon(packageName = app.packageName, label = app.label, size = 40.dp)
                                    }
                                },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                modifier = Modifier.clickable {
                                    when {
                                        locked || !batchMode -> {
                                            sessionPackage = app.packageName
                                        }
                                        checked -> batchEditorSelection = selectedPkgs
                                        else -> toggleSelection()
                                    }
                                },
                            )
                            if (!last) HorizontalDivider(
                                modifier = Modifier.padding(start = if (batchMode) 120.dp else 72.dp, end = 16.dp),
                                color = colors.outlineVariant.copy(alpha = 0.55f),
                            )
                        }
                    }
                }
            }
        }
    }

    sharedPackage?.let { pkg ->
        val current = apps.firstOrNull { it.packageName == pkg }
        val group = uidPeers[pkg].orEmpty()
        if (current != null && group.size > 1) {
            SharedUidSheet(current, group) { sharedPackage = null }
        } else {
            LaunchedEffect(pkg) { sharedPackage = null }
        }
    }

    LaunchedEffect(locked, appsReady, pendingEdit.value) {
        val pkg = pendingEdit.value ?: return@LaunchedEffect
        if (!locked && appsReady) {
            pendingEdit.value = null
            editingApp = apps.firstOrNull { it.packageName == pkg }
        }
    }
    sessionPackage?.let { pkg ->
        val app = apps.firstOrNull { it.packageName == pkg }
        if (app == null) {
            LaunchedEffect(pkg) { sessionPackage = null }
        } else {
            AppSessionSheet(app, referenceNames, locked, { sessionPackage = null }, {
                if (locked) {
                    unlockToEdit(pkg)
                } else {
                    editingApp = app
                    sessionPackage = null
                }
            })
        }
    }
    if (locked) {
        editingApp?.let { app ->
            LockedRules(app.label, listOf(app.packageName to app.rule), referenceNames, probeMinutes, false, onUnlock) { editingApp = null }
        }
        if (managingTemplates) {
            LockedRules("策略模板", routingTemplates.map { it.name to it.rule }, referenceNames, probeMinutes, true, onUnlock) {
                managingTemplates = false
            }
        }
        return
    }
    editingApp?.let { app ->
        RoutingRuleEditor(
            probeMinutes = probeMinutes,
            title = app.label,
            subtitle = "${app.packageName} · UID ${app.uid}",
            initial = RoutingPolicyPatch.fromRule(app.rule),
            confirmLabel = "保存策略",
            nodes = proxyNodes,
            groups = proxyGroups,
            onDismiss = { editingApp = null },
            onConfirm = { patch, _ ->
                onSaveRule(app.packageName, patch.forAppSave(app.sharedCount > 1))
                editingApp = null
            },
        )
    }

    if (batchEditorSelection.isNotEmpty()) {
        val targets = batchEditorSelection
        val hidden = targets.count { it !in visibleIds }
        val rules = remember(targets, apps) {
            apps.filter { it.packageName in targets }.map { it.rule }
        }
        RoutingRuleEditor(
            probeMinutes = probeMinutes,
            title = "批量配置",
            subtitle = if (hidden > 0) "已选 ${targets.size} 个应用，其中 $hidden 个不在当前结果。"
            else "已选 ${targets.size} 个应用",
            initial = rules.commonRuleValues(),
            confirmLabel = "应用至 ${targets.size} 个应用",
            nodes = proxyNodes,
            groups = proxyGroups,
            batch = true,
            onDismiss = { batchEditorSelection = emptySet() },
            onConfirm = { patch, _ ->
                onApplyBatchPatch(targets, patch)
                batchEditorSelection = emptySet()
                finishBatch()
            },
        )
    }

    if (managingTemplates || templateSelection.isNotEmpty()) {
        val targets = templateSelection
        RoutingTemplatesSheet(
            apps = apps,
            probeMinutes = probeMinutes,
            templates = routingTemplates,
            nodes = proxyNodes,
            groups = proxyGroups,
            onDismiss = {
                managingTemplates = false
                templateSelection = emptySet()
            },
            onSave = onSaveTemplate,
            onDelete = onDeleteTemplate,
            selectionCount = targets.size,
            hiddenCount = targets.count { it !in visibleIds },
            onApply = { patch ->
                onApplyBatchPatch(targets, patch)
                templateSelection = emptySet()
                finishBatch()
            },
        )
    }
}

@Composable
private fun AppLiveTrafficLine(uid: Int, clock: androidx.compose.runtime.State<Long>) {
    val uStat by remember(uid) {
        DualRouteVpnService.uiState
            .map { if (it.running) it.stats.uidStats[uid] else null }
            .distinctUntilChanged()
    }.collectAsState(initial = null)
    val stat = uStat ?: return
    if (stat.wifiBytes <= 0 && stat.cellularBytes <= 0 && stat.blockedFlows <= 0) return
    val elapsed = if (stat.lastExitAt > 0) age(stat.lastExitAt, clock.value) else ""
    val liveSummary = buildString {
        append(if (stat.lastExitAt > 0) "最近成功出口 ${sessionExitLabel(stat)} · $elapsed" else sessionExitLabel(stat))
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
        DiagnosticPanel()
        SlidingChoices(LogFilterMode.entries.map { it.labelZh }, filterMode.ordinal,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            filterMode = LogFilterMode.entries[it]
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
    onHideRecent: (Boolean) -> Unit,
    settings: AppSettings,
    onToggleResetFallback: (Boolean) -> Unit,
    onToggleAutoStart: (Boolean) -> Unit,
    onSelectAutoStartDelay: (Int) -> Unit,
    onToggleLanBypass: (Boolean) -> Unit,
    onSelectWifiDns: (WifiDnsMode, String) -> Unit,
    onToggleProxyIpv6: (Boolean) -> Unit,
    onSelectProxyDns: (ProxyDnsMode, String) -> Unit,
    onSelectCellularDns: (CellularDnsMode, String) -> Unit,
    onToggleSystemApps: (Boolean) -> Unit,
    backupControls: @Composable () -> Unit,
    onResetAll: () -> Unit,
) {
    val context = LocalContext.current
    var confirmV6 by remember { mutableStateOf(false) }
    if (confirmV6 && !settings.proxyIpv6Enabled) {
        AlertDialog(
            onDismissRequest = { confirmV6 = false },
            title = { Text("开启代理 IPv6？") },
            text = { Text("请确认节点入口、代理服务器和出口网络都支持 IPv6，否则部分连接可能失败。开启后，代理连接、DNS 解析和出口检测均可使用 IPv6。Wi-Fi 和移动数据直连不受影响。") },
            confirmButton = { TextButton(onClick = {
                confirmV6 = false
                if (!ConfigLock.locked.value) onToggleProxyIpv6(true)
            }) { Text("确认开启") } },
            dismissButton = { TextButton(onClick = { confirmV6 = false }) { Text("取消") } },
        )
    }
    var showWifiDnsDialog by remember { mutableStateOf(false) }
    var showProxyDnsDialog by remember { mutableStateOf(false) }
    var showCellularDnsDialog by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }
    var showLicensesDialog by remember { mutableStateOf(false) }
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
        item { NetworkOptions() }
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
                        title = "回切时重置旧连接",
                        subtitle = "首选网络或代理稳定恢复且出站可用后，主动断开备用出口上的旧连接",
                        checked = settings.resetFallbackOnRecovery,
                        onCheckedChange = onToggleResetFallback,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    SettingSwitchRow(
                        title = "局域网直连",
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
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    SettingSwitchRow(
                        title = "在最近任务中隐藏",
                        subtitle = "仍可从桌面打开。部分系统可能影响后台加锁。",
                        checked = settings.hideRecent,
                        onCheckedChange = onHideRecent,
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
                        note = if (!settings.proxyIpv6Enabled && settings.proxyDnsMode == ProxyDnsMode.CUSTOM &&
                            parseCustomDnsServers(settings.proxyCustomDns).none { ':' !in it }
                        ) "当前没有可用的 IPv4 DNS，请添加 IPv4 地址或开启代理 IPv6"
                        else "经代理隧道远端解析",
                        onClick = { showProxyDnsDialog = true },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    SettingSwitchRow(
                        title = "代理 IPv6",
                        subtitle = "关闭时，节点解析、代理连接与检测仅用 IPv4。Wi-Fi 和移动数据直连不受影响。",
                        checked = settings.proxyIpv6Enabled,
                        onCheckedChange = { if (com.dualroute.app.model.confirmProxyV6(settings.proxyIpv6Enabled, it, ConfigLock.locked.value)) {
                                confirmV6 = true
                            } else if (!it && !ConfigLock.locked.value) onToggleProxyIpv6(false) },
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
                                shape = menuShape, shadowElevation = 3.dp,
                                expanded = delayMenuExpanded,
                                onDismissRequest = { delayMenuExpanded = false },
                            ) {
                                PolicyStore.AUTO_START_DELAY_OPTIONS_SEC.forEach { sec ->
                                    DropdownMenuItem(
                                        text = { Text(delayLabel(sec)) }, modifier = Modifier.menuChoice(settings.autoStartDelaySec == sec),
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
                                        data = "package:${context.packageName}".toUri()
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
                    backupControls()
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
                        "• miekg/dns — BSD 3-Clause\n" +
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
                        "节点、订阅和策略组在本机加密保存。规则和设置保存在应用私有目录，请勿在检测网址中填写密钥。",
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

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text("确认重置全部规则？") },
            text = { Text("所有已配置的应用策略都将恢复为「系统默认」，运行中需重启路由生效。") },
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
        modifier = Modifier.fillMaxWidth().toggleable(checked, role = androidx.compose.ui.semantics.Role.Switch, onValueChange = onCheckedChange).padding(vertical = 6.dp),
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null)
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
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (selectedKey == opt.key) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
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

internal fun exitLabelZh(code: String): String = when (code) {
    "WIFI" -> "Wi-Fi"
    "WIFI_PROXY" -> "Wi-Fi·代理"
    "CELLULAR" -> "数据"
    "CELLULAR_PROXY" -> "数据·代理"
    "OTHER" -> "其他"
    "DENY" -> "阻断"
    "ERR" -> "异常"
    else -> code
}

internal fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(java.util.Locale.getDefault(), "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(java.util.Locale.getDefault(), "%.2f MB", mb)
    return String.format(java.util.Locale.getDefault(), "%.2f GB", mb / 1024.0)
}
