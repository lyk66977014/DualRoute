package com.dualroute.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dualroute.app.data.AppSettings
import com.dualroute.app.model.*

@Composable
internal fun ProbeSettings(settings: AppSettings, save: (String, Int) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    val preset = URL_TEST_URL_PRESETS.find { it.second == settings.probeUrl }
    Card(onClick = { editing = true }, modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("代理检测与回退", style = MaterialTheme.typography.titleMedium)
            Text("${preset?.first ?: "自定义网址"} · ${settings.probeMinutes} 分钟", color = MaterialTheme.colorScheme.primary)
            Text("自动选择组按此间隔测速。主网络代理故障时，至少等待这段时间才允许切换备用网络。单节点正常时不定时测速。",
                style = MaterialTheme.typography.bodySmall)
        }
    }
    if (!editing) return
    var url by remember { mutableStateOf(settings.probeUrl) }
    var mins by remember { mutableStateOf(settings.probeMinutes.toString()) }
    var customUrl by remember { mutableStateOf(preset == null) }
    var customTime by remember { mutableStateOf(settings.probeMinutes !in listOf(3, 5, 10)) }
    val number = mins.toIntOrNull()
    AlertDialog(onDismissRequest = { editing = false }, title = { Text("代理检测与回退") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("检测网址", style = MaterialTheme.typography.titleSmall)
                URL_TEST_URL_PRESETS.forEach { (name, addr) ->
                    FilterChip(!customUrl && addr == url, { customUrl = false; url = addr }, { Text(name) })
                }
                FilterChip(customUrl, { customUrl = true }, { Text("自定义网址") })
                if (customUrl) OutlinedTextField(url, { url = it.trim() }, label = { Text("HTTP / HTTPS") },
                    isError = !validProbeUrl(url), singleLine = true)
                Text("检测与回退间隔", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    URL_TEST_INTERVAL_OPTIONS.forEach { (name, seconds) ->
                        FilterChip(!customTime && number == seconds / 60,
                            { customTime = false; mins = (seconds / 60).toString() }, { Text(name) })
                    }
                }
                FilterChip(customTime, { customTime = true }, { Text("自定义时间") })
                if (customTime) OutlinedTextField(mins, { mins = it.filter(Char::isDigit).take(4) },
                    label = { Text("1 至 1440 分钟") }, singleLine = true)
                Text("等待期间该应用可能暂时断网。物理网络断开时仍按基础策略切换。", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(enabled = validProbeUrl(url) && number != null && number in 1..1440,
            onClick = { save(url, mins.toInt()); editing = false }) { Text("保存") } },
        dismissButton = { TextButton(onClick = { editing = false }) { Text("取消") } })
}
