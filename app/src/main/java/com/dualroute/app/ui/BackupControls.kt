package com.dualroute.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.dualroute.app.data.*
import kotlinx.coroutines.*

@Composable
internal fun BackupControls(nodes: ProxyNodeStore, policies: PolicyStore,
    onChanged: (String) -> Unit, notify: suspend (String) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var source by remember { mutableStateOf<Uri?>(null) }
    var mode by remember { mutableStateOf("") }
    var output by remember { mutableStateOf<ByteArray?>(null) }
    fun runTask(action: suspend () -> String) {
        busy = true
        scope.launch {
            val message = try { action() }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { "操作失败，请检查密码、文件完整性和存储权限，或重试解锁仓库。" }
            finally { busy = false }
            if (message.isNotEmpty()) notify(message)
        }
    }
    fun write(uri: Uri, bytes: ByteArray) = runTask {
        withContext(Dispatchers.IO) {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        }
        "已导出，请妥善保管备份"
    }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val bytes = output
        output = null
        if (uri != null) {
            if (bytes != null) write(uri, bytes)
            else scope.launch { notify("导出已中断，请重新导出") }
        }
    }
    val json = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runTask {
            val data = policies.exportBackupJson(groups = nodes.currentGroups()).toByteArray()
            withContext(Dispatchers.IO) { requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(data) } }
            "规则已导出，不含节点和订阅"
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) { source = it; mode = "导入完整备份" }
    }
    Text("换机时使用完整备份。一个加密文件包含应用规则、模板、节点凭据、订阅、策略组和网络设置。请单独保管密码，遗忘后无法找回。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({ mode = "导出完整备份" }, Modifier.weight(1f), enabled = !busy) { Text("导出配置") }
        OutlinedButton({ open.launch(arrayOf("*/*")) }, Modifier.weight(1f), enabled = !busy) { Text("导入配置") }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    Row {
        TextButton({ json.launch("DualRoute-rules.json") }, enabled = !busy) { Text("仅导出规则 JSON") }
        TextButton({ mode = "导入旧版 JSON" }, enabled = !busy) { Text("导入旧版 JSON") }
    }
    if (mode.isEmpty()) return
    val legacy = mode == "导入旧版 JSON"
    val exporting = mode == "导出完整备份"
    var value by remember(mode) { mutableStateOf("") }
    var repeat by remember(mode) { mutableStateOf("") }
    fun dismiss() { mode = ""; source = null }
    AlertDialog(onDismissRequest = ::dismiss, title = { Text(mode) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!exporting) Text(if (legacy) "替换规则和设置，合并旧版组与订阅。旧版不含节点凭据，缺失的绑定需手动处理。"
                else "将替换本机配置。新手机需安装对应应用并授权 VPN。运行中的路由需重启后生效。")
            if (legacy) OutlinedTextField(value, { value = it }, label = { Text("粘贴 JSON") }, maxLines = 5)
            else {
                @Composable fun field(v: String, title: String, change: (String) -> Unit) {
                    OutlinedTextField(v, change, singleLine = true, label = { Text(title) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        visualTransformation = PasswordVisualTransformation())
                }
                field(value, if (exporting) "设置密码（至少 8 位）" else "备份密码") { value = it }
                if (exporting) field(repeat, "再次输入密码") { repeat = it }
            }
        }
    }, confirmButton = {
        TextButton(enabled = if (legacy) value.isNotBlank() else value.length >= 8 && (!exporting || repeat == value),
            onClick = {
                val uri = source
                val secret = value.toCharArray()
                value = ""; repeat = ""; dismiss()
                runTask {
                    try {
                        if (exporting) {
                            output = nodes.exportPortable(secret)
                            create.launch("DualRoute.drbackup")
                            ""
                        } else {
                            val result = if (legacy) nodes.restoreLegacy(String(secret)) else {
                                val file = withContext(Dispatchers.IO) {
                                    requireNotNull(resolver.openInputStream(requireNotNull(uri))).use(PortableBackup::read)
                                }
                                nodes.restorePortable(file, secret)
                            }
                            onChanged("备份已恢复")
                            "已恢复 ${result.ruleCount} 条规则、${result.nodeCount} 个节点" +
                                if (result.unresolvedCount > 0) "，${result.unresolvedCount} 项绑定缺失，请检查" else ""
                        }
                    } finally { secret.fill('\u0000') }
                }
            }) { Text(if (exporting) "选择保存位置" else "确认导入") }
    }, dismissButton = { TextButton(::dismiss) { Text("取消") } })
}
