package com.dualroute.app.ui

import com.dualroute.app.BuildConfig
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

internal class BackupActions(val busy: Boolean, val export: () -> Unit, val open: () -> Unit)

// Keep launchers and work above the tab animation and lazy settings list.
@Composable
internal fun rememberBackupActions(nodes: ProxyNodeStore,
    onChanged: (String) -> Unit, notify: suspend (String) -> Unit): BackupActions {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<ByteArray?>(null) }
    var prepared by remember { mutableStateOf<ByteArray?>(null) }
    DisposableEffect(Unit) { onDispose {
        prepared?.fill(0)
        pending?.fill(0)
    } }

    fun runTask(action: suspend () -> String) {
        busy = true
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val message = try { action() }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: javax.crypto.AEADBadTagException) { "旧备份密码错误或文件已损坏" }
            catch (_: Exception) { "操作失败，请检查备份文件、存储权限和配置锁状态。" }
            finally { busy = false }
            if (message.isNotEmpty()) notify(message)
        }
    }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val bytes = prepared
        prepared = null
        if (uri == null) {
            bytes?.fill(0)
        } else if (bytes == null) {
            scope.launch { notify("导出已中断，请检查目标文件并重新导出") }
        } else runTask {
            try {
                withContext(Dispatchers.IO) {
                    ConfigLock.editing {
                        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                    }
                }
                "已导出未加密备份，请妥善保管"
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // SAF does not tell us whether the user selected an existing document.
                "导出失败，目标文件可能不完整，请检查后重新导出"
            } finally { bytes.fill(0) }
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runTask {
            var incoming: ByteArray? = null
            try {
                withContext(Dispatchers.IO) {
                    incoming = requireNotNull(resolver.openInputStream(uri)).use(PortableBackup::read)
                    PortableBackup.isEncrypted(requireNotNull(incoming))
                }
                pending = incoming
                incoming = null
                ""
            } finally { incoming?.fill(0) }
        }
    }
    val actions = BackupActions(
        busy = busy || prepared != null || pending != null,
        export = {
            runTask {
                // Do all fallible credential reads and validation before SAF creates a document.
                var outgoing: ByteArray? = null
                try {
                    withContext(Dispatchers.IO) { outgoing = nodes.exportPortable() }
                    prepared = outgoing
                    create.launch(PortableBackup.filename(BuildConfig.VERSION_NAME))
                    outgoing = null
                    ""
                } finally {
                    if (outgoing != null) {
                        outgoing?.fill(0)
                        prepared = null
                    }
                }
            }
        },
        open = { open.launch(arrayOf("*/*")) },
    )
    val file = pending ?: return actions
    val encrypted = remember(file) { PortableBackup.isEncrypted(file) }
    var value by remember(file) { mutableStateOf("") }
    fun dismiss() { file.fill(0); pending = null }
    AlertDialog(onDismissRequest = ::dismiss, title = { Text("导入完整备份") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("将替换本机配置。请仅导入可信备份。新手机需安装对应应用并授权 VPN。运行中的路由需重启后生效。")
            if (encrypted) {
                OutlinedTextField(value, { value = it }, singleLine = true, label = { Text("旧备份密码") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation())
            }
        }
    }, confirmButton = {
        TextButton(enabled = !encrypted || value.length >= 8, onClick = {
            val secret = if (encrypted) value.toCharArray() else null
            value = ""
            pending = null
            runTask {
                try {
                    val result = nodes.restorePortable(file, secret) { onChanged("备份已恢复") }
                    "已恢复 ${result.ruleCount} 条规则、${result.nodeCount} 个节点" +
                        if (result.unresolvedCount > 0) "，${result.unresolvedCount} 项绑定缺失，请检查" else ""
                } finally {
                    file.fill(0)
                    secret?.fill('\u0000')
                }
            }
        }) { Text("确认导入") }
    }, dismissButton = { TextButton(::dismiss) { Text("取消") } })
    return actions
}

@Composable
internal fun BackupControls(actions: BackupActions) {
    Text("完整备份未加密，包含节点密码、订阅链接和全部路由配置。请保存在安全位置，勿分享给他人。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(actions.export, Modifier.weight(1f), enabled = !actions.busy) { Text("导出配置") }
        OutlinedButton(actions.open, Modifier.weight(1f), enabled = !actions.busy) { Text("导入配置") }
    }
    if (actions.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
}
