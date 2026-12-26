package com.dualroute.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dualroute.app.model.AppNetworkPolicy
import com.dualroute.app.model.InstalledAppItem
import com.dualroute.app.ui.components.InstalledAppIcon

@Composable
internal fun CoverageWarning(
    managed: Int,
    failures: Map<String, AppNetworkPolicy>,
    apps: List<InstalledAppItem>,
    canRetry: Boolean,
    retry: () -> Unit,
) {
    var details by remember(failures) { mutableStateOf(false) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("部分应用未受 VPN 保护", style = MaterialTheme.typography.titleMedium)
            Text("已成功托管 $managed 个应用，另有 ${failures.size} 个应用未能加入。未受保护的应用可能通过系统默认网络联网。",
                style = MaterialTheme.typography.bodyMedium)
            if (!canRetry) Text("解锁且没有待生效的配置时可重试。", style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { details = true }) { Text("查看详情") }
                FilledTonalButton(onClick = retry, enabled = canRetry) { Text("重新尝试") }
            }
        }
    }
    if (details) {
        val labels = remember(apps) { apps.associate { it.packageName to it.label } }
        AlertDialog(
            onDismissRequest = { details = false },
            title = { Text("未能加入 VPN 的应用") },
            text = {
                LazyColumn(Modifier.heightIn(max = 400.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item { Text("系统未能将以下应用加入 VPN 名单。共享 UID 的应用可能仍由同组规则接管。") }
                    items(failures.keys.sorted(), key = { it }) { pkg ->
                        val label = labels[pkg] ?: pkg
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            InstalledAppIcon(packageName = pkg, label = label, size = 36.dp)
                            Column(Modifier.weight(1f)) {
                                Text(label, style = MaterialTheme.typography.titleSmall)
                                if (label != pkg) Text(pkg, style = MaterialTheme.typography.bodySmall)
                                Text(failures.getValue(pkg).labelZh, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { details = false }) { Text("关闭") } },
        )
    }
}
