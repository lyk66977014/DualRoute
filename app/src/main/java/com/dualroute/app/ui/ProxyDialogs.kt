package com.dualroute.app.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderSpecial
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RssFeed
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.UnfoldLess
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dualroute.app.model.DEFAULT_URL_TEST_INTERVAL_SEC
import com.dualroute.app.model.DEFAULT_URL_TEST_TOLERANCE_MS
import com.dualroute.app.model.DEFAULT_URL_TEST_URL
import com.dualroute.app.model.OutboundRef
import com.dualroute.app.model.OutboundType
import com.dualroute.app.model.ProxyGroupConfig
import com.dualroute.app.model.ProxyGroupMode
import com.dualroute.app.model.ProxyHealthUi
import com.dualroute.app.model.ProxyNodeConfig
import com.dualroute.app.model.ProxyProtocol
import com.dualroute.app.model.SubscriptionConfig
import com.dualroute.app.model.URL_TEST_INTERVAL_OPTIONS
import com.dualroute.app.model.URL_TEST_URL_PRESETS
import com.dualroute.app.model.compileAliasRegex
import com.dualroute.app.model.resolveGroupNodeIds
import com.dualroute.app.vpn.DualRouteVpnService
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private data class NodeSubscriptionSection(
    val key: String,
    val title: String,
    val nodes: List<ProxyNodeConfig>,
    val subscription: SubscriptionConfig?,
)

private fun formatBytesShort(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val gb = bytes / (1024.0 * 1024.0 * 1024.0)
    if (gb >= 1.0) return String.format(Locale.US, "%.1f GB", gb)
    val mb = bytes / (1024.0 * 1024.0)
    if (mb >= 1.0) return String.format(Locale.US, "%.0f MB", mb)
    return "${bytes / 1024} KB"
}

@Composable
fun NodesScreen(
    proxyFeatureEnabled: Boolean,
    nodes: List<ProxyNodeConfig>,
    groups: List<ProxyGroupConfig>,
    subscriptions: List<SubscriptionConfig>,
    refreshingSubId: String?,
    onToggleProxyFeature: (Boolean) -> Unit,
    onSaveNode: (ProxyNodeConfig) -> Unit,
    onDeleteNode: (String) -> Unit,
    onSaveGroup: (ProxyGroupConfig) -> Unit,
    onDeleteGroup: (String) -> Unit,
    onImportRawLinks: (String) -> Unit,
    onScanQr: () -> Unit,
    onSaveSubscription: (SubscriptionConfig) -> Unit,
    onRefreshSubscription: (SubscriptionConfig) -> Unit,
    onDeleteSubscription: (String) -> Unit,
    onProbeGroup: (ProxyGroupConfig) -> Unit,
    onProbeAll: () -> Unit,
) {
    val context = LocalContext.current
    val runtimePair by remember {
        DualRouteVpnService.uiState
            .map { it.running to it.stats.nodeHealth }
            .distinctUntilChanged()
    }.collectAsState(initial = false to emptyMap())
    val serviceRunning = runtimePair.first
    val nodeHealth = runtimePair.second

    var editingNode by remember { mutableStateOf<ProxyNodeConfig?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var editingGroup by remember { mutableStateOf<ProxyGroupConfig?>(null) }
    var showGroupEditor by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var showSubsDialog by remember { mutableStateOf(false) }
    var sortByLatency by remember { mutableStateOf(false) }
    val expandedSections = remember { mutableStateMapOf<String, Boolean>() }
    val nodeById = remember(nodes) { nodes.associateBy { it.id } }

    val displayNodes = remember(nodes, nodeHealth, sortByLatency) {
        if (!sortByLatency) {
            nodes
        } else {
            nodes.sortedWith(
                compareBy<ProxyNodeConfig>(
                    { n ->
                        if (n.isInfoPlaceholder) {
                            4
                        } else {
                            val h = nodeHealth["WIFI:node:${n.id}"] ?: nodeHealth["CELLULAR:node:${n.id}"]
                            when (h?.status) {
                                "HEALTHY" -> 0
                                "RECOVERING", "DEGRADED" -> 1
                                null -> 2
                                else -> 3
                            }
                        }
                    },
                    { n ->
                        val h = nodeHealth["WIFI:node:${n.id}"] ?: nodeHealth["CELLULAR:node:${n.id}"]
                        if (h != null && h.status == "HEALTHY" && h.latencyMs > 0L) h.latencyMs else Long.MAX_VALUE
                    },
                    { it.name.lowercase() },
                )
            )
        }
    }

    val nodeSections = remember(displayNodes, subscriptions) {
        val subById = subscriptions.associateBy { it.id }
        val grouped = LinkedHashMap<String, MutableList<ProxyNodeConfig>>()
        val sectionTitles = HashMap<String, String>()
        val sectionSubs = HashMap<String, SubscriptionConfig?>()

        // Preserve subscription order first
        for (sub in subscriptions) {
            val k = "sub:${sub.id}"
            sectionTitles[k] = sub.name.ifBlank { "未命名订阅" }
            sectionSubs[k] = sub
        }

        for (n in displayNodes) {
            val key = when {
                n.subscriptionId.isNotBlank() -> "sub:${n.subscriptionId}"
                n.subscriptionName.isNotBlank() -> "subname:${n.subscriptionName}"
                else -> "manual"
            }
            if (key !in sectionTitles) {
                sectionTitles[key] = when {
                    n.subscriptionId.isNotBlank() ->
                        subById[n.subscriptionId]?.name?.ifBlank { n.subscriptionName } ?: n.subscriptionName.ifBlank { "订阅节点" }
                    n.subscriptionName.isNotBlank() -> n.subscriptionName
                    else -> "手动添加 / 导入节点"
                }
                sectionSubs[key] = subById[n.subscriptionId]
            }
            grouped.getOrPut(key) { mutableListOf() }.add(n)
        }

        val orderedKeys = buildList {
            for (sub in subscriptions) {
                val k = "sub:${sub.id}"
                if (k in grouped) add(k)
            }
            for (k in grouped.keys) {
                if (k !in this && k != "manual") add(k)
            }
            if ("manual" in grouped) add("manual")
        }

        orderedKeys.map { k ->
            NodeSubscriptionSection(
                key = k,
                title = sectionTitles[k] ?: "节点分组",
                nodes = grouped[k].orEmpty(),
                subscription = sectionSubs[k],
            )
        }
    }

    val defaultExpanded = nodeSections.size <= 1
    val anyExpanded = nodeSections.any { expandedSections[it.key] ?: defaultExpanded }

    LazyColumn(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        // Master Switch Card
        item(key = "proxy_master_card") {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                "启用代理出站功能",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "默认关闭，零额外开销；开启后可为每个应用单独给 Wi-Fi 或移动数据绑定代理节点（如 Telegram：Wi-Fi+代理 ↔ 漫游直连）。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = proxyFeatureEnabled, onCheckedChange = onToggleProxyFeature)
                    }
                    Text(
                        "支持 VLESS+REALITY / Hysteria2 / Shadowsocks / Trojan / VMess / SOCKS5 / HTTP；凭据与订阅地址均经 Tink + Keystore (AES256-GCM) 加密存储。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (proxyFeatureEnabled) {
            // Quick import bar
            item(key = "quick_import_row") {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    FilledTonalButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                            if (clip.isNotBlank()) {
                                onImportRawLinks(clip)
                            } else {
                                showImportDialog = true
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("剪贴板", maxLines = 1)
                    }
                    FilledTonalButton(
                        onClick = onScanQr,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("扫码", maxLines = 1)
                    }
                    FilledTonalButton(
                        onClick = { showSubsDialog = true },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.RssFeed, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (subscriptions.isEmpty()) "订阅" else "订阅(${subscriptions.size})", maxLines = 1)
                    }
                }
            }

            // Proxy Groups section
            item(key = "groups_header") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                ) {
                    Text(
                        "策略组 (${groups.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FilledTonalButton(
                        onClick = {
                            editingGroup = null
                            showGroupEditor = true
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("新建策略组")
                    }
                }
            }

            if (groups.isEmpty()) {
                item(key = "groups_hint") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "可创建「最低延迟 (URLTest)」或「故障转移 (主备)」策略组，支持多选订阅分组、别名正则过滤与切换容差，供多应用共享绑定。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }
            } else {
                items(groups, key = { "grp_${it.id}" }) { grp ->
                    val resolvedIds = remember(grp, nodes, nodeHealth) {
                        resolveGroupNodeIds(grp, nodes, nodeHealth)
                    }
                    val topNode = resolvedIds.firstOrNull()?.let { nodeById[it] }
                    val topH = topNode?.let { nodeHealth["WIFI:node:${it.id}"] ?: nodeHealth["CELLULAR:node:${it.id}"] }
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Icon(
                                Icons.Rounded.FolderSpecial,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        grp.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                    ) {
                                        Text(
                                            grp.mode.labelZh,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                        )
                                    }
                                }
                                val summary = if (topNode != null) {
                                    val lat = topH?.let { " (${healthLabel(it)})" } ?: ""
                                    "首选：${topNode.name}$lat · 共 ${resolvedIds.size} 节点"
                                } else {
                                    "当前无匹配节点（请检查订阅或正则）"
                                }
                                Text(
                                    summary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (grp.mode == ProxyGroupMode.URL_TEST) {
                                    val intLabel = if (grp.intervalSec > 0) "每 ${grp.intervalSec / 60} 分钟" else "仅手动"
                                    val srcLabel = if (grp.useManualNodes) {
                                        "手动 ${grp.nodeIds.size} 节点"
                                    } else {
                                        val subTxt = if (grp.subscriptionIds.isEmpty()) "全部订阅" else "${grp.subscriptionIds.size} 个订阅"
                                        if (grp.aliasRegex.isNotBlank()) "$subTxt · 正则" else subTxt
                                    }
                                    Text(
                                        "$srcLabel · 容差 ${grp.toleranceMs}ms · $intLabel",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (serviceRunning) {
                                IconButton(
                                    onClick = { onProbeGroup(grp) },
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Icon(
                                        Icons.Rounded.Refresh,
                                        contentDescription = "测本组节点",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            IconButton(
                                onClick = {
                                    editingGroup = grp
                                    showGroupEditor = true
                                },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(Icons.Rounded.Edit, contentDescription = "编辑策略组", modifier = Modifier.size(18.dp))
                            }
                            IconButton(
                                onClick = { onDeleteGroup(grp.id) },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.DeleteOutline,
                                    contentDescription = "删除策略组",
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }

            // Action header row
            item(key = "nodes_header") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                    ) {
                        Text(
                            "本地节点 (${nodes.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(
                                onClick = { showImportDialog = true },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("粘贴链接")
                            }
                            FilledTonalButton(
                                onClick = {
                                    editingNode = null
                                    showEditor = true
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("添加")
                            }
                        }
                    }
                    if (nodes.isNotEmpty()) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (serviceRunning) {
                                OutlinedButton(
                                    onClick = onProbeAll,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                ) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("测延迟")
                                }
                            }
                            FilterChip(
                                selected = sortByLatency,
                                onClick = { sortByLatency = !sortByLatency },
                                leadingIcon = {
                                    Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = null, modifier = Modifier.size(16.dp))
                                },
                                label = { Text("按延迟排序") },
                            )
                            if (nodeSections.size > 1) {
                                FilterChip(
                                    selected = anyExpanded,
                                    onClick = {
                                        val target = !anyExpanded
                                        for (sec in nodeSections) {
                                            expandedSections[sec.key] = target
                                        }
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = if (anyExpanded) Icons.Rounded.UnfoldLess else Icons.Rounded.UnfoldMore,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    },
                                    label = { Text(if (anyExpanded) "全部收起" else "全部展开") },
                                )
                            }
                        }
                    }
                }
            }

            if (nodes.isEmpty()) {
                item(key = "nodes_empty") {
                    Card(
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
                        ) {
                            Icon(
                                Icons.Rounded.Hub,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(36.dp),
                            )
                            Text(
                                "暂无代理节点",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "可直接点上方「剪贴板 / 扫码 / 订阅」批量导入 vless://、hy2://、ss://、trojan://、vmess:// 节点，或手动添加。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(2.dp))
                            Button(
                                onClick = {
                                    editingNode = null
                                    showEditor = true
                                },
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("添加第一个节点")
                            }
                        }
                    }
                }
            } else {
                nodeSections.forEach { section ->
                    val isExpanded = expandedSections[section.key] ?: defaultExpanded
                    val healthyCount = section.nodes.count { n ->
                        val h = nodeHealth["WIFI:node:${n.id}"] ?: nodeHealth["CELLULAR:node:${n.id}"]
                        h?.status == "HEALTHY"
                    }
                    item(key = "sec_hdr_${section.key}") {
                        Card(
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isExpanded) {
                                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainer
                                },
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .clickable { expandedSections[section.key] = !isExpanded },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                    ) {
                                        Icon(
                                            imageVector = if (section.key == "manual") Icons.Rounded.Hub else Icons.Rounded.RssFeed,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(7.dp).size(18.dp),
                                        )
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column {
                                        Text(
                                            text = section.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        val subMeta = buildString {
                                            append("${section.nodes.size} 个节点")
                                            if (healthyCount > 0) append(" · 正常 $healthyCount")
                                            val sub = section.subscription
                                            if (sub != null && sub.totalBytes > 0L) {
                                                val used = sub.uploadBytes + sub.downloadBytes
                                                append(" · 已用 ${formatBytesShort(used)}/${formatBytesShort(sub.totalBytes)}")
                                            }
                                        }
                                        Text(
                                            text = subMeta,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    ) {
                                        Text(
                                            text = "${section.nodes.size}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        )
                                    }
                                    Icon(
                                        imageVector = if (isExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                        contentDescription = if (isExpanded) "收起" else "展开",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    if (isExpanded) {
                        items(section.nodes, key = { it.id }) { node ->
                            val wifiH = nodeHealth["WIFI:node:${node.id}"]
                            val cellH = nodeHealth["CELLULAR:node:${node.id}"]
                            Card(
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 6.dp),
                            ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(16.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(
                                    Icons.Rounded.Hub,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(22.dp),
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            node.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                        ) {
                                            Text(
                                                node.protocolBadgeZh,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(2.dp))
                                    val detailMeta = buildString {
                                        if (node.isInfoPlaceholder) {
                                            append("订阅提示项")
                                        } else {
                                            append(node.maskedEndpoint)
                                            if (node.protocol != ProxyProtocol.HTTP && node.udpEnabled) {
                                                append(" · UDP+TCP")
                                            } else {
                                                append(" · 仅TCP")
                                            }
                                        }
                                        if (node.subscriptionName.isNotBlank()) {
                                            append(" · 订阅:${node.subscriptionName}")
                                        } else if (node.protocol == ProxyProtocol.VLESS && node.flow.isNotBlank()) {
                                            append(" · ${node.flow}")
                                        } else if (node.protocol == ProxyProtocol.HYSTERIA2 && node.hy2Obfs.isNotBlank()) {
                                            append(" · ${node.hy2Obfs}")
                                        } else if (node.protocol == ProxyProtocol.SHADOWSOCKS && node.encryption.isNotBlank()) {
                                            append(" · ${node.encryption}")
                                        }
                                    }
                                    Text(
                                        detailMeta,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        editingNode = node
                                        showEditor = true
                                    },
                                ) {
                                    Icon(Icons.Rounded.Edit, contentDescription = "编辑", modifier = Modifier.size(20.dp))
                                }
                                IconButton(
                                    onClick = { onDeleteNode(node.id) },
                                ) {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        contentDescription = "删除",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                            if (wifiH != null || cellH != null) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    wifiH?.let {
                                        val isBad = it.status == "UNHEALTHY"
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = if (isBad) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer,
                                        ) {
                                            Text(
                                                "Wi-Fi · ${healthLabel(it)}",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Medium,
                                                color = if (isBad) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                            )
                                        }
                                    }
                                    cellH?.let {
                                        val isBad = it.status == "UNHEALTHY"
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = if (isBad) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.tertiaryContainer,
                                        ) {
                                            Text(
                                                "数据 · ${healthLabel(it)}",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Medium,
                                                color = if (isBad) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                        }
                    }
                }
            }
        }
    }

    if (showEditor) {
        ProxyNodeEditorDialog(
            initial = editingNode,
            onDismiss = { showEditor = false },
            onSave = { node ->
                onSaveNode(node)
                showEditor = false
            },
        )
    }

    if (showImportDialog) {
        PasteLinksImportDialog(
            onDismiss = { showImportDialog = false },
            onImport = { raw ->
                onImportRawLinks(raw)
                showImportDialog = false
            },
        )
    }

    if (showGroupEditor) {
        ProxyGroupEditorDialog(
            initial = editingGroup,
            nodes = nodes,
            subscriptions = subscriptions,
            onDismiss = { showGroupEditor = false },
            onSave = { grp ->
                onSaveGroup(grp)
                showGroupEditor = false
            },
        )
    }

    if (showSubsDialog) {
        SubscriptionManagerDialog(
            subscriptions = subscriptions,
            refreshingSubId = refreshingSubId,
            onDismiss = { showSubsDialog = false },
            onSaveSubscription = onSaveSubscription,
            onRefreshSubscription = onRefreshSubscription,
            onDeleteSubscription = onDeleteSubscription,
        )
    }
}

@Composable
private fun PasteLinksImportDialog(
    onDismiss: () -> Unit,
    onImport: (String) -> Unit,
) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("粘贴分享链接导入") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "支持单条或多行 vless://、hy2://、hysteria2://、ss://、trojan://、vmess://、socks5://、http:// 链接，或 Base64 订阅正文。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text("vless://... 或 hy2://... 或 ss://...") },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = text.isNotBlank(),
                onClick = { onImport(text) },
            ) { Text("导入") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

private val SUBSCRIPTION_UA_PRESETS: List<Pair<String, String>> = listOf(
    "v2rayNG（默认 · Base64 URI）" to "",
    "NekoBox（Clash Meta YAML）" to "NekoBox/Android/1.3.4 (Prefer ClashMeta Format)",
    "husi（sing-box JSON）" to "husi/0.14.0 (200; sing-box 1.11.0)",
    "Exclave" to "Exclave/0.14.0",
    "ClashMeta for Android (CMFA)" to "ClashMetaForAndroid/2.11.5.Meta",
    "FlClash（Clash Meta YAML）" to "FlClash/v0.8.80 clash-verge Platform/android",
    "Shadowrocket（Base64 URI）" to "Shadowrocket/2500",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SubscriptionManagerDialog(
    subscriptions: List<SubscriptionConfig>,
    refreshingSubId: String?,
    onDismiss: () -> Unit,
    onSaveSubscription: (SubscriptionConfig) -> Unit,
    onRefreshSubscription: (SubscriptionConfig) -> Unit,
    onDeleteSubscription: (String) -> Unit,
) {
    var editingSub by remember { mutableStateOf<SubscriptionConfig?>(null) }
    var subName by remember { mutableStateOf("") }
    var subUrl by remember { mutableStateOf("") }
    var subUa by remember { mutableStateOf("") }
    var customUaMode by remember { mutableStateOf(false) }
    var uaExpanded by remember { mutableStateOf(false) }
    val timeFmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()) }

    fun resetForm() {
        editingSub = null
        subName = ""
        subUrl = ""
        subUa = ""
        customUaMode = false
    }

    val uaSummaryText = remember(subUa, customUaMode) {
        if (customUaMode) "自定义 User-Agent"
        else SUBSCRIPTION_UA_PRESETS.firstOrNull { it.second == subUa }?.first ?: "自定义 User-Agent"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("订阅管理 (${subscriptions.size})") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                Text(
                    "订阅地址经 Tink+Keystore 本地加密保存；编辑或刷新订阅自动保留订阅 ID 与节点绑定。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                editingSub?.let { cur ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                "正在编辑：${cur.name}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            TextButton(
                                onClick = { resetForm() },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            ) { Text("取消编辑") }
                        }
                    }
                }
                OutlinedTextField(
                    value = subName,
                    onValueChange = { subName = it },
                    label = { Text("订阅名称") },
                    placeholder = { Text("例如：自建 / 主力机场") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = subUrl,
                    onValueChange = { subUrl = it },
                    label = { Text("订阅链接 (https://...)") },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        autoCorrectEnabled = false,
                    ),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                ExposedDropdownMenuBox(
                    expanded = uaExpanded,
                    onExpandedChange = { uaExpanded = it },
                ) {
                    OutlinedTextField(
                        value = uaSummaryText,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("User-Agent（模拟客户端）") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = uaExpanded) },
                        colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
                        modifier = Modifier
                            .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                            .fillMaxWidth(),
                    )
                    ExposedDropdownMenu(
                        expanded = uaExpanded,
                        onDismissRequest = { uaExpanded = false },
                    ) {
                        SUBSCRIPTION_UA_PRESETS.forEach { (label, uaVal) ->
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(label)
                                        Text(
                                            uaVal.ifBlank { "v2rayNG/1.9.30" },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                },
                                onClick = {
                                    subUa = uaVal
                                    customUaMode = false
                                    uaExpanded = false
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("自定义 User-Agent...") },
                            onClick = {
                                customUaMode = true
                                uaExpanded = false
                            },
                        )
                    }
                }
                if (customUaMode) {
                    OutlinedTextField(
                        value = subUa,
                        onValueChange = { subUa = it },
                        label = { Text("自定义 User-Agent") },
                        placeholder = { Text("例如：v2rayNG/1.9.30") },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Ascii,
                            autoCorrectEnabled = false,
                        ),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                val canSaveSub = subUrl.trim().startsWith("http", ignoreCase = true)
                if (editingSub != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            enabled = canSaveSub,
                            onClick = {
                                val cur = editingSub ?: return@OutlinedButton
                                val updated = cur.copy(
                                    name = subName.trim().ifBlank { cur.name },
                                    url = subUrl.trim(),
                                    userAgent = subUa.trim(),
                                )
                                onSaveSubscription(updated)
                                resetForm()
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f),
                        ) { Text("仅保存") }
                        FilledTonalButton(
                            enabled = canSaveSub,
                            onClick = {
                                val cur = editingSub ?: return@FilledTonalButton
                                val updated = cur.copy(
                                    name = subName.trim().ifBlank { cur.name },
                                    url = subUrl.trim(),
                                    userAgent = subUa.trim(),
                                )
                                onSaveSubscription(updated)
                                onRefreshSubscription(updated)
                                resetForm()
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1.3f),
                        ) { Text("保存并刷新") }
                    }
                } else {
                    FilledTonalButton(
                        enabled = canSaveSub,
                        onClick = {
                            val sub = SubscriptionConfig(
                                id = UUID.randomUUID().toString().take(8),
                                name = subName.trim().ifBlank { "订阅 ${subscriptions.size + 1}" },
                                url = subUrl.trim(),
                                userAgent = subUa.trim(),
                            )
                            onSaveSubscription(sub)
                            onRefreshSubscription(sub)
                            resetForm()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("保存并拉取订阅")
                    }
                }

                if (subscriptions.isNotEmpty()) {
                    HorizontalDivider()
                    subscriptions.forEach { sub ->
                        val isRefreshing = refreshingSubId == sub.id
                        val isBeingEdited = editingSub?.id == sub.id
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isBeingEdited) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                            else MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(sub.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                    val timeStr = if (sub.lastUpdatedAt > 0L) timeFmt.format(Date(sub.lastUpdatedAt)) else "未拉取"
                                    val uaNote = if (sub.userAgent.isNotBlank()) " · UA:${sub.userAgent.substringBefore("/")}" else ""
                                    Text(
                                        "${sub.nodeCount} 节点 · $timeStr$uaNote",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (sub.hasUsageInfo()) {
                                        val usageParts = buildList {
                                            if (sub.totalBytes > 0L) {
                                                val used = (sub.uploadBytes.coerceAtLeast(0L) + sub.downloadBytes.coerceAtLeast(0L))
                                                add("流量 ${formatSubBytes(used)} / ${formatSubBytes(sub.totalBytes)}")
                                            }
                                            if (sub.expireEpochSec > 0L) {
                                                add("到期 ${dateFmt.format(Date(sub.expireEpochSec * 1000L))}")
                                            }
                                        }
                                        if (usageParts.isNotEmpty()) {
                                            Text(
                                                usageParts.joinToString(" · "),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                }
                                TextButton(
                                    enabled = !isRefreshing,
                                    onClick = { onRefreshSubscription(sub) },
                                    contentPadding = PaddingValues(horizontal = 6.dp),
                                ) {
                                    Text(if (isRefreshing) "更新中..." else "更新")
                                }
                                IconButton(
                                    onClick = {
                                        editingSub = sub
                                        subName = sub.name
                                        subUrl = sub.url
                                        subUa = sub.userAgent
                                        customUaMode = sub.userAgent.isNotBlank() &&
                                            SUBSCRIPTION_UA_PRESETS.none { it.second == sub.userAgent }
                                    },
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    Icon(
                                        Icons.Rounded.Edit,
                                        contentDescription = "编辑订阅",
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        if (editingSub?.id == sub.id) resetForm()
                                        onDeleteSubscription(sub.id)
                                    },
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        contentDescription = "删除订阅",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("完成") }
        },
    )
}

@Composable
private fun ProxyNodeEditorDialog(
    initial: ProxyNodeConfig?,
    onDismiss: () -> Unit,
    onSave: (ProxyNodeConfig) -> Unit,
) {
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var protocol by remember { mutableStateOf(initial?.protocol ?: ProxyProtocol.VLESS) }
    var host by remember { mutableStateOf(initial?.host.orEmpty()) }
    var portStr by remember { mutableStateOf(initial?.port?.toString() ?: "443") }
    var username by remember { mutableStateOf(initial?.username.orEmpty()) }
    var password by remember { mutableStateOf(initial?.password.orEmpty()) }
    var udpEnabled by remember { mutableStateOf(initial?.udpEnabled ?: true) }
    var showPwd by remember { mutableStateOf(false) }

    // V0.6 Xray-core fields
    var uuid by remember { mutableStateOf(initial?.uuid.orEmpty()) }
    var flow by remember { mutableStateOf(initial?.flow.orEmpty()) }
    var encryption by remember {
        mutableStateOf(
            initial?.encryption?.ifBlank { null }
                ?: when (protocol) {
                    ProxyProtocol.SHADOWSOCKS -> "aes-256-gcm"
                    ProxyProtocol.VMESS -> "auto"
                    else -> "none"
                }
        )
    }
    var network by remember { mutableStateOf(initial?.network?.ifBlank { "tcp" } ?: "tcp") }
    var security by remember {
        mutableStateOf(
            initial?.security?.ifBlank { null }
                ?: when (protocol) {
                    ProxyProtocol.VLESS -> "reality"
                    ProxyProtocol.HYSTERIA2, ProxyProtocol.TROJAN -> "tls"
                    else -> "none"
                }
        )
    }
    var sni by remember { mutableStateOf(initial?.sni.orEmpty()) }
    var fingerprint by remember { mutableStateOf(initial?.fingerprint?.ifBlank { if (security == "reality") "chrome" else "" } ?: "") }
    var publicKey by remember { mutableStateOf(initial?.publicKey.orEmpty()) }
    var shortId by remember { mutableStateOf(initial?.shortId.orEmpty()) }
    var spiderX by remember { mutableStateOf(initial?.spiderX.orEmpty()) }
    var allowInsecure by remember { mutableStateOf(initial?.allowInsecure ?: false) }
    var pinSha256 by remember { mutableStateOf(initial?.pinSha256.orEmpty()) }
    var transportHost by remember { mutableStateOf(initial?.transportHost.orEmpty()) }
    var transportPath by remember { mutableStateOf(initial?.transportPath.orEmpty()) }
    var transportMode by remember { mutableStateOf(initial?.transportMode.orEmpty()) }
    var hy2Obfs by remember { mutableStateOf(initial?.hy2Obfs.orEmpty()) }
    var hy2ObfsPassword by remember { mutableStateOf(initial?.hy2ObfsPassword.orEmpty()) }
    var hy2Ports by remember { mutableStateOf(initial?.hy2Ports.orEmpty()) }

    val port = portStr.toIntOrNull()
    val protoSpecificValid = when (protocol) {
        ProxyProtocol.VLESS, ProxyProtocol.VMESS -> uuid.isNotBlank()
        ProxyProtocol.SHADOWSOCKS -> encryption.isNotBlank() && password.isNotBlank()
        ProxyProtocol.TROJAN -> password.isNotBlank()
        else -> true
    }
    val valid = host.isNotBlank() && port != null && port in 1..65535 && protoSpecificValid

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "添加代理节点" else "编辑代理节点") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                ) {
                    ProxyProtocol.entries.forEach { p ->
                        FilterChip(
                            selected = protocol == p,
                            onClick = {
                                protocol = p
                                udpEnabled = p.supportsUdpDefault
                                when (p) {
                                    ProxyProtocol.VLESS -> {
                                        if (security == "none") security = "reality"
                                        if (encryption.isBlank() || encryption == "auto") encryption = "none"
                                        if (portStr == "10808") portStr = "443"
                                    }
                                    ProxyProtocol.HYSTERIA2 -> {
                                        security = "tls"
                                        network = "hysteria"
                                        if (portStr == "10808") portStr = "443"
                                    }
                                    ProxyProtocol.SHADOWSOCKS -> {
                                        security = "none"
                                        if (encryption.isBlank() || encryption == "none" || encryption == "auto") {
                                            encryption = "aes-256-gcm"
                                        }
                                    }
                                    ProxyProtocol.TROJAN -> {
                                        security = "tls"
                                        if (portStr == "10808") portStr = "443"
                                    }
                                    ProxyProtocol.VMESS -> {
                                        if (encryption.isBlank() || encryption == "none") encryption = "auto"
                                    }
                                    ProxyProtocol.SOCKS5 -> {
                                        if (portStr == "443") portStr = "10808"
                                    }
                                    ProxyProtocol.HTTP -> {
                                        udpEnabled = false
                                    }
                                }
                            },
                            label = { Text(p.labelZh) },
                        )
                    }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("节点备注名") },
                    placeholder = { Text("例如：新加坡 REALITY / 香港 Hy2") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = host,
                        onValueChange = { host = it },
                        label = { Text("服务器地址") },
                        placeholder = { Text("IP 或域名") },
                        singleLine = true,
                        modifier = Modifier.weight(1.7f),
                    )
                    OutlinedTextField(
                        value = portStr,
                        onValueChange = { portStr = it.filter { ch -> ch.isDigit() } },
                        label = { Text("端口") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                }

                // Protocol-specific credential fields
                when (protocol) {
                    ProxyProtocol.VLESS -> {
                        OutlinedTextField(
                            value = uuid,
                            onValueChange = { uuid = it },
                            label = { Text("UUID") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = flow,
                                onValueChange = { flow = it },
                                label = { Text("Flow (可选)") },
                                placeholder = { Text("xtls-rprx-vision") },
                                singleLine = true,
                                modifier = Modifier.weight(1.3f),
                            )
                            OutlinedTextField(
                                value = network,
                                onValueChange = { network = it },
                                label = { Text("传输") },
                                placeholder = { Text("tcp/ws/grpc/xhttp") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("reality", "tls", "none").forEach { s ->
                                FilterChip(
                                    selected = security.equals(s, ignoreCase = true),
                                    onClick = {
                                        security = s
                                        if (s == "reality" && fingerprint.isBlank()) fingerprint = "chrome"
                                    },
                                    label = { Text(s.uppercase()) },
                                )
                            }
                        }
                        if (security.equals("reality", ignoreCase = true) || security.equals("tls", ignoreCase = true)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                OutlinedTextField(
                                    value = sni,
                                    onValueChange = { sni = it },
                                    label = { Text("SNI") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1.4f),
                                )
                                OutlinedTextField(
                                    value = fingerprint,
                                    onValueChange = { fingerprint = it },
                                    label = { Text("指纹 fp") },
                                    placeholder = { Text("chrome") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        if (security.equals("reality", ignoreCase = true)) {
                            OutlinedTextField(
                                value = publicKey,
                                onValueChange = { publicKey = it },
                                label = { Text("REALITY PublicKey (pbk)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                OutlinedTextField(
                                    value = shortId,
                                    onValueChange = { shortId = it },
                                    label = { Text("ShortId (sid)") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedTextField(
                                    value = spiderX,
                                    onValueChange = { spiderX = it },
                                    label = { Text("SpiderX") },
                                    placeholder = { Text("/") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }

                    ProxyProtocol.HYSTERIA2 -> {
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            label = { Text("认证密码 (auth)") },
                            singleLine = true,
                            visualTransformation = if (showPwd) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { showPwd = !showPwd }) {
                                    Icon(
                                        if (showPwd) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        contentDescription = "显示/隐藏密码",
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = sni,
                                onValueChange = { sni = it },
                                label = { Text("SNI (可选)") },
                                singleLine = true,
                                modifier = Modifier.weight(1.3f),
                            )
                            OutlinedTextField(
                                value = hy2Ports,
                                onValueChange = { hy2Ports = it },
                                label = { Text("端口跳跃（暂不生效）") },
                                placeholder = { Text("20000-40000") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Text(
                            text = "说明：当前版本为规避上游 Xray 端口跳跃崩溃暂仅直连主端口，订阅原有端口跳跃配置会继续保留。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = hy2Obfs,
                                onValueChange = { hy2Obfs = it },
                                label = { Text("混淆 (可选)") },
                                placeholder = { Text("salamander") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedTextField(
                                value = hy2ObfsPassword,
                                onValueChange = { hy2ObfsPassword = it },
                                label = { Text("混淆密码") },
                                singleLine = true,
                                modifier = Modifier.weight(1.2f),
                            )
                        }
                        OutlinedTextField(
                            value = pinSha256,
                            onValueChange = { pinSha256 = it },
                            label = { Text("证书固定 SHA256 (可选)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("跳过证书校验 (insecure=1)", style = MaterialTheme.typography.bodySmall)
                            Switch(checked = allowInsecure, onCheckedChange = { allowInsecure = it })
                        }
                    }

                    ProxyProtocol.SHADOWSOCKS -> {
                        OutlinedTextField(
                            value = encryption,
                            onValueChange = { encryption = it },
                            label = { Text("加密方式 (AEAD / SS2022)") },
                            placeholder = { Text("aes-256-gcm / 2022-blake3-aes-128-gcm") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            label = { Text("密码 / SS2022 密钥") },
                            singleLine = true,
                            visualTransformation = if (showPwd) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { showPwd = !showPwd }) {
                                    Icon(
                                        if (showPwd) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        contentDescription = "显示/隐藏密码",
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    ProxyProtocol.TROJAN -> {
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            label = { Text("Trojan 密码") },
                            singleLine = true,
                            visualTransformation = if (showPwd) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { showPwd = !showPwd }) {
                                    Icon(
                                        if (showPwd) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        contentDescription = "显示/隐藏密码",
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = sni,
                                onValueChange = { sni = it },
                                label = { Text("SNI") },
                                singleLine = true,
                                modifier = Modifier.weight(1.3f),
                            )
                            OutlinedTextField(
                                value = network,
                                onValueChange = { network = it },
                                label = { Text("传输") },
                                placeholder = { Text("tcp/ws/grpc") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("跳过证书校验 (insecure=1)", style = MaterialTheme.typography.bodySmall)
                            Switch(checked = allowInsecure, onCheckedChange = { allowInsecure = it })
                        }
                    }

                    ProxyProtocol.VMESS -> {
                        OutlinedTextField(
                            value = uuid,
                            onValueChange = { uuid = it },
                            label = { Text("UUID") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = encryption,
                                onValueChange = { encryption = it },
                                label = { Text("加密") },
                                placeholder = { Text("auto") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedTextField(
                                value = network,
                                onValueChange = { network = it },
                                label = { Text("传输") },
                                placeholder = { Text("tcp/ws/grpc/xhttp") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("none", "tls").forEach { s ->
                                FilterChip(
                                    selected = security.equals(s, ignoreCase = true),
                                    onClick = { security = s },
                                    label = { Text(s.uppercase()) },
                                )
                            }
                        }
                        if (security.equals("tls", ignoreCase = true)) {
                            OutlinedTextField(
                                value = sni,
                                onValueChange = { sni = it },
                                label = { Text("SNI") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("跳过证书校验 (insecure=1)", style = MaterialTheme.typography.bodySmall)
                                Switch(checked = allowInsecure, onCheckedChange = { allowInsecure = it })
                            }
                        }
                    }

                    ProxyProtocol.SOCKS5, ProxyProtocol.HTTP -> {
                        OutlinedTextField(
                            value = username,
                            onValueChange = { username = it },
                            label = { Text("用户名（可选）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            label = { Text("密码（可选）") },
                            singleLine = true,
                            visualTransformation = if (showPwd) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { showPwd = !showPwd }) {
                                    Icon(
                                        if (showPwd) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        contentDescription = "显示/隐藏密码",
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                if (protocol in setOf(ProxyProtocol.VLESS, ProxyProtocol.TROJAN, ProxyProtocol.VMESS) &&
                    network.lowercase() in setOf("ws", "websocket", "grpc", "xhttp", "splithttp", "httpupgrade")
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = transportHost,
                            onValueChange = { transportHost = it },
                            label = { Text("Host / Authority") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = transportPath,
                            onValueChange = { transportPath = it },
                            label = { Text("Path / ServiceName") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (network.equals("xhttp", ignoreCase = true) || network.equals("splithttp", ignoreCase = true)) {
                        OutlinedTextField(
                            value = transportMode,
                            onValueChange = { transportMode = it },
                            label = { Text("XHTTP 模式 (可选)") },
                            placeholder = { Text("auto / packet-up / stream-up") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                if (protocol != ProxyProtocol.HTTP) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("启用 UDP 转发", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "关闭时严格阻断 UDP（绝不偷跑直连）",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = udpEnabled, onCheckedChange = { udpEnabled = it })
                    }
                } else {
                    Text(
                        "提示：HTTP 代理不支持 UDP，开启后 UDP/QUIC 流量将严格阻断迫使回退 TCP。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = {
                    onSave(
                        ProxyNodeConfig(
                            id = initial?.id ?: UUID.randomUUID().toString().take(8),
                            name = name.trim().ifBlank { "${protocol.labelZh} ${host.trim()}" },
                            protocol = protocol,
                            host = host.trim(),
                            port = port!!,
                            username = username,
                            password = password,
                            udpEnabled = protocol != ProxyProtocol.HTTP && udpEnabled,
                            uuid = uuid.trim(),
                            flow = flow.trim(),
                            encryption = encryption.trim(),
                            network = network.trim().ifBlank { "tcp" },
                            security = security.trim().ifBlank { "none" },
                            sni = sni.trim(),
                            fingerprint = fingerprint.trim(),
                            publicKey = publicKey.trim(),
                            shortId = shortId.trim(),
                            spiderX = spiderX.trim(),
                            allowInsecure = allowInsecure,
                            pinSha256 = pinSha256.trim(),
                            transportHost = transportHost.trim(),
                            transportPath = transportPath.trim(),
                            transportMode = transportMode.trim(),
                            hy2Obfs = hy2Obfs.trim(),
                            hy2ObfsPassword = hy2ObfsPassword.trim(),
                            hy2Ports = hy2Ports.trim(),
                            subscriptionId = initial?.subscriptionId.orEmpty(),
                            subscriptionName = initial?.subscriptionName.orEmpty(),
                        )
                    )
                },
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProxyGroupEditorDialog(
    initial: ProxyGroupConfig?,
    nodes: List<ProxyNodeConfig>,
    subscriptions: List<SubscriptionConfig>,
    onDismiss: () -> Unit,
    onSave: (ProxyGroupConfig) -> Unit,
) {
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var mode by remember { mutableStateOf(initial?.mode ?: ProxyGroupMode.URL_TEST) }
    var useManualNodes by remember {
        mutableStateOf(initial?.useManualNodes ?: (initial?.mode == ProxyGroupMode.MANUAL))
    }
    var manualNodeIds by remember { mutableStateOf(initial?.nodeIds.orEmpty()) }
    var selectedSubIds by remember { mutableStateOf(initial?.subscriptionIds.orEmpty().toSet()) }
    var aliasRegex by remember { mutableStateOf(initial?.aliasRegex.orEmpty()) }
    val initUrl = initial?.urlTestUrl?.ifBlank { DEFAULT_URL_TEST_URL } ?: DEFAULT_URL_TEST_URL
    var urlTestUrl by remember { mutableStateOf(initUrl) }
    var customUrlMode by remember {
        mutableStateOf(URL_TEST_URL_PRESETS.none { it.second.equals(initUrl, ignoreCase = true) })
    }
    val initTol = initial?.toleranceMs ?: DEFAULT_URL_TEST_TOLERANCE_MS
    val tolPresets = listOf(0, 50, 100, 200)
    var toleranceText by remember { mutableStateOf(initTol.toString()) }
    var customTolMode by remember { mutableStateOf(initTol !in tolPresets) }
    var intervalSec by remember { mutableStateOf(initial?.intervalSec ?: DEFAULT_URL_TEST_INTERVAL_SEC) }
    var showManualPicker by remember { mutableStateOf(false) }

    var modeExpanded by remember { mutableStateOf(false) }
    var sourceExpanded by remember { mutableStateOf(false) }
    var subExpanded by remember { mutableStateOf(false) }
    var urlExpanded by remember { mutableStateOf(false) }
    var tolExpanded by remember { mutableStateOf(false) }
    var intervalExpanded by remember { mutableStateOf(false) }

    val nodeById = remember(nodes) { nodes.associateBy { it.id } }
    val subById = remember(subscriptions) { subscriptions.associateBy { it.id } }
    val regexCheck = remember(aliasRegex) { compileAliasRegex(aliasRegex) }
    val regexError = regexCheck.second
    val toleranceVal = toleranceText.trim().toIntOrNull()?.coerceIn(0, 5000)

    val previewMatched = remember(mode, useManualNodes, manualNodeIds, selectedSubIds, aliasRegex, nodes) {
        val draft = ProxyGroupConfig(
            id = initial?.id ?: "preview",
            name = name,
            mode = mode,
            useManualNodes = if (mode == ProxyGroupMode.MANUAL) true else useManualNodes,
            nodeIds = manualNodeIds,
            subscriptionIds = selectedSubIds.toList(),
            aliasRegex = aliasRegex,
        )
        resolveGroupNodeIds(draft, nodes, emptyMap(), maxAutoNodes = 500)
            .mapNotNull { nodeById[it] }
    }
    val needsManual = mode == ProxyGroupMode.MANUAL || useManualNodes
    val urlOk = mode != ProxyGroupMode.URL_TEST ||
        (urlTestUrl.trim().startsWith("http://", ignoreCase = true) || urlTestUrl.trim().startsWith("https://", ignoreCase = true))
    val valid = name.trim().isNotEmpty() &&
        (!needsManual || manualNodeIds.isNotEmpty()) &&
        (needsManual || regexError == null) &&
        urlOk &&
        (mode != ProxyGroupMode.URL_TEST || toleranceVal != null)

    val subSummaryText = remember(selectedSubIds, subscriptions) {
        val validPicked = selectedSubIds.mapNotNull { subById[it]?.name }
        when {
            validPicked.isEmpty() -> "全部订阅"
            validPicked.size <= 2 -> validPicked.joinToString("、")
            else -> "${validPicked.take(2).joinToString("、")} 等 ${validPicked.size} 个订阅"
        }
    }
    val urlSummaryText = remember(urlTestUrl, customUrlMode) {
        if (customUrlMode) "自定义网址"
        else URL_TEST_URL_PRESETS.firstOrNull { it.second.equals(urlTestUrl.trim(), ignoreCase = true) }?.first ?: "自定义网址"
    }
    val tolSummaryText = remember(toleranceVal, customTolMode) {
        if (customTolMode) "自定义 (${toleranceVal ?: 0} ms)"
        else when (toleranceVal) {
            0 -> "0 ms（不防抖）"
            50 -> "50 ms（推荐）"
            100 -> "100 ms"
            200 -> "200 ms"
            else -> "${toleranceVal ?: 50} ms"
        }
    }
    val intervalSummaryText = URL_TEST_INTERVAL_OPTIONS.firstOrNull { it.second == intervalSec }?.first
        ?: "每 ${intervalSec / 60} 分钟"

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "新建代理策略组" else "编辑代理策略组") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("策略组名称") },
                    placeholder = { Text("例如：港日新自动选优 / 主力主备") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                // 1. 策略组类型（M3 下拉菜单）
                ExposedDropdownMenuBox(
                    expanded = modeExpanded,
                    onExpandedChange = { modeExpanded = it },
                ) {
                    OutlinedTextField(
                        value = mode.labelZh,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("策略组类型") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = modeExpanded) },
                        colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
                        modifier = Modifier
                            .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                            .fillMaxWidth(),
                    )
                    ExposedDropdownMenu(
                        expanded = modeExpanded,
                        onDismissRequest = { modeExpanded = false },
                    ) {
                        ProxyGroupMode.entries.forEach { m ->
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(m.labelZh, fontWeight = if (m == mode) FontWeight.SemiBold else FontWeight.Normal)
                                        Text(m.descZh, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                },
                                onClick = {
                                    mode = m
                                    if (m == ProxyGroupMode.MANUAL) useManualNodes = true
                                    modeExpanded = false
                                },
                            )
                        }
                    }
                }

                // 2. 节点来源（URLTest 时 M3 下拉菜单）
                if (mode == ProxyGroupMode.URL_TEST) {
                    ExposedDropdownMenuBox(
                        expanded = sourceExpanded,
                        onExpandedChange = { sourceExpanded = it },
                    ) {
                        OutlinedTextField(
                            value = if (useManualNodes) "手动勾选节点" else "按订阅 + 正则筛选",
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("节点来源") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = sourceExpanded) },
                            colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
                            modifier = Modifier
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                .fillMaxWidth(),
                        )
                        ExposedDropdownMenu(
                            expanded = sourceExpanded,
                            onDismissRequest = { sourceExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("按订阅 + 正则筛选") },
                                onClick = {
                                    useManualNodes = false
                                    sourceExpanded = false
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("手动勾选节点") },
                                onClick = {
                                    useManualNodes = true
                                    sourceExpanded = false
                                },
                            )
                        }
                    }
                }

                if (needsManual) {
                    FilledTonalButton(
                        onClick = { showManualPicker = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("选择组内节点 (${manualNodeIds.size})")
                    }
                    manualNodeIds.forEachIndexed { idx, nid ->
                        val n = nodeById[nid] ?: return@forEachIndexed
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                if (mode == ProxyGroupMode.MANUAL) "${if (idx == 0) "主" else "备$idx"} · ${n.name}"
                                else "${idx + 1}. ${n.name}",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (mode == ProxyGroupMode.MANUAL && idx > 0) {
                                IconButton(
                                    onClick = {
                                        val next = manualNodeIds.toMutableList()
                                        val moved = next.removeAt(idx)
                                        next.add(idx - 1, moved)
                                        manualNodeIds = next
                                    },
                                    modifier = Modifier.size(26.dp),
                                ) {
                                    Icon(Icons.Rounded.ArrowUpward, contentDescription = "上移", modifier = Modifier.size(15.dp))
                                }
                            }
                            IconButton(
                                onClick = { manualNodeIds = manualNodeIds.filterNot { it == nid } },
                                modifier = Modifier.size(26.dp),
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = "移除", modifier = Modifier.size(15.dp))
                            }
                        }
                    }
                } else {
                    // 3. 订阅分组（M3 多选下拉菜单）
                    ExposedDropdownMenuBox(
                        expanded = subExpanded,
                        onExpandedChange = { subExpanded = it },
                    ) {
                        OutlinedTextField(
                            value = subSummaryText,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("订阅分组（可多选）") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = subExpanded) },
                            colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
                            modifier = Modifier
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                .fillMaxWidth(),
                        )
                        ExposedDropdownMenu(
                            expanded = subExpanded,
                            onDismissRequest = { subExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Checkbox(checked = selectedSubIds.isEmpty(), onCheckedChange = null)
                                        Spacer(Modifier.width(8.dp))
                                        Text("全部订阅", fontWeight = if (selectedSubIds.isEmpty()) FontWeight.SemiBold else FontWeight.Normal)
                                    }
                                },
                                onClick = {
                                    selectedSubIds = emptySet()
                                    subExpanded = false
                                },
                            )
                            subscriptions.forEach { s ->
                                val picked = s.id in selectedSubIds
                                DropdownMenuItem(
                                    text = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Checkbox(checked = picked, onCheckedChange = null)
                                            Spacer(Modifier.width(8.dp))
                                            Text("${s.name} (${s.nodeCount})")
                                        }
                                    },
                                    onClick = {
                                        selectedSubIds = if (picked) selectedSubIds - s.id else selectedSubIds + s.id
                                    },
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = aliasRegex,
                        onValueChange = { aliasRegex = it },
                        label = { Text("别名正则过滤（可选）") },
                        placeholder = { Text("如：HK|SG|JP|香港|狮城") },
                        isError = regexError != null,
                        supportingText = if (regexError != null) {
                            { Text("正则语法错误：$regexError", color = MaterialTheme.colorScheme.error) }
                        } else null,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val sampleNames = previewMatched.take(3).joinToString(" / ") { it.name }
                    Text(
                        text = if (previewMatched.isNotEmpty()) {
                            "实时匹配 ${previewMatched.size} 个真实节点（取最快前 8 个主备）\n示例：$sampleNames"
                        } else {
                            "当前无匹配节点（已自动过滤流量/到期提示项）"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (previewMatched.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                }

                // 4. URLTest 测速参数（全部 M3 下拉菜单）
                if (mode == ProxyGroupMode.URL_TEST) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    ExposedDropdownMenuBox(
                        expanded = urlExpanded,
                        onExpandedChange = { urlExpanded = it },
                    ) {
                        OutlinedTextField(
                            value = urlSummaryText,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("测速网址 (URLTest)") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = urlExpanded) },
                            colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
                            modifier = Modifier
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                .fillMaxWidth(),
                        )
                        ExposedDropdownMenu(
                            expanded = urlExpanded,
                            onDismissRequest = { urlExpanded = false },
                        ) {
                            URL_TEST_URL_PRESETS.forEach { (lbl, presetUrl) ->
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(lbl)
                                            Text(presetUrl, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    },
                                    onClick = {
                                        urlTestUrl = presetUrl
                                        customUrlMode = false
                                        urlExpanded = false
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("自定义网址...") },
                                onClick = {
                                    customUrlMode = true
                                    urlExpanded = false
                                },
                            )
                        }
                    }
                    if (customUrlMode) {
                        OutlinedTextField(
                            value = urlTestUrl,
                            onValueChange = { urlTestUrl = it },
                            label = { Text("自定义测速网址（HTTP / HTTPS）") },
                            placeholder = { Text(DEFAULT_URL_TEST_URL) },
                            isError = !urlOk,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    ExposedDropdownMenuBox(
                        expanded = tolExpanded,
                        onExpandedChange = { tolExpanded = it },
                    ) {
                        OutlinedTextField(
                            value = tolSummaryText,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("切换容差 tolerance（防抖动）") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = tolExpanded) },
                            colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
                            modifier = Modifier
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                .fillMaxWidth(),
                        )
                        ExposedDropdownMenu(
                            expanded = tolExpanded,
                            onDismissRequest = { tolExpanded = false },
                        ) {
                            listOf(
                                0 to "0 ms（不防抖，始终取最低）",
                                50 to "50 ms（推荐，husi 默认）",
                                100 to "100 ms（更稳，减少切换）",
                                200 to "200 ms（极稳）",
                            ).forEach { (ms, lbl) ->
                                DropdownMenuItem(
                                    text = { Text(lbl) },
                                    onClick = {
                                        toleranceText = ms.toString()
                                        customTolMode = false
                                        tolExpanded = false
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("自定义毫秒数...") },
                                onClick = {
                                    customTolMode = true
                                    tolExpanded = false
                                },
                            )
                        }
                    }
                    if (customTolMode) {
                        OutlinedTextField(
                            value = toleranceText,
                            onValueChange = { s -> toleranceText = s.filter { it.isDigit() }.take(4) },
                            label = { Text("自定义容差 (ms)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            isError = toleranceVal == null,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    ExposedDropdownMenuBox(
                        expanded = intervalExpanded,
                        onExpandedChange = { intervalExpanded = it },
                    ) {
                        OutlinedTextField(
                            value = intervalSummaryText,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("定时测速间隔（空闲自动暂停）") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = intervalExpanded) },
                            colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
                            modifier = Modifier
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                .fillMaxWidth(),
                        )
                        ExposedDropdownMenu(
                            expanded = intervalExpanded,
                            onDismissRequest = { intervalExpanded = false },
                        ) {
                            URL_TEST_INTERVAL_OPTIONS.forEach { (lbl, sec) ->
                                DropdownMenuItem(
                                    text = { Text(lbl) },
                                    onClick = {
                                        intervalSec = sec
                                        intervalExpanded = false
                                    },
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = {
                    onSave(
                        ProxyGroupConfig(
                            id = initial?.id ?: UUID.randomUUID().toString().take(8),
                            name = name.trim(),
                            mode = mode,
                            useManualNodes = needsManual,
                            nodeIds = if (needsManual) manualNodeIds else emptyList(),
                            subscriptionIds = if (!needsManual) selectedSubIds.toList() else emptyList(),
                            aliasRegex = if (!needsManual) aliasRegex.trim() else "",
                            urlTestUrl = urlTestUrl.trim().ifBlank { DEFAULT_URL_TEST_URL },
                            toleranceMs = toleranceVal ?: DEFAULT_URL_TEST_TOLERANCE_MS,
                            intervalSec = if (mode == ProxyGroupMode.URL_TEST) intervalSec else DEFAULT_URL_TEST_INTERVAL_SEC,
                        )
                    )
                },
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )

    if (showManualPicker) {
        MultiNodeSelectorDialog(
            title = "组内节点",
            nodes = nodes,
            groups = emptyList(),
            initialSelectedIds = manualNodeIds,
            onDismiss = { showManualPicker = false },
            onConfirm = { picked ->
                manualNodeIds = picked
                showManualPicker = false
            },
        )
    }
}

@Composable
fun NodePickerInline(
    label: String,
    nodes: List<ProxyNodeConfig>,
    groups: List<ProxyGroupConfig> = emptyList(),
    outbound: OutboundRef,
    onChange: (OutboundRef) -> Unit,
) {
    var showSelector by remember { mutableStateOf(false) }
    val nodeById = remember(nodes) { nodes.associateBy { it.id } }
    val groupByRef = remember(groups) { groups.associateBy { it.refId } }
    val usingProxy = outbound.type == OutboundType.PROXY
    val selectedIds = if (usingProxy) outbound.nodeIds else emptyList()
    val availableCount = selectedIds.count { it in nodeById || it in groupByRef }
    val missingCount = selectedIds.size - availableCount

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (!usingProxy) MaterialTheme.colorScheme.surfaceContainerHighest
                else MaterialTheme.colorScheme.primaryContainer,
            ) {
                Text(
                    text = when {
                        !usingProxy -> "直连"
                        availableCount == 0 -> "代理不可用"
                        else -> "代理 · $availableCount 项"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = if (!usingProxy) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }

        if (!usingProxy) {
            Text(
                "当前：直接连接（直出物理网卡）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (selectedIds.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                selectedIds.forEachIndexed { idx, refId ->
                    val grp = groupByRef[refId]
                    val n = nodeById[refId]
                    val displayLabel = when {
                        grp != null -> "[策略组] ${grp.name} (${grp.mode.labelZh})"
                        n != null -> "${n.name} (${n.protocolBadgeZh})"
                        else -> "节点或策略组已缺失"
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = if (idx == 0) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.secondaryContainer,
                            ) {
                                Text(
                                    text = "候选 ${idx + 1}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = if (idx == 0) MaterialTheme.colorScheme.onPrimaryContainer
                                    else MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                displayLabel,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            if (idx > 0) {
                                IconButton(
                                    onClick = {
                                        val next = selectedIds.toMutableList()
                                        val moved = next.removeAt(idx)
                                        next.add(idx - 1, moved)
                                        onChange(outbound.copy(nodeIds = next))
                                    },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(Icons.Rounded.ArrowUpward, contentDescription = "上移优先", modifier = Modifier.size(16.dp))
                                }
                            }
                            IconButton(
                                onClick = { onChange(outbound.copy(nodeIds = selectedIds.filterIndexed { index, _ -> index != idx })) },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = "移除", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }

        if (usingProxy && (availableCount == 0 || missingCount > 0)) {
            Text(
                text = if (availableCount == 0) "代理绑定已保留，请选择可用候选或手动切回直连。" else
                    "有 $missingCount 项引用已缺失。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
            if (nodes.isEmpty() && groups.isEmpty()) {
                Text(
                    "尚未添加代理节点，请先在「节点」页中添加或导入。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                val totalCount = nodes.size + groups.size
                FilledTonalButton(
                    onClick = { showSelector = true },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (selectedIds.isEmpty()) "选择策略组 / 节点 ($totalCount)" else "调整节点 / 顺序 ($totalCount)")
                }
            }
            if (usingProxy) {
                OutlinedButton(
                    onClick = { onChange(OutboundRef()) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text("切回直连")
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
    }

    if (showSelector) {
        MultiNodeSelectorDialog(
            title = label,
            nodes = nodes,
            groups = groups,
            initialSelectedIds = selectedIds,
            onDismiss = { showSelector = false },
            onConfirm = { picked ->
                if (picked.isNotEmpty() || usingProxy) onChange(OutboundRef(OutboundType.PROXY, picked))
                showSelector = false
            },
        )
    }
}

@Composable
private fun MultiNodeSelectorDialog(
    title: String,
    nodes: List<ProxyNodeConfig>,
    groups: List<ProxyGroupConfig> = emptyList(),
    initialSelectedIds: List<String>,
    onDismiss: () -> Unit,
    onConfirm: (List<String>) -> Unit,
) {
    var search by remember { mutableStateOf("") }
    var draftIds by remember(initialSelectedIds) { mutableStateOf(initialSelectedIds) }
    val nodeHealth by remember {
        DualRouteVpnService.uiState
            .map { it.stats.nodeHealth }
            .distinctUntilChanged()
    }.collectAsState(initial = emptyMap())

    val filteredGroups = remember(groups, search) {
        val q = search.trim()
        if (q.isEmpty()) groups
        else groups.filter { g ->
            g.name.contains(q, ignoreCase = true) || g.mode.labelZh.contains(q, ignoreCase = true)
        }
    }

    val filteredNodes = remember(nodes, search) {
        val q = search.trim()
        val realFirst = nodes.filterNot { it.isInfoPlaceholder }
        if (q.isEmpty()) realFirst
        else realFirst.filter { n ->
            n.name.contains(q, ignoreCase = true) ||
                n.protocolBadgeZh.contains(q, ignoreCase = true) ||
                n.subscriptionName.contains(q, ignoreCase = true) ||
                n.host.contains(q, ignoreCase = true)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("$title · 选择节点") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("搜索策略组 / 节点名 / 协议 / 订阅...") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    trailingIcon = {
                        if (search.isNotEmpty()) {
                            IconButton(onClick = { search = "" }) {
                                Icon(Icons.Rounded.Close, contentDescription = "清除", modifier = Modifier.size(18.dp))
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    if (draftIds.isEmpty()) "未选 = 直接连接；支持选策略组或多选节点（按「主 → 备1」顺序切换）。"
                    else "已选 ${draftIds.size} 项（按勾选顺序为主/备，可点上移调序）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                ) {
                    if (filteredGroups.isNotEmpty()) {
                        items(filteredGroups, key = { it.refId }) { g ->
                            val orderIdx = draftIds.indexOf(g.refId)
                            val isSelected = orderIdx >= 0
                            val resolvedCount = resolveGroupNodeIds(g, nodes, nodeHealth).size
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        val next = draftIds.toMutableList()
                                        if (isSelected) next.remove(g.refId) else next.add(g.refId)
                                        draftIds = next
                                    }
                                    .padding(vertical = 4.dp, horizontal = 2.dp),
                            ) {
                                Checkbox(checked = isSelected, onCheckedChange = null)
                                Spacer(Modifier.width(6.dp))
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Surface(
                                            shape = RoundedCornerShape(5.dp),
                                            color = MaterialTheme.colorScheme.tertiaryContainer,
                                        ) {
                                            Text(
                                                "组",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                            )
                                        }
                                        Spacer(Modifier.width(5.dp))
                                        Text(
                                            g.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (isSelected) {
                                            Spacer(Modifier.width(6.dp))
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = if (orderIdx == 0) MaterialTheme.colorScheme.primaryContainer
                                                else MaterialTheme.colorScheme.secondaryContainer,
                                            ) {
                                                Text(
                                                    text = if (orderIdx == 0) "主" else "备$orderIdx",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (orderIdx == 0) MaterialTheme.colorScheme.onPrimaryContainer
                                                    else MaterialTheme.colorScheme.onSecondaryContainer,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        "${g.mode.labelZh} · 匹配 $resolvedCount 节点",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (isSelected && orderIdx > 0) {
                                    IconButton(
                                        onClick = {
                                            val next = draftIds.toMutableList()
                                            val moved = next.removeAt(orderIdx)
                                            next.add(orderIdx - 1, moved)
                                            draftIds = next
                                        },
                                        modifier = Modifier.size(28.dp),
                                    ) {
                                        Icon(Icons.Rounded.ArrowUpward, contentDescription = "上移", modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }
                    items(filteredNodes, key = { it.id }) { n ->
                        val orderIdx = draftIds.indexOf(n.id)
                        val isSelected = orderIdx >= 0
                        val h = nodeHealth["WIFI:node:${n.id}"] ?: nodeHealth["CELLULAR:node:${n.id}"]
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    val next = draftIds.toMutableList()
                                    if (isSelected) next.remove(n.id) else next.add(n.id)
                                    draftIds = next
                                }
                                .padding(vertical = 4.dp, horizontal = 2.dp),
                        ) {
                            Checkbox(checked = isSelected, onCheckedChange = null)
                            Spacer(Modifier.width(6.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        n.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (isSelected) {
                                        Spacer(Modifier.width(6.dp))
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = if (orderIdx == 0) MaterialTheme.colorScheme.primaryContainer
                                            else MaterialTheme.colorScheme.secondaryContainer,
                                        ) {
                                            Text(
                                                text = if (orderIdx == 0) "主" else "备$orderIdx",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = if (orderIdx == 0) MaterialTheme.colorScheme.onPrimaryContainer
                                                else MaterialTheme.colorScheme.onSecondaryContainer,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                            )
                                        }
                                    }
                                }
                                val subLine = buildString {
                                    append(n.protocolBadgeZh)
                                    if (n.subscriptionName.isNotBlank()) append(" · ${n.subscriptionName}")
                                    if (h != null) append(" · ${healthLabel(h)}")
                                }
                                Text(
                                    subLine,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (isSelected && orderIdx > 0) {
                                IconButton(
                                    onClick = {
                                        val next = draftIds.toMutableList()
                                        val moved = next.removeAt(orderIdx)
                                        next.add(orderIdx - 1, moved)
                                        draftIds = next
                                    },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(Icons.Rounded.ArrowUpward, contentDescription = "上移", modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(draftIds) }) { Text("确定") }
        },
        dismissButton = {
            Row {
                if (draftIds.isNotEmpty()) {
                    TextButton(onClick = { draftIds = emptyList() }) { Text("清空直连") }
                }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        },
    )
}

private fun formatSubBytes(bytes: Long): String {
    if (bytes < 1024L * 1024L) return "${bytes / 1024L} KB"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb < 1024.0) String.format(Locale.US, "%.1f MB", mb)
    else String.format(Locale.US, "%.2f GB", mb / 1024.0)
}

fun healthLabel(h: ProxyHealthUi): String = when (h.status) {
    "HEALTHY" -> if (h.latencyMs > 0) "正常 ${h.latencyMs}ms" else "正常"
    "DEGRADED" -> "检测中"
    "RECOVERING" -> "恢复稳态中"
    "UNHEALTHY" -> "故障"
    else -> h.status
}
