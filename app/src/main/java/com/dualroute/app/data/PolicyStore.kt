package com.dualroute.app.data

import android.content.Context
import com.dualroute.app.model.LinkChecks
import com.dualroute.app.model.LinkPair
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.dualroute.app.model.AppNetworkPolicy
import com.dualroute.app.model.AppRoutingRule
import com.dualroute.app.model.CellularDnsMode
import com.dualroute.app.model.DEFAULT_URL_TEST_INTERVAL_SEC
import com.dualroute.app.model.DEFAULT_URL_TEST_TOLERANCE_MS
import com.dualroute.app.model.DEFAULT_URL_TEST_URL
import com.dualroute.app.model.OutboundRef
import com.dualroute.app.model.OutboundType
import com.dualroute.app.model.ProxyDnsMode
import com.dualroute.app.model.ProxyGroupConfig
import com.dualroute.app.model.ProxyGroupMode
import com.dualroute.app.model.RoutingPolicyPatch
import com.dualroute.app.model.RoutingPolicyTemplate
import com.dualroute.app.model.SubscriptionConfig
import com.dualroute.app.model.WifiDnsMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import com.dualroute.app.model.*

private val Context.policyDataStore by preferencesDataStore(name = "dualroute_prefs")

data class AppSettings(
    val links: LinkChecks = LinkChecks(),
    val hideRecent: Boolean = false,
    val probeUrl: String = DEFAULT_URL_TEST_URL,
    val probeMinutes: Int = 5,
    val rules: Map<String, AppRoutingRule> = emptyMap(),
    val resetFallbackOnRecovery: Boolean = true,
    val autoStartOnBoot: Boolean = false,
    val autoStartDelaySec: Int = PolicyStore.DEFAULT_AUTO_START_DELAY_SEC,
    val showSystemApps: Boolean = false,
    val lanBypassEnabled: Boolean = true,
    val legacyProxyPending: Boolean = false,
    val wifiDnsMode: WifiDnsMode = WifiDnsMode.ROUTER_AUTO,
    val wifiCustomDns: String = "",
    val cellularDnsMode: CellularDnsMode = CellularDnsMode.CARRIER_AUTO,
    val cellularCustomDns: String = "",
    val proxyIpv6Enabled: Boolean = false,
    val proxyDnsMode: ProxyDnsMode = ProxyDnsMode.CLOUDFLARE,
    val proxyCustomDns: String = "",
    val routingTemplates: List<RoutingPolicyTemplate> = emptyList(),
) {
    val policies: Map<String, AppNetworkPolicy>
        get() = rules.filterValues { it.policy != AppNetworkPolicy.SYSTEM_DEFAULT }.mapValues { it.value.policy }
}

data class BackupRestoreSummary(
    val ruleCount: Int,
    val groupCount: Int,
    val subscriptionCount: Int,
    val groups: List<ProxyGroupConfig>,
    val subscriptions: List<SubscriptionConfig>,
    val templateCount: Int = 0,
    val unresolvedCount: Int = 0,
    val nodeCount: Int = 0,
)

class PolicyStore internal constructor(
    private val prefsStore: androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>,
) {
    constructor(context: Context) : this(context.applicationContext.policyDataStore)

    private suspend fun editConfig(change: suspend (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        ConfigLock.editing { prefsStore.edit(change) }
    }

    private object Keys {
        val TRANSACTION = stringPreferencesKey("catalog_transaction")
        val WIFI_MAIN = stringPreferencesKey("wifi_main_probe")
        val WIFI_SPARE = stringPreferencesKey("wifi_spare_probe")
        val CELL_MAIN = stringPreferencesKey("cell_main_probe")
        val CELL_SPARE = stringPreferencesKey("cell_spare_probe")
        val HIDE_RECENT = booleanPreferencesKey("hide_recent")
        val PROBE_URL = stringPreferencesKey("probe_url")
        val PROBE_MINUTES = intPreferencesKey("probe_minutes")
        val POLICIES_JSON = stringPreferencesKey("policies_json")
        val ROUTING_TEMPLATES_JSON = stringPreferencesKey("routing_templates_json")
        val RESET_FALLBACK_ON_RECOVERY = booleanPreferencesKey("reset_fallback_on_recovery")
        val AUTO_START_ON_BOOT = booleanPreferencesKey("auto_start_on_boot")
        val AUTO_START_DELAY_SEC = intPreferencesKey("auto_start_delay_sec")
        val SHOW_SYSTEM_APPS = booleanPreferencesKey("show_system_apps")
        val LAN_BYPASS_ENABLED = booleanPreferencesKey("lan_bypass_enabled")
        val PROXY_FEATURE_ENABLED = booleanPreferencesKey("proxy_feature_enabled")
        val WIFI_DNS_MODE = stringPreferencesKey("wifi_dns_mode")
        val WIFI_CUSTOM_DNS = stringPreferencesKey("wifi_custom_dns")
        val CELLULAR_DNS_MODE = stringPreferencesKey("cellular_dns_mode")
        val CELLULAR_CUSTOM_DNS = stringPreferencesKey("cellular_custom_dns")
        val PROXY_IPV6_ENABLED = booleanPreferencesKey("proxy_ipv6_enabled")
        val PROXY_DNS_MODE = stringPreferencesKey("proxy_dns_mode")
        val PROXY_CUSTOM_DNS = stringPreferencesKey("proxy_custom_dns")
    }

    val settingsFlow: Flow<AppSettings> = prefsStore.data.map { prefs ->
        val raw = prefs[Keys.POLICIES_JSON].orEmpty()
        val rules = decodeRules(raw)
        AppSettings(
            hideRecent = prefs[Keys.HIDE_RECENT] ?: false,
            links = LinkChecks(
                LinkPair(prefs[Keys.WIFI_MAIN] ?: LinkChecks().wifi.main, prefs[Keys.WIFI_SPARE] ?: LinkChecks().wifi.spare),
                LinkPair(prefs[Keys.CELL_MAIN] ?: LinkChecks().mobile.main, prefs[Keys.CELL_SPARE] ?: LinkChecks().mobile.spare),
            ),
            probeUrl = prefs[Keys.PROBE_URL]?.takeIf(::validProbeUrl) ?: DEFAULT_URL_TEST_URL,
            probeMinutes = prefs[Keys.PROBE_MINUTES]?.takeIf { it in 1..1440 } ?: 5,
            rules = rules,
            resetFallbackOnRecovery = prefs[Keys.RESET_FALLBACK_ON_RECOVERY] ?: true,
            autoStartOnBoot = prefs[Keys.AUTO_START_ON_BOOT] ?: false,
            autoStartDelaySec = sanitizeAutoStartDelaySec(prefs[Keys.AUTO_START_DELAY_SEC] ?: DEFAULT_AUTO_START_DELAY_SEC),
            showSystemApps = prefs[Keys.SHOW_SYSTEM_APPS] ?: false,
            lanBypassEnabled = prefs[Keys.LAN_BYPASS_ENABLED] ?: true,
            legacyProxyPending = needsProxyMigration(prefs[Keys.PROXY_FEATURE_ENABLED], rules.values),
            wifiDnsMode = WifiDnsMode.fromKey(prefs[Keys.WIFI_DNS_MODE]),
            wifiCustomDns = prefs[Keys.WIFI_CUSTOM_DNS].orEmpty(),
            cellularDnsMode = CellularDnsMode.fromKey(prefs[Keys.CELLULAR_DNS_MODE]),
            cellularCustomDns = prefs[Keys.CELLULAR_CUSTOM_DNS].orEmpty(),
            proxyIpv6Enabled = prefs[Keys.PROXY_IPV6_ENABLED] ?: false,
            proxyDnsMode = ProxyDnsMode.fromKey(prefs[Keys.PROXY_DNS_MODE]),
            proxyCustomDns = prefs[Keys.PROXY_CUSTOM_DNS].orEmpty(),
            routingTemplates = decodeStoredTemplates(prefs[Keys.ROUTING_TEMPLATES_JSON]),
        )
    }

    suspend fun setLinks(mobile: Boolean, pair: LinkPair) {
        require(pair.valid)
        editConfig {
            it[if (mobile) Keys.CELL_MAIN else Keys.WIFI_MAIN] = pair.main
            it[if (mobile) Keys.CELL_SPARE else Keys.WIFI_SPARE] = pair.spare
        }
    }

    suspend fun setHideRecent(value: Boolean) = editConfig { it[Keys.HIDE_RECENT] = value }

    suspend fun setProbeOptions(url: String, minutes: Int) {
        require(validProbeUrl(url) && minutes in 1..1440)
        editConfig {
            require(!incompatibleProbe(url, it[Keys.PROXY_IPV6_ENABLED] ?: false)) { "代理 IPv6 已关闭，请改用域名或 IPv4 地址" }
            it[Keys.PROBE_URL] = url
            it[Keys.PROBE_MINUTES] = minutes
        }
    }

    suspend fun currentSettings(): AppSettings = settingsFlow.first()

    suspend fun setPolicy(packageName: String, policy: AppNetworkPolicy) =
        setPoliciesBatch(listOf(packageName), policy)

    suspend fun setPoliciesBatch(packageNames: Collection<String>, policy: AppNetworkPolicy) =
        applyRoutingPatch(packageNames, RoutingPolicyPatch(policy = policy))

    suspend fun applyRoutingPatch(packageNames: Collection<String>, patch: RoutingPolicyPatch, peers: Map<String, List<String>> = emptyMap()) {
        if (packageNames.isEmpty() || patch.isEmpty) return
        editConfig { prefs ->
            val map = decodeRules(prefs[Keys.POLICIES_JSON].orEmpty()).toMutableMap()
            check(!needsProxyMigration(prefs[Keys.PROXY_FEATURE_ENABLED], map.values))
            prefs[Keys.PROXY_FEATURE_ENABLED] = true
            for (members in packageNames.map { peers[it] ?: listOf(it) }.distinct()) {
                val candidates = members.associateWith { pkg ->
                    patch.applyTo(map[pkg] ?: AppRoutingRule())
                }
                require(candidates.values.map { it.effectiveOutboundConfig() }.distinct().size <= 1) {
                    "Shared UID requires an explicit common route"
                }
                map.putAll(candidates)
            }
            prefs[Keys.POLICIES_JSON] = encodeRules(map)
        }
    }

    suspend fun setRule(packageName: String, rule: AppRoutingRule) =
        applyRoutingPatch(listOf(packageName), RoutingPolicyPatch.fromRule(rule))

    suspend fun saveRoutingTemplate(id: String?, name: String, rule: AppRoutingRule) {
        val label = name.trim()
        require(label.length in 1..60) { "模板名称需为 1–60 个字符" }
        editConfig { prefs ->
            val existing = decodeStoredTemplates(prefs[Keys.ROUTING_TEMPLATES_JSON])
            require(existing.none { it.id != id && it.name.equals(label, ignoreCase = true) }) { "已有同名模板" }
            val updated = if (id == null) {
                existing + RoutingPolicyTemplate(UUID.randomUUID().toString(), label, rule)
            } else {
                require(existing.any { it.id == id }) { "模板已删除" }
                existing.map { if (it.id == id) it.copy(name = label, rule = rule) else it }
            }
            prefs[Keys.ROUTING_TEMPLATES_JSON] = encodeTemplates(updated).toString()
        }
    }

    suspend fun deleteRoutingTemplate(id: String) {
        editConfig { prefs ->
            val existing = decodeStoredTemplates(prefs[Keys.ROUTING_TEMPLATES_JSON])
            prefs[Keys.ROUTING_TEMPLATES_JSON] = encodeTemplates(existing.filterNot { it.id == id }).toString()
        }
    }

    // Commit references only after the encrypted group store has accepted the conversion.
    suspend fun migrateCandidates(store: ProxyNodeStore): Boolean {
        val before = currentSettings()
        val rules = before.rules.values + before.routingTemplates.map { it.rule }
        val sets = rules.flatMap { listOf(it.wifiOutbound, it.cellularOutbound) }
            .filter { it.type == OutboundType.PROXY && it.nodeIds.size > 1 }
            .map { it.nodeIds }.distinct()
            .filter { ids -> ids.none { it.startsWith(PROXY_GROUP_REF_PREFIX) } }
        if (sets.isEmpty()) return false
        val refs = store.ensureCandidateGroups(sets)
        editConfig { prefs ->
            val map = decodeRules(prefs[Keys.POLICIES_JSON].orEmpty())
            val templates = decodeStoredTemplates(prefs[Keys.ROUTING_TEMPLATES_JSON])
            prefs[Keys.POLICIES_JSON] = encodeRules(map.mapValues { it.value.migrateCandidates(refs) })
            prefs[Keys.ROUTING_TEMPLATES_JSON] = encodeTemplates(templates.map {
                it.copy(rule = it.rule.migrateCandidates(refs))
            }).toString()
        }
        return true
    }

    internal suspend fun committedTransaction() = prefsStore.data.first()[Keys.TRANSACTION]

    internal suspend fun commitRemoved(ids: Set<String>, transaction: String) {
        editConfig { prefs ->
            prefs[Keys.TRANSACTION] = transaction
            if (ids.isEmpty()) return@editConfig
            fun clean(ref: OutboundRef) = ref.copy(nodeIds = ref.nodeIds.filterNot(ids::contains))
            fun cleanRule(rule: AppRoutingRule) = rule.copy(
                wifiOutbound = clean(rule.wifiOutbound), cellularOutbound = clean(rule.cellularOutbound))
            val rules = decodeRules(prefs[Keys.POLICIES_JSON].orEmpty())
            prefs[Keys.POLICIES_JSON] = encodeRules(rules.mapValues { cleanRule(it.value) })
            val templates = decodeStoredTemplates(prefs[Keys.ROUTING_TEMPLATES_JSON])
            prefs[Keys.ROUTING_TEMPLATES_JSON] = encodeTemplates(templates.map {
                it.copy(rule = cleanRule(it.rule))
            }).toString()
        }
    }

    companion object {
        internal fun needsProxyMigration(previous: Boolean?, rules: Collection<AppRoutingRule>) =
            previous != true && rules.any { it.wifiOutbound.type == OutboundType.PROXY || it.cellularOutbound.type == OutboundType.PROXY }

        const val DEFAULT_AUTO_START_DELAY_SEC = 20
        val AUTO_START_DELAY_OPTIONS_SEC = listOf(15, 20, 30)

        fun sanitizeAutoStartDelaySec(raw: Int): Int {
            return if (raw in AUTO_START_DELAY_OPTIONS_SEC) raw else DEFAULT_AUTO_START_DELAY_SEC
        }

        internal fun stripNode(ref: OutboundRef, nodeId: String): OutboundRef {
            if (ref.type != OutboundType.PROXY || nodeId !in ref.nodeIds) return ref
            val remaining = ref.nodeIds.filterNot { it == nodeId }
            // Preserve explicit PROXY intent even when the last node is deleted so the engine
            // fails closed (or performs only policy-authorized cross-NIC fallback) instead of
            // silently downgrading to DIRECT on the same physical network.
            return OutboundRef(type = OutboundType.PROXY, nodeIds = remaining)
        }

        internal fun decodeOutbound(obj: JSONObject?): OutboundRef {
            if (obj == null) return OutboundRef()
            val type = if (obj.optString("type").equals("PROXY", ignoreCase = true)) {
                OutboundType.PROXY
            } else {
                OutboundType.DIRECT
            }
            if (type == OutboundType.DIRECT) {
                return OutboundRef(type = OutboundType.DIRECT)
            }
            val arr = obj.optJSONArray("nodeIds") ?: JSONArray()
            val ids = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val id = arr.optString(i)
                if (id.isNotBlank()) ids.add(id)
            }
            return OutboundRef(type = OutboundType.PROXY, nodeIds = ids)
        }

        internal fun decodeRules(raw: String): Map<String, AppRoutingRule> {
            if (raw.isBlank()) return emptyMap()
            return runCatching {
                val obj = JSONObject(raw)
                val result = LinkedHashMap<String, AppRoutingRule>()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val pkg = keys.next()
                    val v = obj.opt(pkg)
                    when (v) {
                        is Int -> {
                            val p = AppNetworkPolicy.fromCode(v)
                            if (p != AppNetworkPolicy.SYSTEM_DEFAULT) {
                                result[pkg] = AppRoutingRule(policy = p)
                            }
                        }
                        is JSONObject -> decodeRule(v).takeIf { it != AppRoutingRule() }?.let { result[pkg] = it }
                    }
                }
                result
            }.getOrDefault(emptyMap())
        }

        internal fun encodeRules(map: Map<String, AppRoutingRule>): String {
            val obj = JSONObject()
            for ((pkg, r) in map) {
                if (r != AppRoutingRule()) obj.put(pkg, encodeRule(r))
            }
            return obj.toString()
        }

        private fun decodeRule(obj: JSONObject) = AppRoutingRule(
            policy = AppNetworkPolicy.fromCode(obj.optInt("policy", 0)),
            wifiOutbound = decodeOutbound(obj.optJSONObject("wifiOutbound")),
            cellularOutbound = decodeOutbound(obj.optJSONObject("cellularOutbound")),
            fallbackOnProxyFailure = obj.optBoolean("fallbackOnProxyFailure", true),
        )

        private fun encodeOutbound(ref: OutboundRef) = JSONObject()
            .put("type", ref.type.name)
            .put("nodeIds", JSONArray(ref.nodeIds))

        private fun encodeRule(rule: AppRoutingRule) = JSONObject()
            .put("policy", rule.policy.code)
            .put("wifiOutbound", encodeOutbound(rule.wifiOutbound))
            .put("cellularOutbound", encodeOutbound(rule.cellularOutbound))
            .put("fallbackOnProxyFailure", rule.fallbackOnProxyFailure)

        internal fun encodeTemplates(templates: List<RoutingPolicyTemplate>) = JSONArray().apply {
            for (template in templates) {
                put(JSONObject().put("id", template.id).put("name", template.name).put("rule", encodeRule(template.rule)))
            }
        }

        private fun decodeStoredTemplates(raw: String?): List<RoutingPolicyTemplate> =
            if (raw == null) emptyList() else decodeTemplates(JSONArray(raw))

        internal fun decodeTemplates(array: JSONArray): List<RoutingPolicyTemplate> = buildList {
            val ids = HashSet<String>()
            for (index in 0 until array.length()) {
                val entry = array.getJSONObject(index)
                val id = entry.getString("id")
                val name = entry.getString("name").trim()
                require(id.isNotBlank() && ids.add(id) && name.length in 1..60) { "无效的策略模板" }
                add(RoutingPolicyTemplate(id, name, decodeRule(entry.getJSONObject("rule"))))
            }
        }
    }

    private fun stripNode(ref: OutboundRef, nodeId: String): OutboundRef =
        Companion.stripNode(ref, nodeId)

    suspend fun setResetFallbackOnRecovery(enabled: Boolean) {
        editConfig { it[Keys.RESET_FALLBACK_ON_RECOVERY] = enabled }
    }

    suspend fun setAutoStartOnBoot(enabled: Boolean) {
        editConfig { it[Keys.AUTO_START_ON_BOOT] = enabled }
    }

    suspend fun setAutoStartDelaySec(delaySec: Int) {
        editConfig { it[Keys.AUTO_START_DELAY_SEC] = sanitizeAutoStartDelaySec(delaySec) }
    }

    suspend fun setShowSystemApps(enabled: Boolean) {
        editConfig { it[Keys.SHOW_SYSTEM_APPS] = enabled }
    }

    suspend fun setLanBypassEnabled(enabled: Boolean) {
        editConfig { it[Keys.LAN_BYPASS_ENABLED] = enabled }
    }

    // An older installation could intentionally ignore all bindings. Never activate them silently.
    suspend fun resolveLegacyProxies(restore: Boolean) {
        editConfig { prefs ->
            val rules = decodeRules(prefs[Keys.POLICIES_JSON].orEmpty())
            if (!needsProxyMigration(prefs[Keys.PROXY_FEATURE_ENABLED], rules.values)) return@editConfig
            if (!restore) {
                val saved = decodeStoredTemplates(prefs[Keys.ROUTING_TEMPLATES_JSON]).toMutableList()
                val names = saved.mapTo(hashSetOf()) { it.name.lowercase() }
                val direct = rules.mapValues { (pkg, rule) ->
                    if (rule.wifiOutbound.type != OutboundType.PROXY && rule.cellularOutbound.type != OutboundType.PROXY) rule
                    else {
                        val base = "旧配置 · ${pkg.takeLast(44)}"
                        var label = base
                        var suffix = 1
                        while (!names.add(label.lowercase())) label = "$base (${suffix++})"
                        saved += RoutingPolicyTemplate(UUID.randomUUID().toString(), label, rule)
                        rule.copy(wifiOutbound = OutboundRef(), cellularOutbound = OutboundRef())
                    }
                }
                prefs[Keys.ROUTING_TEMPLATES_JSON] = encodeTemplates(saved).toString()
                prefs[Keys.POLICIES_JSON] = encodeRules(direct)
            }
            prefs[Keys.PROXY_FEATURE_ENABLED] = true
        }
    }

    suspend fun setWifiDns(mode: WifiDnsMode, customRaw: String) {
        editConfig {
            it[Keys.WIFI_DNS_MODE] = mode.key
            it[Keys.WIFI_CUSTOM_DNS] = customRaw.trim()
        }
    }

    suspend fun setCellularDns(mode: CellularDnsMode, customRaw: String) {
        editConfig {
            it[Keys.CELLULAR_DNS_MODE] = mode.key
            it[Keys.CELLULAR_CUSTOM_DNS] = customRaw.trim()
        }
    }

    suspend fun setProxyIpv6Enabled(enabled: Boolean) {
        editConfig { it[Keys.PROXY_IPV6_ENABLED] = enabled }
    }

    suspend fun setProxyDns(mode: ProxyDnsMode, customRaw: String) {
        editConfig {
            it[Keys.PROXY_DNS_MODE] = mode.key
            it[Keys.PROXY_CUSTOM_DNS] = customRaw.trim()
        }
    }

    suspend fun resetAllPolicies() {
        editConfig { it.remove(Keys.POLICIES_JSON) }
    }

    // Exports routing rules, DNS settings, proxy groups, and optionally subscriptions (NEVER exports raw proxy node passwords!).
    suspend fun exportBackupJson(
        groups: List<ProxyGroupConfig> = emptyList(),
        subscriptions: List<SubscriptionConfig> = emptyList(),
        portable: Boolean = false,
    ): String {
        if (ConfigLock.locked.value) throw kotlinx.coroutines.CancellationException("配置已锁定")
        val s = currentSettings()
        val root = JSONObject()
        root.put("schemaVersion", if (portable) 8 else 7)
        root.put("showSystemApps", s.showSystemApps)
        root.put("resetFallbackOnRecovery", s.resetFallbackOnRecovery)
        root.put("autoStartOnBoot", s.autoStartOnBoot)
        root.put("autoStartDelaySec", s.autoStartDelaySec)
        root.put("lanBypassEnabled", s.lanBypassEnabled)
        root.put("proxyFeatureEnabled", !s.legacyProxyPending)
        root.put("wifiDnsMode", s.wifiDnsMode.key)
        root.put("wifiCustomDns", s.wifiCustomDns)
        root.put("cellularDnsMode", s.cellularDnsMode.key)
        root.put("cellularCustomDns", s.cellularCustomDns)
        if (portable) {
            root.put("wifiProbe", s.links.wifi.main).put("wifiSpare", s.links.wifi.spare)
                .put("mobileProbe", s.links.mobile.main).put("mobileSpare", s.links.mobile.spare)
                .put("hideRecent", s.hideRecent)
        }
        root.put("probeMinutes", s.probeMinutes)
        // Include custom probe URLs only in complete portable backups.
        if (portable || URL_TEST_URL_PRESETS.any { it.second == s.probeUrl }) root.put("probeUrl", s.probeUrl)
        if (portable) root.put("proxyIpv6Enabled", s.proxyIpv6Enabled)
        root.put("proxyDnsMode", s.proxyDnsMode.key)
        root.put("proxyCustomDns", s.proxyCustomDns)
        root.put("rules", JSONObject(encodeRules(s.rules)))
        root.put("routingTemplates", encodeTemplates(s.routingTemplates))
        val polObj = JSONObject()
        for ((pkg, policy) in s.policies) polObj.put(pkg, policy.code)
        root.put("policies", polObj)
        val grpArr = JSONArray()
        for (g in groups) {
            grpArr.put(
                JSONObject()
                    .put("id", g.id)
                    .put("name", g.name)
                    .put("mode", g.mode.key)
                    .put("useManualNodes", g.useManualNodes)
                    .put("nodeIds", JSONArray(g.nodeIds))
                    .put("subscriptionIds", JSONArray(g.subscriptionIds))
                    .put("aliasRegex", g.aliasRegex)
                    .put("urlTestUrl", DEFAULT_URL_TEST_URL)
                    .put("toleranceMs", g.toleranceMs)
                    .put("intervalSec", g.intervalSec)
            )
        }
        root.put("proxyGroups", grpArr)
        if (portable && subscriptions.isNotEmpty()) {
            val subArr = JSONArray()
            for (sub in subscriptions) {
                subArr.put(
                    JSONObject()
                        .put("id", sub.id)
                        .put("name", sub.name)
                        .put("url", sub.url)
                        .put("userAgent", sub.userAgent)
                )
            }
            root.put("subscriptions", subArr)
        }
        return root.toString(2)
    }

    internal suspend fun applyBackup(root: JSONObject, transaction: String, portable: Boolean): BackupRestoreSummary {
        validateBackup(root, portable)
        val version = root.optInt("schemaVersion", 1)
        require(if (portable) version == 8 else version in 1..7)
        if (portable) {
            require(root.getInt("probeMinutes") in 1..1440 && validProbeUrl(root.getString("probeUrl")))
            require(root.has("routingTemplates") && root.has("rules"))
        }
        val imported = when {
            root.has("rules") -> decodeRules(root.getJSONObject("rules").toString())
            root.has("policies") -> decodeRules(root.getJSONObject("policies").toString())
            else -> throw IllegalArgumentException("备份 JSON 缺少 rules/policies 字段")
        }
        val importedTemplates = if (root.has("routingTemplates")) {
            decodeTemplates(root.getJSONArray("routingTemplates"))
        } else {
            null
        }
        val parsedGroups = ArrayList<ProxyGroupConfig>()
        root.optJSONArray("proxyGroups")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (id.isBlank()) continue
                val nodeIds = ArrayList<String>()
                o.optJSONArray("nodeIds")?.let { na ->
                    for (j in 0 until na.length()) na.optString(j).takeIf { it.isNotBlank() }?.let(nodeIds::add)
                }
                val subIds = ArrayList<String>()
                o.optJSONArray("subscriptionIds")?.let { sa ->
                    for (j in 0 until sa.length()) sa.optString(j).takeIf { it.isNotBlank() }?.let(subIds::add)
                }
                val mode = ProxyGroupMode.fromKey(o.optString("mode"))
                parsedGroups.add(
                    ProxyGroupConfig(
                        id = id,
                        name = o.optString("name").ifBlank { "策略组" },
                        mode = mode,
                        useManualNodes = o.optBoolean("useManualNodes", mode == ProxyGroupMode.MANUAL),
                        nodeIds = nodeIds,
                        subscriptionIds = subIds,
                        aliasRegex = o.optString("aliasRegex"),
                        urlTestUrl = o.optString("urlTestUrl").ifBlank { DEFAULT_URL_TEST_URL },
                        toleranceMs = o.optInt("toleranceMs", DEFAULT_URL_TEST_TOLERANCE_MS).coerceIn(0, 5000),
                        intervalSec = o.optInt("intervalSec", DEFAULT_URL_TEST_INTERVAL_SEC).coerceAtLeast(0),
                    )
                )
            }
        }
        val parsedSubs = ArrayList<SubscriptionConfig>()
        root.optJSONArray("subscriptions")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                val url = o.optString("url")
                if (id.isBlank() || url.isBlank()) continue
                parsedSubs.add(
                    SubscriptionConfig(
                        id = id,
                        name = o.optString("name").ifBlank { "订阅" },
                        url = url,
                        userAgent = o.optString("userAgent"),
                    )
                )
            }
        }
        if (importedTemplates != null) require(importedTemplates.size == root.getJSONArray("routingTemplates").length())
        editConfig { prefs ->
            prefs[Keys.TRANSACTION] = transaction
            if (root.has("showSystemApps")) prefs[Keys.SHOW_SYSTEM_APPS] = root.getBoolean("showSystemApps")
            prefs[Keys.POLICIES_JSON] = encodeRules(imported)
            if (importedTemplates != null) {
                prefs[Keys.ROUTING_TEMPLATES_JSON] = encodeTemplates(importedTemplates).toString()
            }
            if (root.has("resetFallbackOnRecovery")) {
                prefs[Keys.RESET_FALLBACK_ON_RECOVERY] = root.optBoolean("resetFallbackOnRecovery", true)
            }
            if (root.has("autoStartOnBoot")) {
                prefs[Keys.AUTO_START_ON_BOOT] = root.optBoolean("autoStartOnBoot", false)
            }
            if (portable || root.has("autoStartDelaySec")) {
                prefs[Keys.AUTO_START_DELAY_SEC] = sanitizeAutoStartDelaySec(
                    root.optInt("autoStartDelaySec", DEFAULT_AUTO_START_DELAY_SEC)
                )
            }
            if (root.has("lanBypassEnabled")) {
                prefs[Keys.LAN_BYPASS_ENABLED] = root.optBoolean("lanBypassEnabled", true)
            }
            prefs[Keys.PROXY_FEATURE_ENABLED] = root.optBoolean("proxyFeatureEnabled", false)
            if (root.has("wifiDnsMode")) {
                prefs[Keys.WIFI_DNS_MODE] = WifiDnsMode.fromKey(root.optString("wifiDnsMode")).key
            }
            if (portable || root.has("wifiCustomDns")) {
                prefs[Keys.WIFI_CUSTOM_DNS] = root.optString("wifiCustomDns").trim()
            }
            if (root.has("cellularDnsMode")) {
                prefs[Keys.CELLULAR_DNS_MODE] = CellularDnsMode.fromKey(root.optString("cellularDnsMode")).key
            }
            if (portable || root.has("cellularCustomDns")) {
                prefs[Keys.CELLULAR_CUSTOM_DNS] = root.optString("cellularCustomDns").trim()
            }
            root.optInt("probeMinutes", 0).takeIf { it in 1..1440 }?.let { prefs[Keys.PROBE_MINUTES] = it }
            root.optString("probeUrl").takeIf { url -> (portable && validProbeUrl(url)) || URL_TEST_URL_PRESETS.any { it.second == url } }
                ?.let { prefs[Keys.PROBE_URL] = it }
            // v8 exports from 0.8.7 lack this field. Full restore must not inherit a previous opt-in.
            if (portable) {
                val links = backupLinks(root)
                prefs[Keys.WIFI_MAIN] = links.wifi.main
                prefs[Keys.WIFI_SPARE] = links.wifi.spare
                prefs[Keys.CELL_MAIN] = links.mobile.main
                prefs[Keys.CELL_SPARE] = links.mobile.spare
                prefs[Keys.HIDE_RECENT] = root.optBoolean("hideRecent", false)
            }
            if (portable) prefs[Keys.PROXY_IPV6_ENABLED] = root.optBoolean("proxyIpv6Enabled", false)
            if (root.has("proxyDnsMode")) {
                prefs[Keys.PROXY_DNS_MODE] = ProxyDnsMode.fromKey(root.optString("proxyDnsMode")).key
            }
            if (portable || root.has("proxyCustomDns")) {
                prefs[Keys.PROXY_CUSTOM_DNS] = root.optString("proxyCustomDns").trim()
            }
        }
        return BackupRestoreSummary(
            ruleCount = imported.size,
            groupCount = parsedGroups.size,
            subscriptionCount = parsedSubs.size,
            groups = parsedGroups,
            subscriptions = parsedSubs,
            templateCount = importedTemplates?.size ?: 0,
        )
    }
}
