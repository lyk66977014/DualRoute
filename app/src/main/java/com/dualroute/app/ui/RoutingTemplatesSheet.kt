package com.dualroute.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dualroute.app.model.AppRoutingRule
import com.dualroute.app.model.OutboundRef
import com.dualroute.app.model.OutboundType
import com.dualroute.app.model.ProxyGroupConfig
import com.dualroute.app.model.ProxyNodeConfig
import com.dualroute.app.model.RoutingPolicyPatch
import com.dualroute.app.model.RoutingPolicyTemplate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private data class TemplateDraft(val id: String?, val name: String, val rule: AppRoutingRule)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RoutingTemplatesSheet(
    probeMinutes: Int,
    templates: List<RoutingPolicyTemplate>,
    nodes: List<ProxyNodeConfig>,
    groups: List<ProxyGroupConfig>,
    onDismiss: () -> Unit,
    onSave: suspend (String?, String, AppRoutingRule) -> Unit,
    onDelete: suspend (String) -> Unit,
    selectionCount: Int = 0,
    hiddenCount: Int = 0,
    onApply: suspend (RoutingPolicyPatch) -> Unit = {},
) {
    val choosing = selectionCount > 0
    val names = remember(nodes, groups) {
        nodes.associate { it.id to it.name } + groups.associate { it.refId to it.name }
    }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf<TemplateDraft?>(null) }
    var deleteTarget by remember { mutableStateOf<RoutingPolicyTemplate?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun submit(action: suspend () -> Unit) {
        saving = true
        error = null
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "操作失败，请重试。"
            } finally {
                saving = false
            }
        }
    }

    draft?.let { current ->
        key(current) {
            RoutingRuleEditor(
                probeMinutes = probeMinutes,
                title = if (current.id == null) "新建策略模板" else "编辑策略模板",
                subtitle = "模板保留隐藏配置，套用时只更新当前策略适用的项目。",
                initial = RoutingPolicyPatch.fromRule(current.rule),
                confirmLabel = "保存模板",
                nodes = nodes,
                groups = groups,
                initialName = current.name,
                onDismiss = { draft = null },
                onConfirm = { patch, name ->
                    onSave(current.id, checkNotNull(name), checkNotNull(patch.asCompleteRule()))
                    draft = null
                },
            )
        }
        return
    }

    val selected = templates.firstOrNull { it.id == selectedId }
    ModalBottomSheet(
        onDismissRequest = { if (!saving) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(if (choosing) "应用模板" else "策略模板", style = MaterialTheme.typography.headlineSmall)
            if (choosing) {
                Text(
                    if (hiddenCount > 0) "已选 $selectionCount 个应用，其中 $hiddenCount 个不在当前结果。隐藏项保留各应用原值。"
                    else "将更新 $selectionCount 个应用的基础策略及下列设置，隐藏项保留各应用原值。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                Button(
                    onClick = { draft = TemplateDraft(null, "", AppRoutingRule()) },
                    enabled = !saving,
                ) { Text("新建模板") }
            }
            if (templates.isEmpty()) {
                Text(if (choosing) "还没有模板。请先在应用页的「策略模板」中创建。" else "还没有保存的策略模板。")
            }
            templates.forEach { template ->
                val patch = template.applicationPatch()
                val invalid = patch.hasUnavailableReference(names.keys)
                ListItem(
                    headlineContent = { TemplateTitle(template) },
                    supportingContent = {
                        Column {
                            TemplateRoutes(template, names, probeMinutes)
                            if (invalid) Text("代理绑定不可用", color = MaterialTheme.colorScheme.error)
                        }
                    },
                    modifier = Modifier.clickable(enabled = !saving) {
                        if (choosing) selectedId = template.id
                        else draft = TemplateDraft(template.id, template.name, template.rule)
                    },
                )
                if (!choosing) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            enabled = !saving,
                            onClick = { draft = TemplateDraft(template.id, template.name, template.rule) },
                        ) { Text("编辑") }
                        TextButton(
                            enabled = !saving,
                            onClick = { draft = TemplateDraft(null, "${template.name.take(57)} 副本", template.rule) },
                        ) { Text("复制") }
                        TextButton(enabled = !saving, onClick = { deleteTarget = template }) { Text("删除") }
                    }
                }
                HorizontalDivider()
            }
            if (choosing && selected != null) {
                TemplateTitle(selected)
                TemplateRoutes(selected, names, probeMinutes, expanded = true)
                val patch = selected.applicationPatch()
                if (patch.hasUnavailableReference(names.keys)) {
                    InvalidProxyBindingNote()
                }
                Button(
                    enabled = !saving,
                    onClick = { submit { onApply(patch) } },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (saving) "正在应用…" else "应用至 $selectionCount 个应用") }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!saving) deleteTarget = null },
            title = { Text("删除「${target.name}」？") },
            text = { Text("已应用至各应用的策略会保留。") },
            confirmButton = {
                TextButton(enabled = !saving, onClick = {
                    submit {
                        onDelete(target.id)
                        deleteTarget = null
                    }
                }) { Text("删除模板") }
            },
            dismissButton = { TextButton(enabled = !saving, onClick = { deleteTarget = null }) { Text("取消") } },
        )
    }
}

private fun templateOutboundLabel(outbound: OutboundRef, names: Map<String, String>): String = when {
    outbound.type == OutboundType.DIRECT -> "直连"
    outbound.nodeIds.isEmpty() -> "代理不可用"
    else -> outbound.nodeIds.joinToString(" → ") { names[it] ?: "代理不可用" }
}

@Composable
private fun TemplateTitle(template: RoutingPolicyTemplate) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(template.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        val policy = template.rule.policy
        PolicyPill(policy.category(), policy.labelZh, false)
    }
}

@Composable
private fun TemplateRoutes(
    template: RoutingPolicyTemplate,
    names: Map<String, String>,
    probeMinutes: Int,
    expanded: Boolean = false,
) {
    val rule = template.rule
    val networks = listOf(rule.policy).editorNetworks()
    if (networks.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        networks.forEach { network ->
            val wifi = network == EditorNetwork.WIFI
            val slot = if (wifi) rule.wifiOutbound else rule.cellularOutbound
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                NetworkGlyph(if (wifi) AppCategory.WIFI else AppCategory.DATA, MaterialTheme.colorScheme.primary)
                Text(network.shortName, style = MaterialTheme.typography.bodyMedium)
                Text(templateOutboundLabel(slot, names), Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End,
                    color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium,
                    maxLines = if (expanded) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
            }
        }
        template.applicationPatch().fallbackOnProxyFailure?.let { allowed ->
            val backup = networks.last().shortName
            Text(if (allowed) "代理故障持续 $probeMinutes 分钟后，可切换至$backup" else "代理故障时等待恢复",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
