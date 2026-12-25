package com.dualroute.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.dualroute.app.model.*

@Composable
internal fun GroupModeMenu(count: String, mode: AppListMode, change: (AppListMode) -> Unit, modifier: Modifier) {
    var menu by remember { mutableStateOf(false) }
    Column(modifier.clickable { menu = true }.heightIn(min = 48.dp), verticalArrangement = Arrangement.Center) {
        Text(count, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(mode.title, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
            Icon(Icons.Rounded.ArrowDropDown, "列表显示方式", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, shape = MaterialTheme.shapes.large) {
            AppListMode.entries.forEach { item ->
                DropdownMenuItem(text = { Text(item.title) },
                    leadingIcon = { if (mode == item) Icon(Icons.Rounded.Check, "当前选择") },
                    onClick = { menu = false; change(item) })
            }
        }
    }
}

@Composable
internal fun AppSectionHeader(rule: AppRoutingRule, names: Map<String,String>, expanded: Boolean,
    detail: String, locked: Boolean, all: Boolean, toggle: () -> Unit, select: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val bottom by androidx.compose.animation.core.animateDpAsState(
        if (expanded) 0.dp else 20.dp, androidx.compose.animation.core.tween(165), label = "sectionCorners")
    val tint by androidx.compose.animation.animateColorAsState(
        if (expanded) colors.secondaryContainer else colors.surfaceContainer,
        androidx.compose.animation.core.tween(165), label = "section")
    Surface(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp),
        color = tint, shape = RoundedCornerShape(20.dp,20.dp,bottom,bottom)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable(onClick = toggle)
                .padding(start = 12.dp, top = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PolicyPills(rule.policy, summarizeAppPolicy(rule, true, names))
                Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            if (!locked) TextButton(onClick = select, contentPadding = PaddingValues(horizontal = 5.dp)) {
                Text(if (all) "取消全选" else "全选", style = MaterialTheme.typography.labelMedium)
            }
            IconButton(toggle) {
                Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (expanded) "收起" else "展开")
            }
        }
    }
}
