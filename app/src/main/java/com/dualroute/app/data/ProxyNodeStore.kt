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
import java.nio.charset.StandardCharsets

/**
 * Local encrypted proxy node & subscription store backed by Google Tink + Android Keystore (AES256-GCM).
 * Both node credentials and subscription URLs (which often contain bearer tokens) are AEAD-encrypted at rest.
 */
class ProxyNodeStore(private val context: Context) {

    companion object {
        private const val TAG = "DualRouteNodeStore"
        private const val KEYSET_NAME = "dualroute_proxy_keyset"
        private const val KEYSET_PREF_FILE = "dualroute_proxy_keyset_prefs"
        private const val MASTER_KEY_URI = "android-keystore://dualroute_proxy_master_key"
        private const val STORE_FILE_NAME = "proxy_nodes.enc"
        private const val SUBS_FILE_NAME = "proxy_subscriptions.enc"
        private const val GROUPS_FILE_NAME = "proxy_groups.enc"
        private val AAD_NODES = "dualroute_proxy_nodes_v1".toByteArray(StandardCharsets.UTF_8)
        private val AAD_SUBS = "dualroute_proxy_subs_v1".toByteArray(StandardCharsets.UTF_8)
        private val AAD_GROUPS = "dualroute_proxy_groups_v1".toByteArray(StandardCharsets.UTF_8)

        private val lock = Mutex()
        private val _nodesFlow = MutableStateFlow<List<ProxyNodeConfig>>(emptyList())
        private val _subsFlow = MutableStateFlow<List<SubscriptionConfig>>(emptyList())
        private val _groupsFlow = MutableStateFlow<List<ProxyGroupConfig>>(emptyList())

        @Volatile
        private var loadedOnce = false

        @Volatile
        private var subsLoadedOnce = false

        @Volatile
        private var groupsLoadedOnce = false
    }

    val nodesFlow: StateFlow<List<ProxyNodeConfig>> = _nodesFlow.asStateFlow()
    val subscriptionsFlow: StateFlow<List<SubscriptionConfig>> = _subsFlow.asStateFlow()
    val groupsFlow: StateFlow<List<ProxyGroupConfig>> = _groupsFlow.asStateFlow()

    private val storeFile: File get() = File(context.filesDir, STORE_FILE_NAME)
    private val subsFile: File get() = File(context.filesDir, SUBS_FILE_NAME)
    private val groupsFile: File get() = File(context.filesDir, GROUPS_FILE_NAME)

    @Volatile
    private var cachedAead: Aead? = null

    private fun getAead(): Aead {
        cachedAead?.let { return it }
        synchronized(this) {
            cachedAead?.let { return it }
            AeadConfig.register()
            val handle = try {
                AndroidKeysetManager.Builder()
                    .withSharedPref(context, KEYSET_NAME, KEYSET_PREF_FILE)
                    .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
                    .withMasterKeyUri(MASTER_KEY_URI)
                    .build()
                    .keysetHandle
            } catch (e: Exception) {
                Log.w(TAG, "Keystore master key unavailable, falling back to app-private keyset: ${e.message}")
                AndroidKeysetManager.Builder()
                    .withSharedPref(context, KEYSET_NAME + "_local", KEYSET_PREF_FILE)
                    .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
                    .build()
                    .keysetHandle
            }
            val aead = handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
            cachedAead = aead
            return aead
        }
    }

    suspend fun currentNodes(): List<ProxyNodeConfig> = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!loadedOnce) {
                _nodesFlow.value = readNodesLocked()
                loadedOnce = true
            }
            _nodesFlow.value
        }
    }

    suspend fun currentSubscriptions(): List<SubscriptionConfig> = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!subsLoadedOnce) {
                _subsFlow.value = readSubsLocked()
                subsLoadedOnce = true
            }
            _subsFlow.value
        }
    }

    suspend fun currentGroups(): List<ProxyGroupConfig> = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!groupsLoadedOnce) {
                _groupsFlow.value = readGroupsLocked()
                groupsLoadedOnce = true
            }
            _groupsFlow.value
        }
    }

    suspend fun saveGroup(group: ProxyGroupConfig) = withContext(Dispatchers.IO) {
        lock.withLock {
            val list = readGroupsLocked().toMutableList()
            val idx = list.indexOfFirst { it.id == group.id }
            if (idx >= 0) list[idx] = group else list.add(group)
            writeGroupsLocked(list)
            _groupsFlow.value = list
            groupsLoadedOnce = true
        }
    }

    suspend fun deleteGroup(groupId: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            val list = readGroupsLocked().filterNot { it.id == groupId }
            writeGroupsLocked(list)
            _groupsFlow.value = list
            groupsLoadedOnce = true
        }
    }

    suspend fun pruneNodeIdsFromGroups(removedIds: Set<String>) = withContext(Dispatchers.IO) {
        if (removedIds.isEmpty()) return@withContext
        lock.withLock {
            val existing = readGroupsLocked()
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
                _groupsFlow.value = updated
                groupsLoadedOnce = true
            }
        }
    }

    suspend fun saveNode(node: ProxyNodeConfig) = withContext(Dispatchers.IO) {
        lock.withLock {
            val list = readNodesLocked().toMutableList()
            val idx = list.indexOfFirst { it.id == node.id }
            if (idx >= 0) {
                list[idx] = node
            } else {
                list.add(node)
            }
            writeNodesLocked(list)
            _nodesFlow.value = list
            loadedOnce = true
        }
    }

    suspend fun addNodesBatch(newNodes: List<ProxyNodeConfig>) = withContext(Dispatchers.IO) {
        if (newNodes.isEmpty()) return@withContext
        lock.withLock {
            val list = readNodesLocked().toMutableList()
            list.addAll(newNodes)
            writeNodesLocked(list)
            _nodesFlow.value = list
            loadedOnce = true
        }
    }

    suspend fun deleteNode(id: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            val list = readNodesLocked().filterNot { it.id == id }
            writeNodesLocked(list)
            _nodesFlow.value = list
            loadedOnce = true
        }
    }

    suspend fun saveSubscription(sub: SubscriptionConfig) = withContext(Dispatchers.IO) {
        lock.withLock {
            val list = readSubsLocked().toMutableList()
            val idx = list.indexOfFirst { it.id == sub.id }
            if (idx >= 0) list[idx] = sub else list.add(sub)
            writeSubsLocked(list)
            _subsFlow.value = list
            subsLoadedOnce = true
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
        lock.withLock {
            val existing = readNodesLocked()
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
            _nodesFlow.value = merged
            loadedOnce = true

            val subs = readSubsLocked().toMutableList()
            val updatedSub = sub.copy(
                lastUpdatedAt = System.currentTimeMillis(),
                nodeCount = stabilizedNewNodes.size,
            )
            val idx = subs.indexOfFirst { it.id == sub.id }
            if (idx >= 0) subs[idx] = updatedSub else subs.add(updatedSub)
            writeSubsLocked(subs)
            _subsFlow.value = subs
            subsLoadedOnce = true

            removedIds
        }
    }

    /**
     * Deletes subscription [subId] and all nodes imported from it. Returns IDs of deleted nodes.
     */
    suspend fun deleteSubscription(subId: String): List<String> = withContext(Dispatchers.IO) {
        lock.withLock {
            val subs = readSubsLocked().filterNot { it.id == subId }
            writeSubsLocked(subs)
            _subsFlow.value = subs
            subsLoadedOnce = true

            val existing = readNodesLocked()
            val removedIds = existing.filter { it.subscriptionId == subId }.map { it.id }
            val kept = existing.filterNot { it.subscriptionId == subId }
            writeNodesLocked(kept)
            _nodesFlow.value = kept
            loadedOnce = true
            removedIds
        }
    }

    private fun readNodesLocked(): List<ProxyNodeConfig> {
        val file = storeFile
        if (!file.exists()) return emptyList()
        return runCatching {
            val cipherBytes = file.readBytes()
            if (cipherBytes.isEmpty()) return emptyList()
            val plain = getAead().decrypt(cipherBytes, AAD_NODES).toString(StandardCharsets.UTF_8)
            decodeNodes(plain)
        }.onFailure {
            Log.e(TAG, "Failed to decrypt proxy nodes file: ${it.message}")
        }.getOrDefault(emptyList())
    }

    private fun writeNodesLocked(list: List<ProxyNodeConfig>) {
        val plain = encodeNodes(list).toByteArray(StandardCharsets.UTF_8)
        writeAtomicEncrypted(storeFile, plain, AAD_NODES)
    }

    private fun readSubsLocked(): List<SubscriptionConfig> {
        val file = subsFile
        if (!file.exists()) return emptyList()
        return runCatching {
            val cipherBytes = file.readBytes()
            if (cipherBytes.isEmpty()) return emptyList()
            val plain = getAead().decrypt(cipherBytes, AAD_SUBS).toString(StandardCharsets.UTF_8)
            decodeSubs(plain)
        }.onFailure {
            Log.e(TAG, "Failed to decrypt subscriptions file: ${it.message}")
        }.getOrDefault(emptyList())
    }

    private fun writeSubsLocked(list: List<SubscriptionConfig>) {
        val plain = encodeSubs(list).toByteArray(StandardCharsets.UTF_8)
        writeAtomicEncrypted(subsFile, plain, AAD_SUBS)
    }

    private fun readGroupsLocked(): List<ProxyGroupConfig> {
        val file = groupsFile
        if (!file.exists()) return emptyList()
        return runCatching {
            val cipherBytes = file.readBytes()
            if (cipherBytes.isEmpty()) return emptyList()
            val plain = getAead().decrypt(cipherBytes, AAD_GROUPS).toString(StandardCharsets.UTF_8)
            decodeGroups(plain)
        }.onFailure {
            Log.e(TAG, "Failed to decrypt proxy groups file: ${it.message}")
        }.getOrDefault(emptyList())
    }

    private fun writeGroupsLocked(list: List<ProxyGroupConfig>) {
        val plain = encodeGroups(list).toByteArray(StandardCharsets.UTF_8)
        writeAtomicEncrypted(groupsFile, plain, AAD_GROUPS)
    }

    private fun writeAtomicEncrypted(target: File, plain: ByteArray, aad: ByteArray) {
        val cipherBytes = getAead().encrypt(plain, aad)
        val tmp = File(context.filesDir, "${target.name}.tmp")
        tmp.writeBytes(cipherBytes)
        if (!tmp.renameTo(target)) {
            target.writeBytes(cipherBytes)
            tmp.delete()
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
