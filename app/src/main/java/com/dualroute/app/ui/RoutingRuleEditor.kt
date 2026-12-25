package com.dualroute.app.ui

import androidx.compose.foundation.background
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.dualroute.app.model.AppNetworkPolicy
import com.dualroute.app.model.AppRoutingRule
import com.dualroute.app.model.OutboundType
import com.dualroute.app.model.ProxyGroupConfig
import com.dualroute.app.model.ProxyNodeConfig
import com.dualroute.app.model.RoutingPolicyPatch
import com.dualroute.app.model.usesCellularOutbound
import com.dualroute.app.model.usesWifiOutbound
import com.dualroute.app.ui.theme.policyVisualFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal enum class EditorNetwork(val label: String) { WIFI("Wi-Fi"), CELLULAR("移动数据 / 漫游") }

internal fun List<AppNetworkPolicy>.editorNetworks(): List<EditorNetwork> {
    if (isEmpty()) return emptyList()
    return buildList {
        if (this@editorNetworks.all { it.usesWifiOutbound }) add(EditorNetwork.WIFI)
        if (this@editorNetworks.all { it.usesCellularOutbound }) add(EditorNetwork.CELLULAR)
        if (this@editorNetworks.all { it == AppNetworkPolicy.CELLULAR_FIRST }) reverse()
    }
}

internal val EditorNetwork.shortName: String
    get() = if (this == EditorNetwork.WIFI) "Wi-Fi" else "移动数据"

internal fun fallbackHint(minutes: Int, backup: String): String =
    "代理持续不可用 $minutes 分钟后，尝试使用$backup。" +
        if (backup == "移动数据") "可能产生漫游流量。" else ""

internal fun RoutingPolicyPatch.visibleBatchPatch(): RoutingPolicyPatch? {
    val chosen = policy ?: return null
    val wifi = if (chosen.usesWifiOutbound) wifiOutbound ?: return null else null
    val cell = if (chosen.usesCellularOutbound) cellularOutbound ?: return null else null
    val projected = applyTo(AppRoutingRule())
    val fallback = if (projected.hasPreferredProxyBinding) fallbackOnProxyFailure ?: return null else null
    return RoutingPolicyPatch(chosen, wifi, cell, fallback)
}

internal fun RoutingPolicyPatch.forAppSave(sharedUid: Boolean): RoutingPolicyPatch =
    if (sharedUid) checkNotNull(visibleBatchPatch()) else this

internal fun List<AppRoutingRule>.commonRuleValues() = RoutingPolicyPatch(
    policy = map { it.policy }.distinct().singleOrNull(),
    wifiOutbound = map { it.wifiOutbound }.distinct().singleOrNull(),
    cellularOutbound = map { it.cellularOutbound }.distinct().singleOrNull(),
    fallbackOnProxyFailure = map { it.fallbackOnProxyFailure }.distinct().singleOrNull(),
)

internal fun RoutingPolicyPatch.hasUnavailableReference(knownRefs: Set<String>) =
    listOfNotNull(wifiOutbound, cellularOutbound).any { slot ->
        slot.type == OutboundType.PROXY && (slot.nodeIds.isEmpty() || slot.nodeIds.any { it !in knownRefs })
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RoutingRuleEditor(
    probeMinutes: Int,
    title: String,
    subtitle: String,
    initial: RoutingPolicyPatch,
    confirmLabel: String,
    nodes: List<ProxyNodeConfig>,
    groups: List<ProxyGroupConfig>,
    onDismiss: () -> Unit,
    onConfirm: suspend (RoutingPolicyPatch, String?) -> Unit,
    batch: Boolean = false,
    initialName: String? = null,
) {
    var draft by remember { mutableStateOf(initial) }
    var name by remember { mutableStateOf(initialName) }
    val pending = remember { androidx.compose.runtime.mutableStateMapOf<EditorNetwork, String>() }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val known = remember(nodes, groups) { (nodes.map { it.id } + groups.map { it.refId }).toSet() }
    val networks = listOfNotNull(draft.policy).editorNetworks()
    val ordered = networks.size == 2
    val projected = draft.applyTo(AppRoutingRule())
    val showFallback = projected.hasPreferredProxyBinding && networks.first() !in pending
    val patch = if (batch) draft.visibleBatchPatch() else draft
    val ready = patch != null && networks.none { it in pending } &&
        (batch || draft.asCompleteRule() != null) && (name == null || name!!.trim().length in 1..60)

    ModalBottomSheet(
        onDismissRequest = { if (!saving) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            if (subtitle.isNotBlank()) {
                Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            }
            name?.let {
                OutlinedTextField(
                    value = it, onValueChange = { name = it }, label = { Text("模板名称") },
                    enabled = !saving, singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
            }
            RuleSection("基础网络策略") {
                val policies = AppNetworkPolicy.entries
                val heights = remember { androidx.compose.runtime.mutableStateMapOf<Int, Int>() }
                val selectedIndex = draft.policy?.ordinal
                val colors = MaterialTheme.colorScheme
                // Measure each row independently so the outline follows wrapped text and font scaling.
                val outline = if (selectedIndex == null) Modifier else {
                    val x by animateFloatAsState((selectedIndex % 2).toFloat(), tween(240), label = "policy column")
                    val y by animateFloatAsState((selectedIndex / 2).toFloat(), tween(240), label = "policy row")
                    Modifier.drawWithContent {
                        drawContent()
                        val gap = 6.dp.toPx()
                        val width = (size.width - gap) / 2
                        val row = y.toInt().coerceIn(0, 2)
                        val fraction = y - row
                        val height = heights[row]?.toFloat() ?: return@drawWithContent
                        val next = heights[row + 1]?.toFloat() ?: height
                        val top = (0 until row).sumOf { heights[it] ?: 0 } + row * gap + fraction * (height + gap)
                        val left = (width + gap) * (if (layoutDirection == LayoutDirection.Rtl) 1f - x else x)
                        val stroke = 1.5.dp.toPx()
                        drawRoundRect(colors.primary, Offset(left + stroke / 2, top + stroke / 2),
                            Size(width - stroke, height + fraction * (next - height) - stroke),
                            CornerRadius(16.dp.toPx()), style = Stroke(stroke))
                    }
                }
                Column(Modifier.selectableGroup().then(outline), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    policies.chunked(2).forEachIndexed { row, pair ->
                        Row(Modifier.height(IntrinsicSize.Min).onSizeChanged { heights[row] = it.height },
                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            pair.forEach { policy ->
                                val active = draft.policy == policy
                                val shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
                                val visual = policyVisualFor(policy, colors)
                                val ink by animateColorAsState(if (active) colors.primary else colors.onSurfaceVariant,
                                    tween(160), label = "policy ink")
                                val fill by animateColorAsState(if (active) colors.primaryContainer else colors.surfaceContainer,
                                    tween(205), label = "policy fill")
                                Row(Modifier.weight(1f).fillMaxHeight().clip(shape).background(fill)
                                    .selectable(active, !saving, Role.RadioButton) { draft = draft.copy(policy = policy) }
                                    .heightIn(min = 48.dp).padding(6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Icon(visual.icon, null, Modifier.size(18.dp), tint = ink)
                                    Text(policy.labelZh, style = MaterialTheme.typography.labelLarge, color = ink)
                                }
                            }
                        }
                    }
                }
            }
            Column(Modifier.fillMaxWidth().animateContentSize(tween(210)),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(draft.policy?.descriptionZh ?: "请选择统一使用的网络策略",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                networks.forEachIndexed { index, network ->
                    androidx.compose.runtime.key(network) {
                        val wifi = network == EditorNetwork.WIFI
                        val heading = "${network.label} 出站"
                        // Keep each picker bound to its physical network during a priority swap.
                        val target = if (ordered) index.toFloat() else 0f
                        val position by animateFloatAsState(target, tween(210), label = "network priority")
                        Column(Modifier.fillMaxWidth().graphicsLayer {
                            val delta = position - target
                            translationY = delta * 32.dp.toPx()
                            alpha = 1f - kotlin.math.abs(delta) * 0.45f
                        }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            RuleSection(heading,
                                roleLabel = if (!ordered) null else if (index == 0) "优先" else "备用",
                            ) {
                                NodePickerInline(heading, nodes, groups, if (wifi) draft.wifiOutbound else draft.cellularOutbound,
                                    pending[network], { pending[network] = it }) {
                                    pending.remove(network)
                                    draft = if (wifi) draft.copy(wifiOutbound = it) else draft.copy(cellularOutbound = it)
                                }
                            }
                        }
                    }
                }
                if (showFallback) RuleSection("主网络可用，但代理故障时") {
                    val primary = if (ordered) networks.first().shortName else "主网络"
                    val backup = if (ordered) networks.last().shortName else "备用网络"
                    val waitHint = if (backup == "移动数据") "暂停联网，避免因代理故障消耗移动数据。"
                        else "暂停联网，等待代理恢复，不因代理故障切换至$backup。"
                    SlidingChoices(listOf("切换至$backup", "等待代理恢复"),
                        listOf(true, false).indexOf(draft.fallbackOnProxyFailure), enabled = { !saving }) {
                        draft = draft.copy(fallbackOnProxyFailure = it == 0)
                    }
                    Text(when (draft.fallbackOnProxyFailure) {
                        true -> fallbackHint(probeMinutes, backup)
                        false -> waitHint
                        null -> "请选择代理故障时的处理方式"
                    }, style = MaterialTheme.typography.bodySmall)
                    Text("无论选择哪一项，${primary}本身不可用时，都会尝试使用$backup。", style = MaterialTheme.typography.bodySmall)
                }
                if (ordered && networks.none { it in pending } &&
                    (if (networks.first() == EditorNetwork.WIFI) draft.wifiOutbound else draft.cellularOutbound)?.type == OutboundType.DIRECT &&
                    (if (networks.last() == EditorNetwork.WIFI) draft.wifiOutbound else draft.cellularOutbound)?.type == OutboundType.PROXY) {
                    Text("主网络断开时尝试备用网络的代理。备用代理全部不可用时阻断联网。", style = MaterialTheme.typography.bodySmall)
                }
                if (draft.policy == AppNetworkPolicy.SYSTEM_DEFAULT) {
                    Text("系统默认会暂停接管。已保存的出站和回退设置可供后续切回时使用。", style = MaterialTheme.typography.bodySmall)
                }
                if (RoutingPolicyPatch(
                        wifiOutbound = draft.wifiOutbound.takeIf { EditorNetwork.WIFI in networks },
                        cellularOutbound = draft.cellularOutbound.takeIf { EditorNetwork.CELLULAR in networks },
                    ).hasUnavailableReference(known)
                ) InvalidProxyBindingNote()
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(
                onClick = {
                    val submittedName = name?.trim()
                    saving = true
                    error = null
                    scope.launch {
                        try {
                            onConfirm(checkNotNull(patch), submittedName)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.message?.takeIf {
                                it in setOf("已有同名模板", "模板已删除", "模板名称需为 1–60 个字符")
                            } ?: "保存失败，请重试。"
                        } finally {
                            saving = false
                        }
                    }
                },
                enabled = ready && !saving,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (saving) "正在保存…" else confirmLabel) }
        }
    }
}

@Composable
private fun RuleSection(
    label: String,
    roleLabel: String? = null,
    content: @Composable () -> Unit,
) {
    HorizontalDivider()
    val heading: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f, fill = false))
            if (roleLabel != null) {
                val colors = MaterialTheme.colorScheme
                val first = roleLabel == "优先"
                Text(roleLabel, style = MaterialTheme.typography.labelMedium,
                    color = if (first) colors.onPrimaryContainer else colors.onSurfaceVariant,
                    modifier = Modifier.background(if (first) colors.primaryContainer else colors.surfaceContainerHighest, CircleShape)
                        .padding(horizontal = 8.dp, vertical = 3.dp))
            }
        }
    }
    heading()
    content()
}

@Composable
internal fun InvalidProxyBindingNote() {
    Text(
        "含不可用的代理绑定。应用后仍保留代理策略，实际出站按已有代理故障策略处理。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
    )
}
