package com.dualroute.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.dualroute.app.model.OutboundRef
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

internal fun EditorNetwork.heading(index: Int, ordered: Boolean) = when {
    !ordered -> "$label 出站"
    index == 0 -> "主网络 · $label"
    else -> "备用网络 · $label"
}

private enum class RuleField { POLICY, WIFI, CELLULAR, FALLBACK }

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
    title: String,
    subtitle: String,
    initial: RoutingPolicyPatch,
    confirmLabel: String,
    nodes: List<ProxyNodeConfig>,
    groups: List<ProxyGroupConfig>,
    onDismiss: () -> Unit,
    onConfirm: suspend (RoutingPolicyPatch, String?) -> Unit,
    batch: Boolean = false,
    batchRules: List<AppRoutingRule> = emptyList(),
    initialName: String? = null,
) {
    var draft by remember { mutableStateOf(initial) }
    var name by remember { mutableStateOf(initialName) }
    var full by remember { mutableStateOf(!batch) }
    var fields by remember { mutableStateOf(emptySet<RuleField>()) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val known = remember(nodes, groups) { (nodes.map { it.id } + groups.map { it.refId }).toSet() }
    fun includes(field: RuleField) = full || field in fields
    fun enable(field: RuleField, checked: Boolean) {
        fields = if (checked) fields + field else fields - field
    }
    val baseRules = if (batch) batchRules else listOf(AppRoutingRule())
    val chosenPolicy = draft.policy.takeIf { includes(RuleField.POLICY) }
    val selectedPolicies = baseRules.map { chosenPolicy ?: it.policy }
    val networks = selectedPolicies.editorNetworks()
    val showWifi = EditorNetwork.WIFI in networks
    val showCellular = EditorNetwork.CELLULAR in networks
    val ordered = networks.size == 2 && selectedPolicies.distinct().size == 1
    val editWifi = showWifi && includes(RuleField.WIFI)
    val editCellular = showCellular && includes(RuleField.CELLULAR)
    val activePatch = RoutingPolicyPatch(
        policy = chosenPolicy,
        wifiOutbound = draft.wifiOutbound.takeIf { editWifi },
        cellularOutbound = draft.cellularOutbound.takeIf { editCellular },
    )
    val projected = baseRules.map { activePatch.applyTo(it) }
    val showFallback = projected.isNotEmpty() && projected.all { it.hasPreferredProxyBinding } &&
        (!editWifi || draft.wifiOutbound != null || projected.none { it.policy == AppNetworkPolicy.WIFI_FIRST }) &&
        (!editCellular || draft.cellularOutbound != null || projected.none { it.policy == AppNetworkPolicy.CELLULAR_FIRST })
    val editFallback = showFallback && includes(RuleField.FALLBACK)
    val patch = if (batch) {
        activePatch.copy(fallbackOnProxyFailure = draft.fallbackOnProxyFailure.takeIf { editFallback })
    } else {
        draft
    }
    val ready = !patch.isEmpty && (batch || patch.asCompleteRule() != null) &&
        (!includes(RuleField.POLICY) || chosenPolicy != null) &&
        (!editWifi || draft.wifiOutbound != null) &&
        (!editCellular || draft.cellularOutbound != null) &&
        (!editFallback || draft.fallbackOnProxyFailure != null) &&
        (name == null || name!!.trim().length in 1..60)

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
            if (batch) {
                ListItem(
                    headlineContent = { Text("完整覆盖") },
                    supportingContent = {
                        Text(if (full) "统一基础策略及可用选项。隐藏的配置保留各应用原值。"
                        else "仅修改已勾选的项目。出站及回退设置须适用于所有已选应用。")
                    },
                    trailingContent = { Switch(checked = full, onCheckedChange = null) },
                    modifier = Modifier.toggleable(full, enabled = !saving, role = Role.Switch, onValueChange = { full = it }),
                )
            }
            RuleSection("基础网络策略", full, includes(RuleField.POLICY), !saving, { enable(RuleField.POLICY, it) }) {
                Column(Modifier.selectableGroup()) {
                    AppNetworkPolicy.entries.forEach { policy ->
                        val visual = policyVisualFor(policy, MaterialTheme.colorScheme)
                        val selected = draft.policy == policy
                        ListItem(
                            headlineContent = { Text(policy.labelZh) },
                            supportingContent = { Text(policy.descriptionZh) },
                            leadingContent = { Icon(visual.icon, null, tint = visual.contentColor) },
                            trailingContent = { RadioButton(selected, onClick = null) },
                            modifier = Modifier.selectable(selected, enabled = !saving, role = Role.RadioButton) {
                                draft = draft.copy(policy = policy)
                            },
                        )
                    }
                }
            }

            if (networks.size == 2 && !ordered) {
                Text("所选应用的主备顺序不同。各应用按自己的基础策略选择主网络。", style = MaterialTheme.typography.bodySmall)
            }
            networks.forEachIndexed { index, network ->
                androidx.compose.runtime.key(network) {
                    val wifi = network == EditorNetwork.WIFI
                    val field = if (wifi) RuleField.WIFI else RuleField.CELLULAR
                    val heading = network.heading(index, ordered)
                    RuleSection(heading, full, includes(field), !saving, { enable(field, it) }) {
                        RuleOutbound(heading, if (wifi) draft.wifiOutbound else draft.cellularOutbound, nodes, groups) {
                            draft = if (wifi) draft.copy(wifiOutbound = it) else draft.copy(cellularOutbound = it)
                        }
                    }
                }
            }
            if (showFallback) RuleSection("主网络代理故障时", full, editFallback, !saving, { enable(RuleField.FALLBACK, it) }) {
                Column(Modifier.selectableGroup()) {
                    listOf(true to "切换至备用网络", false to "阻断联网").forEach { (value, label) ->
                        val selected = draft.fallbackOnProxyFailure == value
                        ListItem(
                            headlineContent = { Text(label) },
                            leadingContent = { RadioButton(selected, onClick = null) },
                            modifier = Modifier.selectable(selected, enabled = !saving, role = Role.RadioButton) {
                                draft = draft.copy(fallbackOnProxyFailure = value)
                            },
                        )
                    }
                }
                Text("主网络在线且代理故障时，允许切换需先等待全局设定的时间。主网络断开时直接尝试备用网络。", style = MaterialTheme.typography.bodySmall)
            }
            if (ordered && !showFallback && projected.all {
                    val primary = if (networks.first() == EditorNetwork.WIFI) it.wifiOutbound else it.cellularOutbound
                    val backup = if (networks.last() == EditorNetwork.WIFI) it.wifiOutbound else it.cellularOutbound
                    primary.type == OutboundType.DIRECT && backup.type == OutboundType.PROXY
                } && (!editWifi || draft.wifiOutbound != null) && (!editCellular || draft.cellularOutbound != null)) {
                Text("主网络断开时尝试备用网络的代理。备用代理全部不可用时阻断联网。", style = MaterialTheme.typography.bodySmall)
            }
            if (patch.policy == AppNetworkPolicy.SYSTEM_DEFAULT) {
                Text("系统默认会暂停接管。已保存的出站和回退设置可供后续切回时使用。", style = MaterialTheme.typography.bodySmall)
            }
            if (RoutingPolicyPatch(
                    wifiOutbound = draft.wifiOutbound.takeIf { editWifi },
                    cellularOutbound = draft.cellularOutbound.takeIf { editCellular },
                ).hasUnavailableReference(known)
            ) InvalidProxyBindingNote()
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(
                onClick = {
                    val submittedName = name?.trim()
                    saving = true
                    error = null
                    scope.launch {
                        try {
                            onConfirm(patch, submittedName)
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
    full: Boolean,
    included: Boolean,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    content: @Composable () -> Unit,
) {
    HorizontalDivider()
    if (full) {
        Text(label, style = MaterialTheme.typography.titleSmall)
    } else {
        ListItem(
            headlineContent = { Text(label) },
            leadingContent = { Checkbox(included, onCheckedChange = null) },
            modifier = Modifier.toggleable(included, enabled = enabled, role = Role.Checkbox, onValueChange = onToggle),
        )
    }
    if (included) content()
}

@Composable
private fun RuleOutbound(
    label: String,
    slot: OutboundRef?,
    nodes: List<ProxyNodeConfig>,
    groups: List<ProxyGroupConfig>,
    onChange: (OutboundRef) -> Unit,
) {
    if (slot == null) {
        Text("所选应用的出站配置不同，请选择新的出站。", style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onChange(OutboundRef()) }) { Text("设为直连") }
            TextButton(onClick = { onChange(OutboundRef(type = OutboundType.PROXY)) }) { Text("配置代理") }
        }
    } else {
        NodePickerInline(label, nodes, groups, slot, onChange)
    }
}

@Composable
internal fun InvalidProxyBindingNote() {
    Text(
        "含不可用的代理绑定。应用后仍保留代理策略，实际出站按已有代理故障策略处理。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
    )
}
