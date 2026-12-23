package com.dualroute.app.data

import android.content.Context
import android.util.Log
import com.dualroute.app.model.DEFAULT_URL_TEST_INTERVAL_SEC
import com.dualroute.app.model.DEFAULT_URL_TEST_TOLERANCE_MS
import com.dualroute.app.model.DEFAULT_URL_TEST_URL
import com.dualroute.app.model.ProxyGroupConfig
import com.dualroute.app.model.ProxyGroupMode
import com.dualroute.app.model.ProxyNodeConfig
import com.dualroute.app.model.ProxyProtocol
import com.dualroute.app.model.SubscriptionConfig
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

enum class EncryptedStoreStatus {
    EMPTY,
    READY,
    BACKUP_READ_ONLY,
    KEY_UNAVAILABLE,
    CIPHERTEXT_UNREADABLE,
}

data class EncryptedStoreHealth(
    val status: EncryptedStoreStatus = EncryptedStoreStatus.EMPTY,
    val message: String? = null,
    val affectedStores: Set<String> = emptySet(),
) {
    val isLocked: Boolean
        get() = status == EncryptedStoreStatus.KEY_UNAVAILABLE ||
            status == EncryptedStoreStatus.CIPHERTEXT_UNREADABLE ||
            status == EncryptedStoreStatus.BACKUP_READ_ONLY
}

class ProxyStoreLockedException(
    val status: EncryptedStoreStatus,
    message: String,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)

internal interface VaultCryptoBackend {
    /**
     * Resolves an [Aead] primitive without deleting or overwriting any existing key material.
     * Throws [ProxyStoreLockedException] with [EncryptedStoreStatus.KEY_UNAVAILABLE] if an
     * existing Keystore-backed keyset or existing ciphertext cannot currently be unlocked.
     */
    fun getAead(hasExistingCiphertext: Boolean): Aead

    fun resetCache()
}

internal typealias AtomicFileReplacer = (src: File, dst: File) -> Unit

internal fun defaultAtomicFileReplace(src: File, dst: File) {
    try {
        Files.move(
            src.toPath(),
            dst.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
        )
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(
            src.toPath(),
            dst.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
        )
    }
}

private class AndroidKeystoreVaultBackend(
    private val context: Context,
    private val keysetName: String,
    private val localKeysetName: String,
    private val prefFile: String,
    private val masterKeyUri: String,
) : VaultCryptoBackend {

    @Volatile
    private var cachedAead: Aead? = null

    override fun resetCache() {
        synchronized(this) {
            cachedAead = null
        }
    }

    override fun getAead(hasExistingCiphertext: Boolean): Aead {
        cachedAead?.let { return it }
        synchronized(this) {
            cachedAead?.let { return it }
            AeadConfig.register()
            val prefs = context.getSharedPreferences(prefFile, Context.MODE_PRIVATE)
            val hasPrimaryKeyset = prefs.contains(keysetName)
            val hasLegacyLocalKeyset = prefs.contains(localKeysetName)

            // Compatibility path: if a legacy device without Keystore previously stored data under
            // the app-private local keyset and never created a Keystore-backed keyset, keep reading it.
            if (!hasPrimaryKeyset && hasLegacyLocalKeyset) {
                val localHandle = runCatching {
                    AndroidKeysetManager.Builder()
                        .withSharedPref(context, localKeysetName, prefFile)
                        .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
                        .build()
                        .keysetHandle
                }.getOrElse { e ->
                    throw ProxyStoreLockedException(
                        EncryptedStoreStatus.KEY_UNAVAILABLE,
                        "本地加密密钥暂不可用，已保护原有数据，请重试：${e.message}",
                        e,
                    )
                }
                val aead = localHandle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
                cachedAead = aead
                return aead
            }

            val handle = try {
                AndroidKeysetManager.Builder()
                    .withSharedPref(context, keysetName, prefFile)
                    .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
                    .withMasterKeyUri(masterKeyUri)
                    .build()
                    .keysetHandle
            } catch (e: Exception) {
                // CRITICAL: If a Keystore-backed keyset or any ciphertext file ALREADY exists,
                // NEVER fall back to generating a new local keyset and NEVER delete existing key material.
                if (hasPrimaryKeyset || hasExistingCiphertext) {
                    throw ProxyStoreLockedException(
                        EncryptedStoreStatus.KEY_UNAVAILABLE,
                        "Android Keystore 密钥暂不可用，已保留原有加密文件与密钥材料，请稍后重试",
                        e,
                    )
                }
                // Genuine first-time empty setup on an environment lacking Keystore support.
                try {
                    Log.w("DualRouteNodeStore", "Keystore unavailable on fresh install, using app-private keyset: ${e.message}")
                    AndroidKeysetManager.Builder()
                        .withSharedPref(context, localKeysetName, prefFile)
                        .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
                        .build()
                        .keysetHandle
                } catch (fallbackErr: Exception) {
                    throw ProxyStoreLockedException(
                        EncryptedStoreStatus.KEY_UNAVAILABLE,
                        "加密密钥初始化失败，请重试：${fallbackErr.message}",
                        fallbackErr,
                    )
                }
            }

            val aead = handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
            cachedAead = aead
            return aead
        }
    }
}

/**
 * Local encrypted proxy node, subscription & group store backed by Google Tink + Android Keystore (AES256-GCM).
 *
 * Security invariants:
 * - Clearly distinguishes first-launch EMPTY, transient KEY_UNAVAILABLE, and CIPHERTEXT_UNREADABLE.
 * - Never deletes or overwrites existing ciphertext or keyset material when Keystore or decryption fails.
 * - Blocks all mutating operations while locked so subscription refresh / save cannot wipe existing data.
 * - Writes use durable fsync + `.bak` last-known-good preservation + atomic file replacement.
 */
class ProxyNodeStore internal constructor(
    private val baseDir: File,
    private val cryptoBackend: VaultCryptoBackend,
    private val sharedState: StoreRuntimeState,
    private val atomicReplace: AtomicFileReplacer = ::defaultAtomicFileReplace,
    private val onLogWarn: (String) -> Unit = { msg -> Log.w(TAG, msg) },
    private val onLogError: (String) -> Unit = { msg -> Log.e(TAG, msg) },
) {

    constructor(context: Context) : this(
        baseDir = context.filesDir,
        cryptoBackend = AndroidKeystoreVaultBackend(
            context = context.applicationContext,
            keysetName = KEYSET_NAME,
            localKeysetName = KEYSET_NAME + "_local",
            prefFile = KEYSET_PREF_FILE,
            masterKeyUri = MASTER_KEY_URI,
        ),
        sharedState = globalState,
    )

    internal class StoreRuntimeState {
        val lock = Mutex()
        val nodesFlow = MutableStateFlow<List<ProxyNodeConfig>>(emptyList())
        val subsFlow = MutableStateFlow<List<SubscriptionConfig>>(emptyList())
        val groupsFlow = MutableStateFlow<List<ProxyGroupConfig>>(emptyList())
        val healthFlow = MutableStateFlow(EncryptedStoreHealth())

        @Volatile
        var loadedOnce = false

        @Volatile
        var subsLoadedOnce = false

        @Volatile
        var groupsLoadedOnce = false

        val storeErrors = LinkedHashMap<String, Pair<EncryptedStoreStatus, String>>()
    }

    companion object {
        private const val TAG = "DualRouteNodeStore"
        private const val KEYSET_NAME = "dualroute_proxy_keyset"
        private const val KEYSET_PREF_FILE = "dualroute_proxy_keyset_prefs"
        private const val MASTER_KEY_URI = "android-keystore://dualroute_proxy_master_key"
        internal const val STORE_FILE_NAME = "proxy_nodes.enc"
        internal const val SUBS_FILE_NAME = "proxy_subscriptions.enc"
        internal const val GROUPS_FILE_NAME = "proxy_groups.enc"
        private val AAD_NODES = "dualroute_proxy_nodes_v1".toByteArray(StandardCharsets.UTF_8)
        private val AAD_SUBS = "dualroute_proxy_subs_v1".toByteArray(StandardCharsets.UTF_8)
        private val AAD_GROUPS = "dualroute_proxy_groups_v1".toByteArray(StandardCharsets.UTF_8)

        private val globalState = StoreRuntimeState()
    }

    val nodesFlow: StateFlow<List<ProxyNodeConfig>> = sharedState.nodesFlow.asStateFlow()
    val subscriptionsFlow: StateFlow<List<SubscriptionConfig>> = sharedState.subsFlow.asStateFlow()
    val groupsFlow: StateFlow<List<ProxyGroupConfig>> = sharedState.groupsFlow.asStateFlow()
    val storeHealthFlow: StateFlow<EncryptedStoreHealth> = sharedState.healthFlow.asStateFlow()

    private val storeFile: File get() = File(baseDir, STORE_FILE_NAME)
    private val subsFile: File get() = File(baseDir, SUBS_FILE_NAME)
    private val groupsFile: File get() = File(baseDir, GROUPS_FILE_NAME)

    private fun backupFileOf(target: File): File = File(baseDir, "${target.name}.bak")

    private fun hasAnyExistingCiphertext(): Boolean {
        return listOf(storeFile, subsFile, groupsFile).any { f ->
            f.exists() || backupFileOf(f).exists()
        }
    }

    private fun getAead(): Aead = cryptoBackend.getAead(hasExistingCiphertext = hasAnyExistingCiphertext())

    private fun recordStoreSuccessLocked(storeKey: String) {
        sharedState.storeErrors.remove(storeKey)
        refreshHealthLocked()
    }

    private fun recordStoreFailureLocked(storeKey: String, status: EncryptedStoreStatus, message: String) {
        sharedState.storeErrors[storeKey] = status to message
        refreshHealthLocked()
    }

    private fun refreshHealthLocked() {
        if (sharedState.storeErrors.isEmpty()) {
            val status = if (hasAnyExistingCiphertext()) EncryptedStoreStatus.READY else EncryptedStoreStatus.EMPTY
            sharedState.healthFlow.value = EncryptedStoreHealth(status = status, message = null, affectedStores = emptySet())
            return
        }
        val hasKeyError = sharedState.storeErrors.values.any { it.first == EncryptedStoreStatus.KEY_UNAVAILABLE }
        val hasUnreadable = sharedState.storeErrors.values.any { it.first == EncryptedStoreStatus.CIPHERTEXT_UNREADABLE }
        val status = when {
            hasKeyError -> EncryptedStoreStatus.KEY_UNAVAILABLE
            hasUnreadable -> EncryptedStoreStatus.CIPHERTEXT_UNREADABLE
            else -> EncryptedStoreStatus.BACKUP_READ_ONLY
        }
        val firstMsg = sharedState.storeErrors.values.firstOrNull { it.first == status }?.second
            ?: sharedState.storeErrors.values.first().second
        sharedState.healthFlow.value = EncryptedStoreHealth(
            status = status,
            message = firstMsg,
            affectedStores = sharedState.storeErrors.keys.toSet(),
        )
    }

    private fun assertWritableLocked() {
        val health = sharedState.healthFlow.value
        if (health.isLocked) {
            throw ProxyStoreLockedException(
                health.status,
                health.message ?: "加密仓库已锁定保护原有密文，请先重试解锁",
            )
        }
    }

    /**
     * Retries unlocking the Keystore/AEAD keyset and re-reading all three encrypted stores.
     * Restores full data and lifts the write lock if a transient Keystore error has cleared.
     */
    suspend fun retryUnlock(): Result<Unit> = withContext(Dispatchers.IO) {
        sharedState.lock.withLock {
            cryptoBackend.resetCache()
            sharedState.loadedOnce = false
            sharedState.subsLoadedOnce = false
            sharedState.groupsLoadedOnce = false
            sharedState.storeErrors.clear()

            val nodes = readStoreSafeLocked("nodes", storeFile, AAD_NODES, ::decodeNodes)
            val subs = readStoreSafeLocked("subscriptions", subsFile, AAD_SUBS, ::decodeSubs)
            val groups = readStoreSafeLocked("groups", groupsFile, AAD_GROUPS, ::decodeGroups)

            if (nodes != null) {
                sharedState.nodesFlow.value = nodes
                sharedState.loadedOnce = true
            }
            if (subs != null) {
                sharedState.subsFlow.value = subs
                sharedState.subsLoadedOnce = true
            }
            if (groups != null) {
                sharedState.groupsFlow.value = groups
                sharedState.groupsLoadedOnce = true
            }

            val health = sharedState.healthFlow.value
            if (health.isLocked) {
                Result.failure(
                    ProxyStoreLockedException(
                        health.status,
                        health.message ?: "加密仓库仍无法解锁，原有密文已保留",
                    )
                )
            } else {
                Result.success(Unit)
            }
        }
    }

    suspend fun currentNodes(): List<ProxyNodeConfig> = withContext(Dispatchers.IO) {
        sharedState.lock.withLock {
            if (!sharedState.loadedOnce) {
                val read = readStoreSafeLocked("nodes", storeFile, AAD_NODES, ::decodeNodes)
                if (read != null) {
                    sharedState.nodesFlow.value = read
                    sharedState.loadedOnce = true
                }
            }
            sharedState.nodesFlow.value
        }
    }

    suspend fun currentSubscriptions(): List<SubscriptionConfig> = withContext(Dispatchers.IO) {
        sharedState.lock.withLock {
            if (!sharedState.subsLoadedOnce) {
                val read = readStoreSafeLocked("subscriptions", subsFile, AAD_SUBS, ::decodeSubs)
                if (read != null) {
                    sharedState.subsFlow.value = read
                    sharedState.subsLoadedOnce = true
                }
            }
            sharedState.subsFlow.value
        }
    }

    suspend fun currentGroups(): List<ProxyGroupConfig> = withContext(Dispatchers.IO) {
        sharedState.lock.withLock {
            if (!sharedState.groupsLoadedOnce) {
                val read = readStoreSafeLocked("groups", groupsFile, AAD_GROUPS, ::decodeGroups)
                if (read != null) {
                    sharedState.groupsFlow.value = read
                    sharedState.groupsLoadedOnce = true
                }
            }
            sharedState.groupsFlow.value
        }
    }

    suspend fun saveGroup(group: ProxyGroupConfig) = withContext(Dispatchers.IO) {
        sharedState.lock.withLock {
            assertWritableLocked()
            val list = readGroupsOrThrowLocked().toMutableList()
            val idx = list.indexOfFirst { it.id == group.id }
            if (idx >= 0) list[idx] = group else list.add(group)
            writeGroupsLocked(list)
            sharedState.groupsFlow.value = list
            sharedState.groupsLoadedOnce = true
        }
    }

    suspend fun deleteGroup(groupId: String) = withContext(Dispatchers.IO) {
        sharedState.lock.withLock {
            assertWritableLocked()
            val list = readGroupsOrThrowLocked().filterNot { it.id == groupId }
            writeGroupsLocked(list)
            sharedState.groupsFlow.value = list
            sharedState.groupsLoadedOnce = true
        }
    }

    suspend fun pruneNodeIdsFromGroups(removedIds: Set<String>) = withContext(Dispatchers.IO) {
        if (removedIds.isEmpty()) return@withContext
        sharedState.lock.withLock {
            assertWritableLocked()
            val existing = readGroupsOrThrowLocked()
            var changed = false
            val updated = existing.map { g ->
                val kept = g.nodeIds.filterNot { it in removedIds }
                if (kept.size != g.nodeIds.size) {
                    changed = true
                    g.copy(nodeIds = kept)
                } else g
            }
            if (changed) {
                writeGroupsLocked(updated)
                sharedState.groupsFlow.value = updated
                sharedState.groupsLoadedOnce = true
            }
        }
    }

    suspend fun saveNode(node: ProxyNodeConfig) = withContext(Dispatchers.IO) {
        sharedState.lock.withLock {
            assertWritableLocked()
            val list = readNodesOrThrowLocked().toMutableList()
            val idx = list.indexOfFirst { it.id == node.id }
            if (idx >= 0) {
                list[idx] = node
            } else {
                list.add(node)
            }
            writeNodesLocked(list)
            sharedState.nodesFlow.value = list
            sharedState.loadedOnce = true
        }
    }

    suspend fun addNodesBatch(newNodes: List<ProxyNodeConfig>) = withContext(Dispatchers.IO) {
        if (newNodes.isEmpty()) return@withContext
        sharedState.lock.withLock {
            assertWritableLocked()
            val list = readNodesOrThrowLocked().toMutableList()
            list.addAll(newNodes)
            writeNodesLocked(list)
            sharedState.nodesFlow.value = list
            sharedState.loadedOnce = true
        }
    }

    suspend fun deleteNode(id: String) = withContext(Dispatchers.IO) {
        sharedState.lock.withLock {
            assertWritableLocked()
            val list = readNodesOrThrowLocked().filterNot { it.id == id }
            writeNodesLocked(list)
            sharedState.nodesFlow.value = list
            sharedState.loadedOnce = true
        }
    }

    suspend fun saveSubscription(sub: SubscriptionConfig) = withContext(Dispatchers.IO) {
        sharedState.lock.withLock {
            assertWritableLocked()
            val list = readSubsOrThrowLocked().toMutableList()
            val idx = list.indexOfFirst { it.id == sub.id }
            if (idx >= 0) list[idx] = sub else list.add(sub)
            writeSubsLocked(list)
            sharedState.subsFlow.value = list
            sharedState.subsLoadedOnce = true
        }
    }

    /**
     * Replaces all nodes belonging to [sub.id] with [newNodes] while preserving existing node IDs
     * for matching nodes so per-app proxy bindings survive subscription refreshes.
     * Returns ONLY the IDs of truly removed nodes.
     */
    suspend fun replaceSubscriptionNodes(
        sub: SubscriptionConfig,
        newNodes: List<ProxyNodeConfig>,
    ): List<String> = withContext(Dispatchers.IO) {
        sharedState.lock.withLock {
            assertWritableLocked()
            val existing = readNodesOrThrowLocked()
            val subs = readSubsOrThrowLocked().toMutableList()
            val oldSubNodes = existing.filter { it.subscriptionId == sub.id }
            val keptOther = existing.filterNot { it.subscriptionId == sub.id }

            // Preserve existing node IDs across refresh:
            // Pass 1: exact (protocol, host, port, name)
            // Pass 2: same (protocol, name) - handles server IP/port rotation with stable node label
            // Pass 3: same (protocol, host, port) - handles minor label rename on same server
            val remainingOld = oldSubNodes.toMutableList()
            val matchedIds = arrayOfNulls<String>(newNodes.size)

            fun claimOld(predicate: (ProxyNodeConfig, ProxyNodeConfig) -> Boolean) {
                for (i in newNodes.indices) {
                    if (matchedIds[i] != null) continue
                    val nn = newNodes[i]
                    val oldIdx = remainingOld.indexOfFirst { old -> predicate(old, nn) }
                    if (oldIdx >= 0) {
                        matchedIds[i] = remainingOld.removeAt(oldIdx).id
                    }
                }
            }
            claimOld { o, n ->
                o.protocol == n.protocol &&
                    o.host.equals(n.host, ignoreCase = true) &&
                    o.port == n.port &&
                    o.name.trim() == n.name.trim()
            }
            claimOld { o, n ->
                o.protocol == n.protocol &&
                    o.name.trim().isNotEmpty() &&
                    o.name.trim() == n.name.trim()
            }
            claimOld { o, n ->
                o.protocol == n.protocol &&
                    o.host.equals(n.host, ignoreCase = true) &&
                    o.port == n.port
            }

            val stabilizedNewNodes = newNodes.mapIndexed { idx, nn ->
                val preservedId = matchedIds[idx]
                if (preservedId != null) nn.copy(id = preservedId) else nn
            }
            val removedIds = remainingOld.map { it.id }

            val merged = keptOther + stabilizedNewNodes
            writeNodesLocked(merged)
            sharedState.nodesFlow.value = merged
            sharedState.loadedOnce = true

            val updatedSub = sub.copy(
                lastUpdatedAt = System.currentTimeMillis(),
                nodeCount = stabilizedNewNodes.size,
            )
            val idx = subs.indexOfFirst { it.id == sub.id }
            if (idx >= 0) subs[idx] = updatedSub else subs.add(updatedSub)
            writeSubsLocked(subs)
            sharedState.subsFlow.value = subs
            sharedState.subsLoadedOnce = true

            removedIds
        }
    }

    /**
     * Deletes subscription [subId] and all nodes imported from it. Returns IDs of deleted nodes.
     */
    suspend fun deleteSubscription(subId: String): List<String> = withContext(Dispatchers.IO) {
        sharedState.lock.withLock {
            assertWritableLocked()
            val subs = readSubsOrThrowLocked().filterNot { it.id == subId }
            val existing = readNodesOrThrowLocked()
            val removedIds = existing.filter { it.subscriptionId == subId }.map { it.id }
            val kept = existing.filterNot { it.subscriptionId == subId }

            writeSubsLocked(subs)
            sharedState.subsFlow.value = subs
            sharedState.subsLoadedOnce = true

            writeNodesLocked(kept)
            sharedState.nodesFlow.value = kept
            sharedState.loadedOnce = true
            removedIds
        }
    }

    private fun <T> readStoreSafeLocked(
        storeKey: String,
        target: File,
        aad: ByteArray,
        decoder: (String) -> List<T>,
    ): List<T>? {
        return try {
            readStoreOrThrowLocked(storeKey, target, aad, decoder)
        } catch (e: ProxyStoreLockedException) {
            onLogError("Encrypted store '$storeKey' locked (${e.status}): ${e.message}")
            null
        }
    }

    private fun <T> readStoreOrThrowLocked(
        storeKey: String,
        target: File,
        aad: ByteArray,
        decoder: (String) -> List<T>,
    ): List<T> {
        val bak = backupFileOf(target)
        val hasTarget = target.exists()
        val hasBak = bak.exists()

        if (!hasTarget && !hasBak) {
            // Genuine first-launch empty state (no encrypted file on disk).
            recordStoreSuccessLocked(storeKey)
            return emptyList()
        }

        val aead = try {
            getAead()
        } catch (e: ProxyStoreLockedException) {
            recordStoreFailureLocked(storeKey, e.status, e.message ?: "密钥暂不可用")
            throw e
        } catch (e: Exception) {
            val msg = "Android Keystore 密钥暂不可用，已保护原有加密数据，请重试"
            recordStoreFailureLocked(storeKey, EncryptedStoreStatus.KEY_UNAVAILABLE, msg)
            throw ProxyStoreLockedException(EncryptedStoreStatus.KEY_UNAVAILABLE, msg, e)
        }

        var primaryErr: Throwable? = null
        if (hasTarget) {
            try {
                val plain = aead.decrypt(target.readBytes(), aad).toString(StandardCharsets.UTF_8)
                val decoded = decoder(plain)
                recordStoreSuccessLocked(storeKey)
                return decoded
            } catch (e: Throwable) {
                primaryErr = e
                onLogWarn("Primary encrypted file '${target.name}' unreadable (${e.message}); trying backup")
            }
        }

        if (hasBak) {
            try {
                val bakBytes = bak.readBytes()
                val plain = aead.decrypt(bakBytes, aad).toString(StandardCharsets.UTF_8)
                val decoded = decoder(plain)
                // Attempt to repair primary file from the last intact backup.
                // CRITICAL: If primary repair fails, enter BACKUP_READ_ONLY (write-locked) so a
                // subsequent write can NEVER snapshot the still-corrupt primary over the only valid `.bak`.
                val repairTmp = File(baseDir, "${target.name}.recover.tmp")
                val repairOk = runCatching {
                    writeFileDurable(repairTmp, bakBytes)
                    atomicReplace(repairTmp, target)
                    // Verify the restored primary decrypts cleanly before lifting the read-only guard.
                    aead.decrypt(target.readBytes(), aad)
                }.onFailure { err ->
                    runCatching { if (repairTmp.exists()) repairTmp.delete() }
                    onLogError("Primary '${target.name}' repair from valid backup failed: ${err.message}")
                }.isSuccess

                if (repairOk) {
                    recordStoreSuccessLocked(storeKey)
                } else {
                    val msg = "主密文（${target.name}）损坏且自动修复失败；已从唯一有效备份只读恢复并阻止写入覆盖，请点击重试修复"
                    recordStoreFailureLocked(storeKey, EncryptedStoreStatus.BACKUP_READ_ONLY, msg)
                }
                return decoded
            } catch (bakErr: Throwable) {
                onLogError("Backup encrypted file '${bak.name}' also unreadable: ${bakErr.message}")
                if (primaryErr == null) primaryErr = bakErr
            }
        }

        val msg = "已有密文文件（${target.name}）无法解密或校验失败；已保留原文件与密钥并阻止覆盖，请点击重试"
        recordStoreFailureLocked(storeKey, EncryptedStoreStatus.CIPHERTEXT_UNREADABLE, msg)
        throw ProxyStoreLockedException(EncryptedStoreStatus.CIPHERTEXT_UNREADABLE, msg, primaryErr)
    }

    private fun readNodesOrThrowLocked(): List<ProxyNodeConfig> =
        readStoreOrThrowLocked("nodes", storeFile, AAD_NODES, ::decodeNodes)

    private fun readSubsOrThrowLocked(): List<SubscriptionConfig> =
        readStoreOrThrowLocked("subscriptions", subsFile, AAD_SUBS, ::decodeSubs)

    private fun readGroupsOrThrowLocked(): List<ProxyGroupConfig> =
        readStoreOrThrowLocked("groups", groupsFile, AAD_GROUPS, ::decodeGroups)

    private fun writeNodesLocked(list: List<ProxyNodeConfig>) {
        val plain = encodeNodes(list).toByteArray(StandardCharsets.UTF_8)
        writeAtomicEncrypted(storeFile, plain, AAD_NODES)
        recordStoreSuccessLocked("nodes")
    }

    private fun writeSubsLocked(list: List<SubscriptionConfig>) {
        val plain = encodeSubs(list).toByteArray(StandardCharsets.UTF_8)
        writeAtomicEncrypted(subsFile, plain, AAD_SUBS)
        recordStoreSuccessLocked("subscriptions")
    }

    private fun writeGroupsLocked(list: List<ProxyGroupConfig>) {
        val plain = encodeGroups(list).toByteArray(StandardCharsets.UTF_8)
        writeAtomicEncrypted(groupsFile, plain, AAD_GROUPS)
        recordStoreSuccessLocked("groups")
    }

    private fun writeFileDurable(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        FileOutputStream(file).use { fos ->
            fos.write(bytes)
            fos.flush()
            fos.fd.sync()
        }
    }

    /**
     * Durable, recoverable atomic write:
     * 1) Encrypt and write full new ciphertext to `<target>.tmp` with `fsync`.
     * 2) Only if existing `target` passes AEAD decryption verification, snapshot it into `<target>.bak`
     *    (via `.bak.tmp` + `fsync` + atomic move). Never overwrite a valid `.bak` with unverified/corrupt bytes.
     * 3) Atomically replace `target` with `<target>.tmp`.
     * If interrupted at any step, either `target` or `<target>.bak` retains the last complete valid ciphertext.
     */
    private fun writeAtomicEncrypted(target: File, plain: ByteArray, aad: ByteArray) {
        val aead = getAead()
        val cipherBytes = aead.encrypt(plain, aad)
        val tmp = File(baseDir, "${target.name}.tmp")
        val bak = backupFileOf(target)
        val bakTmp = File(baseDir, "${target.name}.bak.tmp")
        try {
            writeFileDurable(tmp, cipherBytes)
            if (target.exists() && target.length() > 0L) {
                val existingBytes = target.readBytes()
                val primaryVerified = runCatching { aead.decrypt(existingBytes, aad) }.isSuccess
                if (primaryVerified) {
                    writeFileDurable(bakTmp, existingBytes)
                    atomicReplace(bakTmp, bak)
                } else {
                    onLogWarn("Refusing to overwrite '${bak.name}' with unverified primary '${target.name}'")
                    if (bak.exists()) {
                        throw ProxyStoreLockedException(
                            EncryptedStoreStatus.BACKUP_READ_ONLY,
                            "主密文（${target.name}）校验异常，已保护现有有效备份并阻止覆盖，请点击重试修复",
                        )
                    }
                }
            }
            atomicReplace(tmp, target)
        } catch (e: ProxyStoreLockedException) {
            runCatching { if (tmp.exists()) tmp.delete() }
            runCatching { if (bakTmp.exists()) bakTmp.delete() }
            throw e
        } catch (e: Throwable) {
            runCatching { if (tmp.exists()) tmp.delete() }
            runCatching { if (bakTmp.exists()) bakTmp.delete() }
            throw if (e is IOException) e else IOException("加密文件原子写入失败: ${e.message}", e)
        }
    }

    private fun encodeNodes(nodes: List<ProxyNodeConfig>): String {
        val arr = JSONArray()
        for (n in nodes) {
            arr.put(
                JSONObject()
                    .put("id", n.id)
                    .put("name", n.name)
                    .put("protocol", n.protocol.key)
                    .put("host", n.host)
                    .put("port", n.port)
                    .put("username", n.username)
                    .put("password", n.password)
                    .put("udpEnabled", n.udpEnabled)
                    .put("uuid", n.uuid)
                    .put("flow", n.flow)
                    .put("encryption", n.encryption)
                    .put("network", n.network)
                    .put("security", n.security)
                    .put("sni", n.sni)
                    .put("fingerprint", n.fingerprint)
                    .put("publicKey", n.publicKey)
                    .put("shortId", n.shortId)
                    .put("spiderX", n.spiderX)
                    .put("alpn", n.alpn)
                    .put("allowInsecure", n.allowInsecure)
                    .put("pinSha256", n.pinSha256)
                    .put("transportHost", n.transportHost)
                    .put("transportPath", n.transportPath)
                    .put("transportMode", n.transportMode)
                    .put("hy2Obfs", n.hy2Obfs)
                    .put("hy2ObfsPassword", n.hy2ObfsPassword)
                    .put("hy2Ports", n.hy2Ports)
                    .put("hy2UpMbps", n.hy2UpMbps)
                    .put("hy2DownMbps", n.hy2DownMbps)
                    .put("subscriptionId", n.subscriptionId)
                    .put("subscriptionName", n.subscriptionName)
            )
        }
        return arr.toString()
    }

    private fun decodeNodes(raw: String): List<ProxyNodeConfig> {
        val arr = JSONArray(raw)
        val out = ArrayList<ProxyNodeConfig>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            val host = o.optString("host")
            val port = o.optInt("port", 0)
            if (id.isBlank() || host.isBlank() || port !in 1..65535) continue
            val protocol = ProxyProtocol.fromKey(o.optString("protocol"))
            out.add(
                ProxyNodeConfig(
                    id = id,
                    name = o.optString("name").ifBlank { host },
                    protocol = protocol,
                    host = host,
                    port = port,
                    username = o.optString("username"),
                    password = o.optString("password"),
                    udpEnabled = o.optBoolean("udpEnabled", protocol.supportsUdpDefault),
                    uuid = o.optString("uuid"),
                    flow = o.optString("flow"),
                    encryption = o.optString("encryption"),
                    network = o.optString("network").ifBlank { "tcp" },
                    security = o.optString("security").ifBlank { "none" },
                    sni = o.optString("sni"),
                    fingerprint = o.optString("fingerprint"),
                    publicKey = o.optString("publicKey"),
                    shortId = o.optString("shortId"),
                    spiderX = o.optString("spiderX"),
                    alpn = o.optString("alpn"),
                    allowInsecure = o.optBoolean("allowInsecure", false),
                    pinSha256 = o.optString("pinSha256"),
                    transportHost = o.optString("transportHost"),
                    transportPath = o.optString("transportPath"),
                    transportMode = o.optString("transportMode"),
                    hy2Obfs = o.optString("hy2Obfs"),
                    hy2ObfsPassword = o.optString("hy2ObfsPassword"),
                    hy2Ports = o.optString("hy2Ports"),
                    hy2UpMbps = o.optInt("hy2UpMbps", 0),
                    hy2DownMbps = o.optInt("hy2DownMbps", 0),
                    subscriptionId = o.optString("subscriptionId"),
                    subscriptionName = o.optString("subscriptionName"),
                )
            )
        }
        return out
    }

    private fun encodeSubs(subs: List<SubscriptionConfig>): String {
        val arr = JSONArray()
        for (s in subs) {
            arr.put(
                JSONObject()
                    .put("id", s.id)
                    .put("name", s.name)
                    .put("url", s.url)
                    .put("userAgent", s.userAgent)
                    .put("lastUpdatedAt", s.lastUpdatedAt)
                    .put("nodeCount", s.nodeCount)
                    .put("uploadBytes", s.uploadBytes)
                    .put("downloadBytes", s.downloadBytes)
                    .put("totalBytes", s.totalBytes)
                    .put("expireEpochSec", s.expireEpochSec)
            )
        }
        return arr.toString()
    }

    private fun decodeSubs(raw: String): List<SubscriptionConfig> {
        val arr = JSONArray(raw)
        val out = ArrayList<SubscriptionConfig>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            val url = o.optString("url")
            if (id.isBlank() || url.isBlank()) continue
            out.add(
                SubscriptionConfig(
                    id = id,
                    name = o.optString("name").ifBlank { "订阅" },
                    url = url,
                    userAgent = o.optString("userAgent"),
                    lastUpdatedAt = o.optLong("lastUpdatedAt", 0L),
                    nodeCount = o.optInt("nodeCount", 0),
                    uploadBytes = o.optLong("uploadBytes", -1L),
                    downloadBytes = o.optLong("downloadBytes", -1L),
                    totalBytes = o.optLong("totalBytes", -1L),
                    expireEpochSec = o.optLong("expireEpochSec", -1L),
                )
            )
        }
        return out
    }

    private fun encodeGroups(groups: List<ProxyGroupConfig>): String {
        val arr = JSONArray()
        for (g in groups) {
            arr.put(
                JSONObject()
                    .put("id", g.id)
                    .put("name", g.name)
                    .put("mode", g.mode.key)
                    .put("useManualNodes", g.useManualNodes)
                    .put("nodeIds", JSONArray(g.nodeIds))
                    .put("subscriptionIds", JSONArray(g.subscriptionIds))
                    .put("aliasRegex", g.aliasRegex)
                    .put("urlTestUrl", g.urlTestUrl)
                    .put("toleranceMs", g.toleranceMs)
                    .put("intervalSec", g.intervalSec)
            )
        }
        return arr.toString()
    }

    private fun decodeGroups(raw: String): List<ProxyGroupConfig> {
        val arr = JSONArray(raw)
        val out = ArrayList<ProxyGroupConfig>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isBlank()) continue
            val idsArr = o.optJSONArray("nodeIds") ?: JSONArray()
            val nodeIds = ArrayList<String>(idsArr.length())
            for (j in 0 until idsArr.length()) {
                val nid = idsArr.optString(j)
                if (nid.isNotBlank()) nodeIds.add(nid)
            }
            val subIds = ArrayList<String>()
            val subArr = o.optJSONArray("subscriptionIds")
            if (subArr != null) {
                for (j in 0 until subArr.length()) {
                    val sid = subArr.optString(j)
                    if (sid.isNotBlank()) subIds.add(sid)
                }
            } else {
                val legacySub = o.optString("subscriptionId")
                if (legacySub.isNotBlank()) subIds.add(legacySub)
            }
            val regex = o.optString("aliasRegex").ifBlank { o.optString("keywordFilter") }
            val mode = ProxyGroupMode.fromKey(o.optString("mode"))
            out.add(
                ProxyGroupConfig(
                    id = id,
                    name = o.optString("name").ifBlank { "策略组" },
                    mode = mode,
                    useManualNodes = o.optBoolean("useManualNodes", mode == ProxyGroupMode.MANUAL),
                    nodeIds = nodeIds,
                    subscriptionIds = subIds,
                    aliasRegex = regex,
                    urlTestUrl = o.optString("urlTestUrl").ifBlank { DEFAULT_URL_TEST_URL },
                    toleranceMs = o.optInt("toleranceMs", DEFAULT_URL_TEST_TOLERANCE_MS).coerceIn(0, 5000),
                    intervalSec = o.optInt("intervalSec", DEFAULT_URL_TEST_INTERVAL_SEC).coerceAtLeast(0),
                )
            )
        }
        return out
    }
}
