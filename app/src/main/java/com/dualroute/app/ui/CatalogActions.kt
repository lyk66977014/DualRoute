package com.dualroute.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dualroute.app.model.*

internal val menuShape = RoundedCornerShape(20.dp)

@Composable
internal fun Modifier.menuChoice(selected: Boolean): Modifier = if (selected) {
    padding(horizontal = 4.dp).background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(14.dp))
} else padding(horizontal = 4.dp)

@Composable
internal fun ActionMenu(
    label: String, onEdit: () -> Unit, requestDelete: () -> Unit,
    enabled: Boolean = true, onCopy: (() -> Unit)? = null,
) {
    var open by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Box {
        IconButton(enabled = enabled, onClick = { open = true }) {
            Icon(Icons.Rounded.MoreVert, contentDescription = "${label}操作")
        }
        DropdownMenu(expanded = open && enabled, onDismissRequest = { open = false },
            shape = menuShape, shadowElevation = 3.dp, containerColor = colors.surfaceContainerHigh) {
            DropdownMenuItem(text = { Text("编辑$label") },
                leadingIcon = { Icon(Icons.Rounded.Edit, null) },
                onClick = { open = false; onEdit() })
            if (onCopy != null) DropdownMenuItem(text = { Text("复制$label") },
                leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) },
                onClick = { open = false; onCopy() })
            HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            DropdownMenuItem(text = { Text("删除$label", color = colors.error) },
                leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, tint = colors.error) },
                onClick = { open = false; requestDelete() })
        }
    }
}

internal enum class CatalogKind(val label: String) { NODE("节点"), GROUP("策略组"), SUB("订阅") }

internal data class CatalogUsage(
    val nodes: List<ProxyNodeConfig>,
    val groups: List<ProxyGroupConfig>,
    val rules: Map<String, AppRoutingRule>,
    val templates: List<RoutingPolicyTemplate>,
) {
    fun impact(kind: CatalogKind, id: String): String {
        val removed = when (kind) {
            CatalogKind.NODE -> setOf(id)
            CatalogKind.SUB -> nodes.filter { it.subscriptionId == id }.map { it.id }.toSet()
            CatalogKind.GROUP -> emptySet()
        }
        val affected = groups.filter { group ->
            if (kind == CatalogKind.GROUP) group.id == id
            else (kind == CatalogKind.SUB && id in group.subscriptionIds && !group.useManualNodes &&
                group.mode != ProxyGroupMode.MANUAL) || resolveGroupNodeIds(group, nodes).any { it in removed }
        }
        val refs = removed + affected.map { it.refId }
        fun references(rule: AppRoutingRule) = listOf(rule.wifiOutbound, rule.cellularOutbound)
            .any { slot -> slot.type == OutboundType.PROXY && slot.nodeIds.any { it in refs } }
        return buildString {
            when (kind) {
                CatalogKind.SUB -> append(if (removed.isEmpty()) "该订阅暂无节点。" else "将一并删除该订阅的 ${removed.size} 个节点。")
                CatalogKind.GROUP -> append("组内节点将保留。")
                CatalogKind.NODE -> append("将移除此节点。")
            }
            if (kind != CatalogKind.GROUP && affected.isNotEmpty()) append("涉及 ${affected.size} 个策略组。")
            val apps = rules.values.count(::references)
            val linkedTemplates = templates.count { references(it.rule) }
            if (apps + linkedTemplates > 0) {
                append("\n\n关联 ${apps} 个应用、${linkedTemplates} 个模板（含暂停使用的配置）。删除后，相关代理可能不可用。")
            }
            append("此操作无法撤销。")
        }
    }
}

@Composable
internal fun CatalogMenu(
    kind: CatalogKind, id: String, name: String, usage: CatalogUsage,
    enabled: Boolean = true, edit: () -> Unit, delete: () -> Unit,
) {
    key(kind, id) {
        var confirming by remember { mutableStateOf(false) }
        ActionMenu(kind.label, edit, { confirming = true }, enabled)
        if (confirming) {
            val summary = remember(usage) { usage.impact(kind, id) }
            AlertDialog(onDismissRequest = { confirming = false },
                title = { Text("删除${kind.label}？") },
                text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(name, style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(12.dp))
                    Text(summary)
                } },
                confirmButton = {
                    TextButton(enabled = enabled, onClick = {
                        confirming = false
                        delete()
                    }) { Text("确认删除", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = { TextButton(onClick = { confirming = false }) { Text("取消") } })
        }
    }
}
