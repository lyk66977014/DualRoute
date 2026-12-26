package com.dualroute.app.ui

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract as Docs
import com.dualroute.app.core.NativeEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

internal object DiagnosticRecorder {
    const val authority = "com.android.externalstorage.documents"
    const val folder = "primary:DualRoute-Logs"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val active = MutableStateFlow(false)
    val status = MutableStateFlow("")
    val stop = AtomicBoolean()
    fun start(context: Context, tree: Uri) {
        if (!active.compareAndSet(false, true)) return
        stop.set(false)
        status.value = "正在检查目录"
        val resolver = context.applicationContext.contentResolver
        scope.launch {
            var started = false
            try {
                require(tree.authority == authority && Docs.getTreeDocumentId(tree) == folder)
                val parent = Docs.buildDocumentUriUsingTree(tree, folder)
                fun command(n: Int) = JSONObject(NativeEngine.nativeDiagnostic(n))
                check(!command(0).getBoolean("Running"))
                val id = command(1).getLong("Start")
                started = true
                var part = 0
                var last = 0L
                var size = 0L
                while (true) {
                    val end = stop.get() || size >= 256L * 1024 * 1024
                    val info = command(if (end) 2 else 0)
                    check(info.getLong("Start") == id)
                    val n = info.getInt("Total") - info.getInt("Archived")
                    if (end || part == 0 || n >= 1024 || (n > 0 && SystemClock.elapsedRealtime() - last >= 30000)) {
                        val bytes = NativeEngine.nativeDiagnostic(5).toByteArray()
                        val name = "DualRoute_diag_" + id + "_part" + (++part).toString().padStart(5, '0') + ".json"
                        val doc = requireNotNull(Docs.createDocument(resolver, parent, "application/json", name))
                        requireNotNull(resolver.openOutputStream(doc, "w")).use { it.write(bytes) }
                        requireNotNull(resolver.openInputStream(doc)).use { check(bytes.contentEquals(it.readBytes())) }
                        val ack = command(6)
                        size += bytes.size
                        last = SystemClock.elapsedRealtime()
                        status.value = (if (!end) "连续记录中" else if (stop.get()) "已停止" else "达到容量上限") +
                            " · 已核验 " + part + " 段 · 缺失 " + ack.getInt("Lost") + " 条"
                    }
                    if (end) break
                    delay(1000)
                }
            } catch (_: Exception) {
                if (started) NativeEngine.nativeDiagnostic(2)
                status.value = if (started) "保存失败，记录已停止，请手动导出内存尾段" else "未开始，请选择内部存储的 DualRoute-Logs"
            } finally {
                active.value = false
            }
        }
    }
}
