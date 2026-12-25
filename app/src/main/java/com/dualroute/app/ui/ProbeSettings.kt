package com.dualroute.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.dualroute.app.data.AppSettings
import com.dualroute.app.model.*

internal fun parseProbeMinutes(input: String): Int? =
    input.takeIf { it.isNotEmpty() && it.all { digit -> digit in '0'..'9' } }
        ?.toIntOrNull()?.takeIf { it in 1..1440 }

@Composable
internal fun ProbeSettings(settings: AppSettings, save: (String, Int) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    val preset = URL_TEST_URL_PRESETS.find { it.second == settings.probeUrl }
    Card(onClick = { editing = true }, modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("代理检测与回退", style = MaterialTheme.typography.titleMedium)
            Text("${preset?.first ?: "自定义网址"} · ${settings.probeMinutes} 分钟", color = MaterialTheme.colorScheme.primary)
            if (!settings.proxyIpv6Enabled && runCatching { java.net.URI(settings.probeUrl).host?.contains(':') == true }.getOrDefault(false)) {
                Text("检测网址使用 IPv6 地址，当前已暂停代理检测。请改用域名、IPv4 地址或开启代理 IPv6。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Text("自动选择组按此间隔测速。主网络代理故障时，至少等待这段时间才允许切换备用网络。单节点正常时不做周期测速。",
                style = MaterialTheme.typography.bodySmall)
        }
    }
    if (!editing) return
    val intervals = URL_TEST_INTERVAL_OPTIONS.map { (label, seconds) -> label to seconds / 60 }
    var site by remember { mutableStateOf(preset) }
    var interval by remember { mutableStateOf(intervals.find { it.second == settings.probeMinutes }) }
    var customUrl by remember { mutableStateOf(if (preset == null) settings.probeUrl else "") }
    var customMinutes by remember { mutableStateOf(if (interval == null) settings.probeMinutes.toString() else "") }
    val url = site?.second ?: customUrl
    val number = interval?.second ?: parseProbeMinutes(customMinutes)
    AlertDialog(onDismissRequest = { editing = false }, title = { Text("代理检测与回退") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ProbeDropdown("检测网址", URL_TEST_URL_PRESETS, site, "自定义网址",
                    detail = { it.second }, onSelect = { site = it })
                if (site == null) OutlinedTextField(
                    value = customUrl, onValueChange = { customUrl = it.trim() },
                    label = { Text("HTTP / HTTPS 网址") }, modifier = Modifier.fillMaxWidth(),
                    isError = customUrl.isNotBlank() && !validProbeUrl(customUrl),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), singleLine = true,
                )
                ProbeDropdown("检测与回退间隔", intervals, interval, "自定义时间", onSelect = { interval = it })
                if (interval == null) OutlinedTextField(
                    value = customMinutes, onValueChange = { customMinutes = it },
                    label = { Text("1 至 1440 分钟") }, modifier = Modifier.fillMaxWidth(),
                    isError = customMinutes.isNotEmpty() && number == null,
                    supportingText = if (customMinutes.isNotEmpty() && number == null) {
                        { Text("请输入 1 至 1440 之间的整数") }
                    } else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true,
                )
                Text("等待期间该应用可能暂时断网。物理网络断开时仍按基础策略切换。", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(enabled = validProbeUrl(url) && number != null,
            onClick = { save(url, checkNotNull(number)); editing = false }) { Text("保存") } },
        dismissButton = { TextButton(onClick = { editing = false }) { Text("取消") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> ProbeDropdown(
    label: String,
    options: List<Pair<String, T>>,
    selected: Pair<String, T>?,
    customLabel: String,
    detail: (Pair<String, T>) -> String? = { null },
    onSelect: (Pair<String, T>?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    @Composable fun optionText(option: Pair<String, T>?) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(option?.first ?: customLabel, style = MaterialTheme.typography.titleSmall)
            option?.let(detail)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
            Surface(
                modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable),
                shape = MaterialTheme.shapes.medium,
                color = colors.surfaceContainerLow,
                border = BorderStroke(1.dp, if (expanded) colors.primary else colors.outlineVariant),
            ) {
                Row(Modifier.heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f)) { optionText(selected) }
                    ExposedDropdownMenuDefaults.TrailingIcon(expanded)
                }
            }
            ExposedDropdownMenu(shape = menuShape, shadowElevation = 3.dp, expanded = expanded, onDismissRequest = { expanded = false }) {
                (options + listOf(null)).forEach { option ->
                    DropdownMenuItem(
                        text = { Box(Modifier.padding(vertical = 6.dp)) { optionText(option) } },
                        modifier = Modifier.menuChoice(selected == option),
                        colors = MenuDefaults.itemColors(textColor = if (selected == option) colors.primary else colors.onSurface),
                        onClick = { onSelect(option); expanded = false },
                    )
                }
            }
        }
    }
}
