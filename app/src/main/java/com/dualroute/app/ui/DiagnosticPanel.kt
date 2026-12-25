package com.dualroute.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.dualroute.app.core.NativeEngine
import com.dualroute.app.data.ConfigLock
import kotlinx.coroutines.*
import org.json.JSONObject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DiagnosticPanel() {
    val locked by ConfigLock.locked.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val resolver = context.contentResolver
    val continuous by DiagnosticRecorder.active.collectAsState()
    val status by DiagnosticRecorder.status.collectAsState()
    val tree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && !ConfigLock.locked.value) DiagnosticRecorder.start(context, uri)
    }
    var report by remember { mutableStateOf(JSONObject()) }
    var show by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var intendedStart by remember { mutableLongStateOf(0L) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null && !ConfigLock.locked.value) {
            busy = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO + NonCancellable) {
                        val data = NativeEngine.nativeDiagnostic(4)
                        val check = JSONObject(data)
                        check(!check.getBoolean("Running") && check.getLong("Start") == intendedStart && !ConfigLock.locked.value)
                        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(data.toByteArray()) }
                    }
                    message = "报告已保存"
                } catch (_: Exception) {
                    message = "导出未完成，请检查文件"
                } finally { busy = false }
            }
        }
    }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                if (!busy) report = JSONObject(NativeEngine.nativeDiagnostic(0))
                delay(1500)
            }
        }
    }
    val running = report.optBoolean("Running")
    val total = report.optInt("Total")
    val alerts = report.optInt("Alerts")
    val started = report.optLong("Start")
    val counts = report.optJSONObject("Counts") ?: JSONObject()
    val dropped = report.optInt("Dropped")
    fun act(cmd: Int) {
        if (!ConfigLock.locked.value && !busy) {
            report = JSONObject(NativeEngine.nativeDiagnostic(cmd))
            message = ""
        }
    }
    val title = if (running) "路由诊断 · 记录中" else if (started > 0) "路由诊断 · 已停止" else "路由诊断 · 未开启"
    Card(onClick = { show = true }, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text("$total 条事件 · $alerts 条待核对", style = MaterialTheme.typography.bodySmall)
            }
            Text("查看详情  ›", color = MaterialTheme.colorScheme.primary)
        }
    }
    if (show) ModalBottomSheet(onDismissRequest = { show = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text("仅观察本副本接管的流量。系统默认、工作空间、排除的路由和 VPN 空窗无法覆盖。零告警不代表零泄漏。", style = MaterialTheme.typography.bodySmall)
            if (continuous) {
                Button(onClick = { DiagnosticRecorder.stop.set(true) }) { Text("停止并保存") }
            } else if (locked) Text("解锁后可操作") else {
                if (!running && !busy) Button(onClick = {
                    tree.launch(android.provider.DocumentsContract.buildDocumentUri(DiagnosticRecorder.authority, DiagnosticRecorder.folder))
                }) { Text("连续记录 · 选择日志文件夹") }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !busy && (running || started == 0L), onClick = { act(if (running) 2 else 1) }) {
                        Text(if (running) "停止记录" else "开始记录")
                    }
                    OutlinedButton(enabled = !running && !busy && started > 0, onClick = {
                        intendedStart = started
                        export.launch("DualRoute_diag_$started.json")
                    }) { Text("导出") }
                    TextButton(enabled = !running && !busy && started > 0, onClick = { act(3) }) { Text("清空") }
                }
            }
            if (message.isNotEmpty()) Text(message)
            if (status.isNotBlank()) Text(status)
            Text("连续记录前请在内部存储根目录新建 DualRoute-Logs 文件夹。约每 30 秒或 1024 条保存，单轮约 256 MB。普通记录仅存内存。导出含 UID、时间、端口和会话代号，请勿公开分享。", style = MaterialTheme.typography.bodySmall)
            Text("$total 条事件 · $alerts 条待核对 · 内存已轮换 $dropped 条", color = if (alerts > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            val bytes = report.optJSONArray("TunBytes")
            val traffic = report.optJSONArray("Traffic")
            for (v in listOf(0, 2)) {
                val tx = bytes?.optLong(v) ?: 0
                val rx = bytes?.optLong(v+1) ?: 0
                val names = listOf("6","17",if (v == 0) "1" else "58")
                val totals = names.map { id -> (v..v+1).sumOf { traffic?.optJSONObject(it)?.optJSONObject("Protocols")?.optLong(id) ?: 0L } }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text((if (v == 0) "IPv4" else "IPv6") + "    ↑ $tx B    ↓ $rx B")
                        Text("TCP / UDP / ICMP 包数    " + totals.joinToString(" / "), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            fun number(key: String) = counts.optInt(key).toString()
            Text("放行 " + number("allow") + "    拒绝 " + number("deny") + "    DNS " + number("dns"))
            Text("绑定成功 " + number("bound") + "    绑定失败 " + number("bind_error") + "    保护失败 " + number("protect_error"))
            Text("入口 " + number("ingress") + "    出口核对 " + number("exit_check") + "    恢复 " + number("recovered"))
            Text("最近事件", style = MaterialTheme.typography.titleMedium)
            val events = report.optJSONArray("Events")
            if (events != null) for (i in events.length()-1 downTo 0) {
                val e = events.getJSONObject(i)
                val flag = e.optString("Flag")
                Text(listOf("UID " + e.optInt("UID"), e.optString("Proto"), e.optString("Network"), e.optString("Phase"), e.optString("Reason"), e.optString("Source"), e.optString("Target"), flag)
                    .filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                    color = if (flag.isEmpty()) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}
