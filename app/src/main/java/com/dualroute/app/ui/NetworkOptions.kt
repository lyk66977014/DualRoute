package com.dualroute.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.dualroute.app.data.AppSettings
import com.dualroute.app.model.*
import com.dualroute.app.vpn.BoundNodeLabel
import com.dualroute.app.vpn.DualRouteVpnService
import kotlinx.coroutines.delay

internal data class ProbeUi(val settings: AppSettings, val locked: Boolean, val pending: Boolean, val edit: (Int) -> Unit)
internal val LocalProbeUi = staticCompositionLocalOf<ProbeUi> { error("Missing probe UI") }
private val titles = listOf("Wi-Fi 连通验证", "移动数据连通验证", "代理检测与回退")
private fun proxyName(url: String) = URL_TEST_URL_PRESETS.find { it.second == url }?.first ?: "自定义网址"

@Composable
internal fun NetworkOptions() {
    val ui = LocalProbeUi.current
    val s = ui.settings
    val colors = MaterialTheme.colorScheme
    val icons = listOf(Icons.Rounded.Wifi, Icons.Rounded.SignalCellularAlt, Icons.Rounded.Speed)
    Card(shape = MaterialTheme.shapes.extraLarge, colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text("网络检测与回退", Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.titleMedium)
            val values = listOf(s.links.wifi.summary(), s.links.mobile.summary(),
                proxyName(s.probeUrl) + " · " + s.probeMinutes + " 分钟")
            titles.forEachIndexed { index, title ->
                if (index != 0) HorizontalDivider(color = colors.outlineVariant.copy(alpha = .5f))
                Row(Modifier.fillMaxWidth().clickable { ui.edit(index) }.padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.primaryContainer) {
                        Icon(icons[index], null, Modifier.padding(9.dp).size(18.dp), tint = colors.onPrimaryContainer)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleSmall)
                        Text(values[index], style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    Icon(if (ui.locked) Icons.Rounded.Lock else Icons.Rounded.ChevronRight, null, Modifier.size(18.dp))
                }
            }
            if (incompatibleProbe(s.probeUrl, s.proxyIpv6Enabled))
                Text("代理 IPv6 已关闭，当前检测地址不可用。故障确认与自动恢复会受影响，请改用域名或 IPv4 地址。", color = colors.error, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Details(title: String, close: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                FilledTonalIconButton(onClick = close) { Icon(Icons.Rounded.Close, "关闭") }
            }
            if (LocalProbeUi.current.locked) Text("配置已锁定，仅可查看", color = MaterialTheme.colorScheme.primary)
            body()
        }
    }
}

@Composable
private fun ValueRow(name: String, value: String) {
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text(value, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun LinkEditor(index: Int, s: AppSettings, locked: Boolean, close: () -> Unit, save: (LinkPair) -> Unit) {
    val initial = if (index == 0) s.links.wifi else s.links.mobile
    var pair by remember(initial, index) { mutableStateOf(initial) }
    Details(titles[index], close) {
        if (index == 2) {
            ValueRow("检测服务", proxyName(s.probeUrl))
            ValueRow("检测与回退间隔", "${s.probeMinutes} 分钟")
            return@Details
        }
        if (!locked && pair.spare.isNotBlank() && pair.valid) {
            TextButton(onClick = { pair = LinkPair(pair.spare, pair.main) }, modifier = Modifier.align(Alignment.End)) {
                Icon(Icons.Rounded.SwapVert, null)
                Text("互换主备")
            }
        }
        for (main in listOf(true, false)) key(main) {
            val label = if (main) "主探针" else "备用探针"
            val url = if (main) pair.main else pair.spare
            val other = if (main) pair.spare else pair.main
            val choices = (if (main) emptyList() else listOf("不使用" to "")) + linkPresets.filter { it.second != other }
            val preset = choices.find { it.second == url }
            fun set(next: String) { pair = if (main) pair.copy(main = next) else pair.copy(spare = next) }
            if (locked) ValueRow(label, linkName(url) + if (preset != null && url.isNotBlank()) "\n$url" else "")
            else {
                ProbeDropdown(label, choices, preset, "自定义网址", detail = { it.second.ifEmpty { null } }) {
                    set(it?.second ?: if (main) "" else "https://")
                }
                if (preset == null) OutlinedTextField(url, { set(it.trim()) }, Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text("HTTPS 地址 · 返回 204") }, isError = !validLinkUrl(url))
            }
        }
        Text(if (scopedProbeUrl(pair.main) || scopedProbeUrl(pair.spare)) "检测地址不能指定 IPv6 网卡或作用域。"
            else if (!pair.valid) "主备地址不能相同。自定义地址须使用 HTTPS，且不含凭据、参数或片段。"
            else if (pair.spare.isBlank()) "仅检测主探针。"
            else "主探针失败后，才在同一张网卡上验证备用地址。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!locked) Button(onClick = { save(pair); close() }, enabled = pair.valid, modifier = Modifier.fillMaxWidth()) { Text("保存") }
    }
}

internal fun age(at: Long, now: Long = System.currentTimeMillis()): String {
    if (at <= 0) return "暂无记录"
    val min = (now - at).coerceAtLeast(0) / 60000
    return when {
        min == 0L -> "刚刚"
        min < 60 -> "$min 分钟前"
        min < 1440 -> "${min / 60} 小时前"
        else -> "${min / 1440} 天前"
    }
}

@Composable
internal fun sampleAge(at: Long): String {
    val now by produceState(System.currentTimeMillis(), at) {
        while (true) { delay(60000); value = System.currentTimeMillis() }
    }
    return age(at, now)
}

@Composable
internal fun SampleTime(at: Long) {
    Text(sampleAge(at), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ProbeActions(index: Int, enabled: Boolean, title: String, close: () -> Unit, run: () -> Unit) {
    val ui = LocalProbeUi.current
    if (ui.locked) return
    if (ui.pending) Text("应用待生效配置后可重新检测", style = MaterialTheme.typography.bodySmall)
    Button(onClick = run, enabled = enabled && !ui.pending, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Rounded.Refresh, null)
        Text(title)
    }
    if (index >= 0) TextButton(onClick = { close(); ui.edit(index) }, modifier = Modifier.fillMaxWidth()) { Text("更改检测设置") }
}

@Composable
internal fun LinkBadge(info: PhysicalNetworkInfo, mobile: Boolean) {
    var open by remember(info.handle) { mutableStateOf(false) }
    val context = LocalContext.current
    val locked = LocalProbeUi.current.locked
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(6.dp)
    Surface(modifier = Modifier.clip(shape).clickable { open = true }, shape = shape, color = MaterialTheme.colorScheme.primaryContainer) {
        Text(if (info.checkingLink) "验证中…" else "连通验证", Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall)
    }
    if (open) Details("连通验证", { open = false }) {
        val network = if (mobile) "移动数据" else "Wi-Fi"
        val origin = when {
            info.validatedBySystem -> "Android 系统验证"
            info.validatedByProbe -> "应用探针验证"
            else -> "尚未验证"
        }
        ValueRow("$network · ${info.interfaceName}", "${info.state.labelZh} · $origin")
        info.linkSample?.let { result ->
            val service = linkName(result.url)
            ValueRow(if (result.backup) "最近验证 · 备用探针" else "最近验证 · 主探针",
                if (locked && service == "自定义网址") service else "$service\n${result.url}")
            val response = when {
                result.code == 0 -> "请求失败或超时"
                !result.passed -> "HTTP ${result.code} · 响应不符"
                result.code == 200 -> "HTTP 200 · 正文匹配"
                else -> "HTTP 204 · 验证通过"
            }
            ValueRow("探针结果", "$response · ${result.ms} ms · ${age(result.at)}")
        } ?: Text("此网络暂无应用探针记录", style = MaterialTheme.typography.bodySmall)
        ProbeActions(if (mobile) 1 else 0, !info.checkingLink, "重新验证", { open = false }) {
            DualRouteVpnService.verifyLink(context, mobile)
        }
    }
}

internal fun exitStatus(h: ProxyHealthUi?) = when (h?.exitState) {
    "checking" -> "出口 IP 检测中"
    "retry" -> "出口 IP 检测失败 · 等待重试"
    "failed" -> "出口 IP 检测失败"
    else -> if (h?.status == "UNHEALTHY") "暂未获取出口 IP" else "出口 IP 待检测"
}

@Composable
internal fun ProxyDetails(node: BoundNodeLabel, h: ProxyHealthUi?, ip: Boolean, close: () -> Unit) {
    val context = LocalContext.current
    val ui = LocalProbeUi.current
    val path = if (node.wifi) "Wi-Fi" else "移动数据"
    Details(if (ip) "代理出口 IP" else "延迟检测详情", close) {
        if (ip) {
            val addresses = listOfNotNull(h?.exitIpv4, h?.exitIpv6).filter { it.isNotBlank() }.joinToString("\n")
            ValueRow("${node.name} · $path", addresses.ifBlank { exitStatus(h) })
            if (!h?.exitLoc.isNullOrBlank()) ValueRow("出口地区", h?.exitLoc.orEmpty())
            ValueRow("Cloudflare Trace", age(h?.exitAt ?: 0))
            Text("查询失败不会触发网络回退。", style = MaterialTheme.typography.bodySmall)
        } else {
            val source = when (h?.probeSource) {
                "manual" -> "手动测速"
                "group" -> "最低延迟策略组"
                "confirm" -> "故障确认"
                "recovery" -> "恢复验证"
                else -> "尚无成功记录"
            }
            ValueRow("${node.name} · $path", if (h != null && h.latencyAt > 0) "${h.latencyMs} ms" else "暂无测速结果")
            ValueRow("最近成功测速", "$source · ${age(h?.latencyAt ?: 0)}")
            if (!ui.pending) ValueRow("当前检测服务", proxyName(ui.settings.probeUrl) +
                if (ui.settings.probeUrl.startsWith("https:")) " · HTTPS" else " · HTTP")
            Text("从发起代理连接到收到检测网站响应头的耗时。", style = MaterialTheme.typography.bodySmall)
        }
        ProbeActions(if (ip) -1 else 2, true, if (ip) "重新测速并查询出口" else "重新测速", close) {
            DualRouteVpnService.probeNode(context, node.nodeId)
        }
    }
}
