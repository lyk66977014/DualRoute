package com.dualroute.app.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

/**
 * Undo log for the encrypted catalog. Only existing ciphertext is copied.
 * DataStore commits the transaction ID together with the rules as the last step.
 * Replaying the same undo log twice is safe after an interrupted recovery.
 */
internal class CatalogJournal(dir: File, private val files: List<File>) {
    private val folder = File(dir, "catalog-undo")
    private val marker = File(folder, "pending")

    private fun copy(from: File, to: File) {
        FileOutputStream(to).use { out ->
            from.inputStream().use { it.copyTo(out) }
            out.fd.sync()
        }
    }

    fun begin(): String {
        check(!marker.exists())
        check(folder.isDirectory || folder.mkdir())
        files.forEachIndexed { index, file ->
            val saved = File(folder, "old-$index")
            if (file.exists()) copy(file, saved) else if (saved.exists()) check(saved.delete())
        }
        val id = UUID.randomUUID().toString()
        val tmp = File(folder, "next")
        FileOutputStream(tmp).use { it.write(id.toByteArray()); it.fd.sync() }
        defaultAtomicFileReplace(tmp, marker)
        return id
    }

    fun pending() = marker.exists()

    fun recover(committed: String?) {
        if (!pending()) return
        if (marker.readText() != committed) {
            files.forEachIndexed { index, file ->
                val saved = File(folder, "old-$index")
                if (saved.exists()) {
                    val tmp = File(folder, "rollback")
                    copy(saved, tmp)
                    defaultAtomicFileReplace(tmp, file)
                } else if (file.exists() && !file.delete()) {
                    throw IOException("无法回滚本机配置，请检查存储空间")
                }
            }
        }
        if (!marker.delete()) throw IOException("无法完成配置事务")
        files.indices.forEach { File(folder, "old-$it").delete() }
    }
}
