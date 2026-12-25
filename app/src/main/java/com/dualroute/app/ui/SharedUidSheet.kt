package com.dualroute.app.ui

import android.content.pm.PackageManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.dualroute.app.model.InstalledAppItem
import com.dualroute.app.ui.components.InstalledAppIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun SharedUidChip(app: InstalledAppItem, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = open, shape = CircleShape,
        color = if (app.sharedConflict) colors.errorContainer else colors.primaryContainer,
        contentColor = if (app.sharedConflict) colors.onErrorContainer else colors.onPrimaryContainer) {
        Row(Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(Icons.Rounded.Group, null, Modifier.size(15.dp))
            Text("${app.sharedCount} 个应用共享 UID", Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.labelMedium)
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "查看共享应用", Modifier.size(15.dp))
        }
    }
    if (app.sharedConflict) Text("共享 UID 策略冲突 · 暂时阻断", style = MaterialTheme.typography.labelSmall,
        color = colors.error)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SharedUidSheet(current: InstalledAppItem, packages: List<String>, dismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val ordered = remember(packages, current.packageName) {
        listOf(current.packageName) + packages.filterNot { it == current.packageName }
    }
    ModalBottomSheet(onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("共享 UID 的应用", style = MaterialTheme.typography.titleLarge)
                    Text("UID ${current.uid} · 共 ${ordered.size} 个应用", style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant)
                }
                FilledTonalIconButton(dismiss) { Icon(Icons.Rounded.Close, "关闭") }
            }
            Surface(shape = MaterialTheme.shapes.large,
                color = if (current.sharedConflict) colors.errorContainer else colors.primaryContainer) {
                Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Rounded.Info, null, Modifier.size(19.dp))
                    Text(if (current.sharedConflict) "同组策略冲突，联网已暂时阻断。统一策略后可恢复。"
                        else if (current.sharedPartiallyManaged) "仅部分成员保存了受管规则。卸载这些成员后，其余应用可能恢复系统默认。可为同组应用一起保存策略。"
                        else "这些应用共用同一个 UID。修改其中一个应用的网络策略时，同组应用也会一起更新。",
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
            Surface(shape = RoundedCornerShape(20.dp), color = colors.surfaceContainerHigh,
                modifier = Modifier.weight(1f, fill = false)) {
                LazyColumn {
                    itemsIndexed(ordered, key = { _, pkg -> pkg }) { index, pkg ->
                        SharedMember(pkg, current.takeIf { index == 0 })
                        if (index < ordered.lastIndex) HorizontalDivider(Modifier.padding(start = 60.dp, end = 14.dp),
                            color = colors.outlineVariant.copy(alpha = .55f))
                    }
                }
            }
        }
    }
}

@Composable
private fun SharedMember(pkg: String, current: InstalledAppItem?) {
    val pm = LocalContext.current.packageManager
    // Hidden system packages may have only a package name in the main list.
    val label by produceState(current?.label ?: pkg, pkg, current?.label) {
        if (current == null) value = withContext(Dispatchers.IO) {
            try {
                val info = pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
                pm.getApplicationLabel(info).toString().ifBlank { pkg }
            } catch (_: PackageManager.NameNotFoundException) {
                pkg
            } catch (_: SecurityException) {
                pkg
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        InstalledAppIcon(pkg, label, size = 34.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(label, style = MaterialTheme.typography.titleSmall)
            if (label != pkg) Text(pkg, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (current != null) Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
            Text("当前应用", Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelSmall)
        }
    }
}
