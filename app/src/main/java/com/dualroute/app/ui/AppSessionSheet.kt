package com.dualroute.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import com.dualroute.app.model.*
import com.dualroute.app.ui.components.InstalledAppIcon
import com.dualroute.app.vpn.DualRouteVpnService
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun V6Notice(label: String = "需要 IPv6") {
    var show by remember { mutableStateOf(false) }
    val light = MaterialTheme.colorScheme.surface.luminance() > .5f
    Surface(onClick = { show = true }, shape = RoundedCornerShape(18.dp),
        color = if (light) Color(0xFFFFEBD2) else Color(0xFF523418),
        contentColor = if (light) Color(0xFF794100) else Color(0xFFFFD7A8)) {
        Row(Modifier.padding(horizontal = 9.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Warning, null, Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
            Text(label, style = MaterialTheme.typography.labelSmall)
        }
    }
    if (show) AlertDialog(onDismissRequest = { show = false }, title = { Text("节点连接限制") },
        text = { Text("代理 IPv6 关闭时会跳过 IPv6 入口。带 % 接口标识的作用域地址在两种模式下均不可用。节点配置仍会保留。") },
        confirmButton = { TextButton(onClick = { show = false }) { Text("知道了") } })
}

internal fun sessionExitLabel(stat: UidTrafficStatsUi?): String =
    if (stat != null && stat.lastExitAt > 0 && stat.lastExit.isNotBlank()) exitLabelZh(stat.lastExit)
    else "暂无成功连接"

internal fun blockLabel(reason: String): String = when (reason) {
    "policy_block_all" -> "应用已禁止联网"
    "proxy_ipv6_target_disabled" -> "代理 IPv6 已关闭"
    "proxy_dns_no_ipv4" -> "代理 DNS 没有可用的 IPv4 地址"
    "configured_dns_unavailable" -> "指定 DNS 不可用"
    "proxy_udp_unsupported_fail_closed" -> "代理不支持 UDP"
    "proxy_fallback_wait" -> "正在等待代理恢复"
    "wifi_proxy_failed_no_fallback", "cell_proxy_failed_no_fallback" -> "代理故障，已禁止回退"
    "wifi_first_family_unsupported", "cell_first_family_unsupported" -> "网络或节点不支持所需 IP 版本"
    "uid_rule_gen_stale", "uid_rule_gen_stale_post_dial", "uid_rule_gen_stale_pre_write",
    "uid_rule_gen_cancelled_in_flight" -> "原连接已失效"
    else -> "没有符合策略的可用出口"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppSessionSheet(app: InstalledAppItem, names: Map<String, String>, locked: Boolean,
    dismiss: () -> Unit, edit: () -> Unit) {
    val session by remember(app.uid) {
        DualRouteVpnService.uiState.map { it.running to it.stats.uidStats[app.uid] }.distinctUntilChanged()
    }.collectAsState(initial = false to null)
    val colors = MaterialTheme.colorScheme
    val pending = LocalProbeUi.current.pending
    val stat = session.second
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                InstalledAppIcon(packageName = app.packageName, label = app.label, size = 40.dp)
                Column(Modifier.weight(1f)) {
                    Text(app.label, style = MaterialTheme.typography.titleMedium)
                    if (app.label != app.packageName) Text(app.packageName, style = MaterialTheme.typography.bodySmall)
                }
                IconButton(onClick = dismiss) { Icon(Icons.Rounded.Close, "关闭") }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("配置策略 · "+app.policy.labelZh, style = MaterialTheme.typography.labelLarge)
                PolicyPills(app.policy, summarizeAppPolicy(app.rule, true, names))
                if (pending) Text("有配置待重启生效，以下统计来自运行中的规则。", style = MaterialTheme.typography.bodySmall)
                if (app.sharedCount > 1) Text("同 UID 共享统计（UID ${app.uid} · 共 ${app.sharedCount} 个应用共用）",
                    style = MaterialTheme.typography.bodySmall, color = colors.primary)
                Text("本次 VPN 会话", style = MaterialTheme.typography.labelLarge)
                if (!session.first) Text("VPN 未运行")
                else if (app.policy == AppNetworkPolicy.SYSTEM_DEFAULT && !pending) Text("跟随系统网络，不由 VPN 统计")
                else {
                    Surface(shape = RoundedCornerShape(20.dp), color = colors.primaryContainer) {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            Text("最近成功出口", style = MaterialTheme.typography.labelMedium)
                            Text(sessionExitLabel(stat),
                                style = MaterialTheme.typography.titleLarge)
                            if (stat != null && stat.lastExitAt > 0) SampleTime(stat.lastExitAt)
                            Text("累计流量 · "+formatBytes((stat?.wifiBytes ?: 0L) + (stat?.cellularBytes ?: 0L)),
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (stat != null && stat.blockedFlows > 0) BlockDetails(stat)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(dismiss, Modifier.weight(1f)) { Text("返回列表") }
                Button(edit, Modifier.weight(2f)) { Text(if (locked) "验证身份后编辑" else "编辑策略") }
            }
        }
    }
}

@Composable
private fun BlockDetails(stat: UidTrafficStatsUi) {
    var open by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.animateContentSize(tween(160)).padding(horizontal = 14.dp)) {
            Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("最近一次阻断", style = MaterialTheme.typography.titleSmall)
                    Text(blockLabel(stat.lastBlockReason), style = MaterialTheme.typography.bodySmall)
                }
                Text("阻断 ${stat.blockedFlows} 次", style = MaterialTheme.typography.labelMedium)
                Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (open) "收起" else "展开")
            }
            if (open) {
                HorizontalDivider()
                Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (stat.lastBlockProto.isNotEmpty()) {
                        val family = if (stat.lastBlockIsV6) "IPv6" else "IPv4"
                        Text("请求类型　$family · ${stat.lastBlockProto} ${stat.lastBlockPort}")
                    }
                    Text("处理结果　已按策略阻断", color = MaterialTheme.colorScheme.primary)
                    SampleTime(stat.lastBlockAt)
                }
            }
        }
    }
}
