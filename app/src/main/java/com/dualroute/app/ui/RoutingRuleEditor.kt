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
import com.dualroute.app.ui.theme.policyVisualFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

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
    proxyEnabled: Boolean,
    nodes: List<ProxyNodeConfig>,
    groups: List<ProxyGroupConfig>,
    onDismiss: () -> Unit,
    onConfirm: suspend (RoutingPolicyPatch, String?) -> Unit,
    batch: Boolean = false,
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
    val patch = RoutingPolicyPatch(
        policy = draft.policy.takeIf { includes(RuleField.POLICY) },
        wifiOutbound = draft.wifiOutbound.takeIf { includes(RuleField.WIFI) },
        cellularOutbound = draft.cellularOutbound.takeIf { includes(RuleField.CELLULAR) },
        fallbackOnProxyFailure = draft.fallbackOnProxyFailure.takeIf { includes(RuleField.FALLBACK) },
    )
    val ready = !patch.isEmpty && (!full || patch.asCompleteRule() != null) &&
        (!includes(RuleField.POLICY) || patch.policy != null) &&
        (!includes(RuleField.WIFI) || patch.wifiOutbound != null) &&
        (!includes(RuleField.CELLULAR) || patch.cellularOutbound != null) &&
        (!includes(RuleField.FALLBACK) || patch.fallbackOnProxyFailure != null) &&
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
                        Text(if (full) "所有选中应用将使用同一份完整策略。配置不同的字段需明确选择。"
                        else "仅修改已勾选的项目，其余配置保留。")
                    },
                    trailingContent = { Switch(checked = full, onCheckedChange = null) },
                    modifier = Modifier.toggleable(full, enabled = !saving, role = Role.Switch, onValueChange = { full = it }),
                )
            }
            if (!proxyEnabled) {
                Text("代理功能当前关闭。保存的代理绑定将在开启代理并应用配置后使用。", style = MaterialTheme.typography.bodySmall)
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

            RuleSection("Wi-Fi 出站", full, includes(RuleField.WIFI), !saving, { enable(RuleField.WIFI, it) }) {
                RuleOutbound("Wi-Fi 出站方式", draft.wifiOutbound, nodes, groups) {
                    draft = draft.copy(wifiOutbound = it)
                }
            }
            RuleSection("移动数据 / 漫游出站", full, includes(RuleField.CELLULAR), !saving, { enable(RuleField.CELLULAR, it) }) {
                RuleOutbound("移动数据 / 漫游出站方式", draft.cellularOutbound, nodes, groups) {
                    draft = draft.copy(cellularOutbound = it)
                }
            }
            RuleSection("代理故障回退", full, includes(RuleField.FALLBACK), !saving, { enable(RuleField.FALLBACK, it) }) {
                Column(Modifier.selectableGroup()) {
                    listOf(true to "允许切换至备用网络", false to "代理不可用时阻断").forEach { (value, label) ->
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
                Text("此设置用于优先策略的代理故障。网络恢复后的回切使用全局设置。", style = MaterialTheme.typography.bodySmall)
            }
            if (patch.policy == AppNetworkPolicy.SYSTEM_DEFAULT) {
                Text("系统默认会暂停接管。已保存的出站和回退设置可供后续切回时使用。", style = MaterialTheme.typography.bodySmall)
            }
            if (patch.hasUnavailableReference(known)) InvalidProxyBindingNote()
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
