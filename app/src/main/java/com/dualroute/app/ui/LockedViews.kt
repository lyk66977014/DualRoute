package com.dualroute.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.animateContentSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.dualroute.app.data.AppSettings
import com.dualroute.app.vpn.DualRouteVpnService
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.dualroute.app.model.*

@Composable
internal fun LockButton(locked: Boolean, onClick: () -> Unit) {
    val bg by animateColorAsState(if (locked) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        tween(165), label = "lockBackground")
    IconButton(onClick, colors = IconButtonDefaults.iconButtonColors(containerColor = bg,
        contentColor = if (locked) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary)) {
        Crossfade(locked, animationSpec = tween(150), label = "lock") { closed ->
            Icon(if (closed) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                if (closed) "解锁配置" else "锁定配置", Modifier.size(21.dp))
        }
    }
}

@Composable
private fun ReadOnlyBanner(unlock: () -> Unit) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primaryContainer) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Rounded.Lock, null, Modifier.size(18.dp))
            Text("配置已锁定，仅可查看", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton(unlock) { Text("解锁") }
        }
    }
}

@Composable
private fun ReadGroup(title: String = "", body: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(horizontal = 15.dp, vertical = 6.dp)) {
            if (title.isNotBlank()) Text(title, Modifier.padding(vertical = 7.dp),
                style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            body()
        }
    }
}

@Composable
private fun ReadRow(icon: ImageVector, title: String, value: String = "", detail: String = "",
                    chip: Boolean = false, muted: Boolean = false, round: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (round) Surface(shape = CircleShape, color = colors.primaryContainer) {
            Icon(icon, null, Modifier.padding(10.dp).size(20.dp))
        } else Icon(icon, null, Modifier.size(20.dp), tint = colors.primary)
        Column(Modifier.weight(1f)) {
            Text(title, style = if (round) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium)
            if (detail.isNotEmpty()) Text(detail, Modifier.padding(top = 3.dp),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        if (chip && value.isNotBlank()) Surface(shape = RoundedCornerShape(10.dp),
            color = if (muted) colors.surfaceContainerHighest else colors.primaryContainer) {
            Text(value, Modifier.padding(horizontal = 10.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
        } else if (value.isNotBlank()) Text(value, Modifier.widthIn(max = 138.dp),
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
}

@Composable
internal fun FoldRow(title: String, value: String, expanded: Boolean, toggle: () -> Unit) {
    Surface(onClick = toggle, shape = MaterialTheme.shapes.medium, color = Color.Transparent) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Rounded.Folder, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Text(value, style = MaterialTheme.typography.labelMedium)
            Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                if (expanded) "收起" else "展开")
        }
    }
}

@Composable
private fun RuleRoutes(rule: AppRoutingRule, names: Map<String, String>, minutes: Int) {
    val summary = summarizeAppPolicy(rule, true, names)
    if (!summary.showNetworkRole) return
    val wifi = rule.policy == AppNetworkPolicy.WIFI_FIRST || rule.policy == AppNetworkPolicy.WIFI_ONLY
    @Composable fun route(isWifi: Boolean, label: String, role: String) {
        ReadRow(if (isWifi) Icons.Rounded.Wifi else Icons.Rounded.SignalCellularAlt,
            if (isWifi) "Wi-Fi" else "移动数据 / 漫游", role, label.substringAfter(" · ", "直连"),
            chip = true, muted = role == "备用", round = true)
    }
    route(wifi, summary.primary, if (summary.backup == null) "唯一出口" else "首选")
    summary.backup?.let { HorizontalDivider(); route(!wifi, it, "备用") }
    if (rule.hasPreferredProxyBinding) {
        HorizontalDivider()
        val wait = if (rule.fallbackOnProxyFailure) "代理持续不可用 $minutes 分钟后，尝试使用备用网络。"
            else "暂停联网，等待代理恢复。"
        ReadRow(Icons.Rounded.Security, "首选网络可用，但代理故障时",
            detail = wait + "首选网络断开时可直接尝试备用网络。")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LockedRules(title: String, rules: List<Pair<String, AppRoutingRule>>,
    names: Map<String, String>, minutes: Int, templates: Boolean, unlock: () -> Unit, dismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val matches = remember(rules, query) { rules.filter { it.first.contains(query.trim(), ignoreCase = true) } }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).imePadding().padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ReadRow(if (templates) Icons.Rounded.Layers else Icons.Rounded.VerifiedUser, title,
                detail = if (templates) "共 ${rules.size} 个模板" else rules.firstOrNull()?.first.orEmpty(), round = true)
            if (templates && rules.size > 4) OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(),
                singleLine = true, placeholder = { Text("搜索模板名称") }, shape = MaterialTheme.shapes.extraLarge,
                leadingIcon = { Icon(Icons.Rounded.Search, null) })
            LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (matches.isEmpty()) item { Text(if (rules.isEmpty()) "暂无模板" else "没有匹配的模板") }
                items(matches) { (name, rule) ->
                    var expanded by remember(name, rule) { mutableStateOf(!templates) }
                    ReadGroup {
                        Column(Modifier.animateContentSize(tween(160))) {
                            if (templates) FoldRow(name, rule.policy.labelZh, expanded) { expanded = !expanded }
                            else ReadRow(Icons.Rounded.Route, "网络策略", rule.policy.labelZh, chip = true)
                            if (expanded) RuleRoutes(rule, names, minutes)
                        }
                    }
                }
            }
            Text("配置已锁定，仅可查看", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(dismiss, Modifier.weight(1f)) { Text("关闭") }
                Button(unlock, Modifier.weight(2f)) {
                    Icon(Icons.Rounded.Fingerprint, null, Modifier.size(19.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("验证身份后编辑")
                }
            }
        }
    }
}

@Composable
internal fun LockedNodes(nodes: List<ProxyNodeConfig>, groups: List<ProxyGroupConfig>,
    subs: List<SubscriptionConfig>, unlock: () -> Unit) {
    val health by remember {
        DualRouteVpnService.uiState.map { it.stats.displayHealth() }.distinctUntilChanged()
    }.collectAsState(initial = emptyMap())
    val sections = remember(nodes, subs) {
        val bySource = nodes.groupBy { n -> when {
            n.subscriptionId.isNotBlank() -> "id:" + n.subscriptionId
            n.subscriptionName.isNotBlank() -> "name:" + n.subscriptionName
            else -> "manual"
        } }
        val titles = subs.associate { "id:" + it.id to it.name }.toMutableMap()
        bySource.forEach { (key, list) ->
            if (titles[key].isNullOrBlank()) titles[key] = if (key == "manual") "手动添加 / 导入"
                else list.first().subscriptionName.ifBlank { "订阅节点" }
        }
        titles.map { (key, name) -> Triple(key, name, bySource[key].orEmpty()) }
    }
    val folded = remember { mutableStateMapOf<String, Boolean>() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp)) {
        item { ReadOnlyBanner(unlock) }
        if (groups.isNotEmpty()) {
            item { ReadOnlyHeading("策略组 (${groups.size})") }
            items(groups) { group ->
                val enabled = LocalProbeUi.current.settings.proxyIpv6Enabled
                val skipped = remember(nodes, group, enabled) {
                    val ids = com.dualroute.app.model.resolveGroupNodeIds(group, nodes).toSet()
                    com.dualroute.app.model.groupAvailability(nodes.filter { it.id in ids }.map { it.host }, enabled)
                }
                ReadGroup {
                    ReadRow(Icons.Rounded.Hub, group.name, detail = group.mode.labelZh, round = true)
                    skipped?.let { V6Notice(it) }
                }
                Spacer(Modifier.height(6.dp))
            }
        }
        item { ReadOnlyHeading("本地节点 (${nodes.size})") }
        sections.forEach { (key, title, members) ->
            val expanded = !(folded[key] ?: (sections.size > 1 && members.size > 6))
            item {
                Spacer(Modifier.height(8.dp))
                Surface(Modifier.fillMaxWidth().animateItem(), color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(20.dp, 20.dp, if (expanded) 4.dp else 20.dp, if (expanded) 4.dp else 20.dp)) {
                    Box(Modifier.padding(horizontal = 14.dp)) {
                        FoldRow(title, members.size.toString(), expanded) { folded[key] = expanded }
                    }
                }
            }
            if (expanded) {
                if (members.isEmpty()) item { ReadGroup { Text("暂无节点") } }
                items(members, key = { "node:" + it.id }) { node ->
                    val status = listOfNotNull(
                        health["WIFI:node:${node.id}"]?.let { "Wi-Fi ${healthLabel(it)}" },
                        health["CELLULAR:node:${node.id}"]?.let { "数据 ${healthLabel(it)}" })
                    val bottom = if (node === members.last()) 20.dp else 4.dp
                    Surface(Modifier.animateItem().padding(top = 2.dp), color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = RoundedCornerShape(4.dp, 4.dp, bottom, bottom)) {
                        Box(Modifier.padding(horizontal = 14.dp)) {
                            ReadRow(Icons.Rounded.Dns, node.name, if (status.isEmpty()) "暂无状态" else "",
                                (listOfNotNull(node.protocolBadgeZh, com.dualroute.app.model.proxyRestriction(node.host, LocalProbeUi.current.settings.proxyIpv6Enabled)) + status).joinToString(" · "),
                                chip = true, muted = true, round = true)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReadOnlyHeading(text: String) {
    Text(text, Modifier.padding(top = 18.dp, bottom = 6.dp), style = MaterialTheme.typography.titleMedium)
}

@Composable
internal fun LockedSettings(settings: AppSettings, unlock: () -> Unit) {
    @Composable fun flag(icon: ImageVector, name: String, value: Boolean) =
        ReadRow(icon, name, if (value) "开启" else "关闭", chip = true, muted = !value)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ReadOnlyBanner(unlock)
        NetworkOptions()
        ReadGroup("路由与显示") {
            flag(Icons.Rounded.Refresh, "回切时重置旧连接", settings.resetFallbackOnRecovery)
            HorizontalDivider()
            flag(Icons.Rounded.Lan, "局域网直连", settings.lanBypassEnabled)
            HorizontalDivider()
            flag(Icons.Rounded.Apps, "显示系统应用", settings.showSystemApps)
            HorizontalDivider()
            flag(Icons.Rounded.VisibilityOff, "在最近任务中隐藏", settings.hideRecent)
        }
        ReadGroup("分通道 DNS") {
            ReadRow(Icons.Rounded.Wifi, "Wi-Fi 直连", settings.wifiDnsMode.labelZh)
            HorizontalDivider()
            ReadRow(Icons.Rounded.SignalCellularAlt, "移动数据 / 漫游", settings.cellularDnsMode.labelZh)
            HorizontalDivider()
            ReadRow(Icons.Rounded.Dns, "代理远程", settings.proxyDnsMode.labelZh)
            HorizontalDivider()
            flag(Icons.Rounded.Language, "代理 IPv6", settings.proxyIpv6Enabled)
        }
        ReadGroup {
            ReadRow(Icons.Rounded.PowerSettingsNew, "开机恢复",
                if (settings.autoStartOnBoot) "解锁后最早 ${settings.autoStartDelaySec} 秒启动" else "关闭")
            HorizontalDivider()
            ReadRow(Icons.Rounded.Backup, "配置备份与恢复", detail = "解锁后可导入、导出或重置配置。VPN 启停不受影响。")
        }
    }
}
