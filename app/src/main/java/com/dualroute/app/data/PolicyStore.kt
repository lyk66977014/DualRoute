package com.dualroute.app.data

import android.content.Context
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

private val Context.policyDataStore by preferencesDataStore(name = "dualroute_prefs")

data class AppSettings(
    val rules: Map<String, AppRoutingRule> = emptyMap(),
    val resetFallbackOnRecovery: Boolean = true,
    val autoStartOnBoot: Boolean = false,
    val autoStartDelaySec: Int = PolicyStore.DEFAULT_AUTO_START_DELAY_SEC,
    val showSystemApps: Boolean = false,
    val lanBypassEnabled: Boolean = true,
    val proxyFeatureEnabled: Boolean = false,
    val wifiDnsMode: WifiDnsMode = WifiDnsMode.ROUTER_AUTO,
    val wifiCustomDns: String = "",
    val cellularDnsMode: CellularDnsMode = CellularDnsMode.CARRIER_AUTO,
    val cellularCustomDns: String = "",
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
)

class PolicyStore(private val context: Context) {

    private object Keys {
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
        val PROXY_DNS_MODE = stringPreferencesKey("proxy_dns_mode")
        val PROXY_CUSTOM_DNS = stringPreferencesKey("proxy_custom_dns")
    }

    val settingsFlow: Flow<AppSettings> = context.policyDataStore.data.map { prefs ->
        val raw = prefs[Keys.POLICIES_JSON].orEmpty()
        AppSettings(
            rules = decodeRules(raw),
            resetFallbackOnRecovery = prefs[Keys.RESET_FALLBACK_ON_RECOVERY] ?: true,
            autoStartOnBoot = prefs[Keys.AUTO_START_ON_BOOT] ?: false,
            autoStartDelaySec = sanitizeAutoStartDelaySec(prefs[Keys.AUTO_START_DELAY_SEC] ?: DEFAULT_AUTO_START_DELAY_SEC),
            showSystemApps = prefs[Keys.SHOW_SYSTEM_APPS] ?: false,
            lanBypassEnabled = prefs[Keys.LAN_BYPASS_ENABLED] ?: true,
            proxyFeatureEnabled = prefs[Keys.PROXY_FEATURE_ENABLED] ?: false,
            wifiDnsMode = WifiDnsMode.fromKey(prefs[Keys.WIFI_DNS_MODE]),
            wifiCustomDns = prefs[Keys.WIFI_CUSTOM_DNS].orEmpty(),
            cellularDnsMode = CellularDnsMode.fromKey(prefs[Keys.CELLULAR_DNS_MODE]),
            cellularCustomDns = prefs[Keys.CELLULAR_CUSTOM_DNS].orEmpty(),
            proxyDnsMode = ProxyDnsMode.fromKey(prefs[Keys.PROXY_DNS_MODE]),
            proxyCustomDns = prefs[Keys.PROXY_CUSTOM_DNS].orEmpty(),
            routingTemplates = decodeStoredTemplates(prefs[Keys.ROUTING_TEMPLATES_JSON]),
        )
    }

    suspend fun currentSettings(): AppSettings = settingsFlow.first()

    suspend fun setPolicy(packageName: String, policy: AppNetworkPolicy) =
        setPoliciesBatch(listOf(packageName), policy)

    suspend fun setPoliciesBatch(packageNames: Collection<String>, policy: AppNetworkPolicy) =
        applyRoutingPatch(packageNames, RoutingPolicyPatch(policy = policy))

    suspend fun applyRoutingPatch(packageNames: Collection<String>, patch: RoutingPolicyPatch) {
        if (packageNames.isEmpty() || patch.isEmpty) return
        context.policyDataStore.edit { prefs ->
            val map = decodeRules(prefs[Keys.POLICIES_JSON].orEmpty()).toMutableMap()
            for (pkg in packageNames) {
                map[pkg] = patch.applyTo(map[pkg] ?: AppRoutingRule())
            }
            prefs[Keys.POLICIES_JSON] = encodeRules(map)
        }
    }

    suspend fun setRule(packageName: String, rule: AppRoutingRule) =
        applyRoutingPatch(listOf(packageName), RoutingPolicyPatch.fromRule(rule))

    suspend fun saveRoutingTemplate(id: String?, name: String, rule: AppRoutingRule) {
        val label = name.trim()
        require(label.length in 1..60) { "模板名称需为 1–60 个字符" }
        context.policyDataStore.edit { prefs ->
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
        context.policyDataStore.edit { prefs ->
            val existing = decodeStoredTemplates(prefs[Keys.ROUTING_TEMPLATES_JSON])
            prefs[Keys.ROUTING_TEMPLATES_JSON] = encodeTemplates(existing.filterNot { it.id == id }).toString()
        }
    }

    suspend fun removeNodeReferences(nodeId: String) {
        context.policyDataStore.edit { prefs ->
            val map = decodeRules(prefs[Keys.POLICIES_JSON].orEmpty()).toMutableMap()
            var changed = false
            for ((pkg, rule) in map.entries.toList()) {
                val newWifi = stripNode(rule.wifiOutbound, nodeId)
                val newCell = stripNode(rule.cellularOutbound, nodeId)
                if (newWifi != rule.wifiOutbound || newCell != rule.cellularOutbound) {
                    map[pkg] = rule.copy(wifiOutbound = newWifi, cellularOutbound = newCell)
                    changed = true
                }
            }
            if (changed) {
                prefs[Keys.POLICIES_JSON] = encodeRules(map)
            }
        }
    }

    companion object {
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
        context.policyDataStore.edit { it[Keys.RESET_FALLBACK_ON_RECOVERY] = enabled }
    }

    suspend fun setAutoStartOnBoot(enabled: Boolean) {
        context.policyDataStore.edit { it[Keys.AUTO_START_ON_BOOT] = enabled }
    }

    suspend fun setAutoStartDelaySec(delaySec: Int) {
        context.policyDataStore.edit { it[Keys.AUTO_START_DELAY_SEC] = sanitizeAutoStartDelaySec(delaySec) }
    }

    suspend fun setShowSystemApps(enabled: Boolean) {
        context.policyDataStore.edit { it[Keys.SHOW_SYSTEM_APPS] = enabled }
    }

    suspend fun setLanBypassEnabled(enabled: Boolean) {
        context.policyDataStore.edit { it[Keys.LAN_BYPASS_ENABLED] = enabled }
    }

    suspend fun setProxyFeatureEnabled(enabled: Boolean) {
        context.policyDataStore.edit { it[Keys.PROXY_FEATURE_ENABLED] = enabled }
    }

    suspend fun setWifiDns(mode: WifiDnsMode, customRaw: String) {
        context.policyDataStore.edit {
            it[Keys.WIFI_DNS_MODE] = mode.key
            it[Keys.WIFI_CUSTOM_DNS] = customRaw.trim()
        }
    }

    suspend fun setCellularDns(mode: CellularDnsMode, customRaw: String) {
        context.policyDataStore.edit {
            it[Keys.CELLULAR_DNS_MODE] = mode.key
            it[Keys.CELLULAR_CUSTOM_DNS] = customRaw.trim()
        }
    }

    suspend fun setProxyDns(mode: ProxyDnsMode, customRaw: String) {
        context.policyDataStore.edit {
            it[Keys.PROXY_DNS_MODE] = mode.key
            it[Keys.PROXY_CUSTOM_DNS] = customRaw.trim()
        }
    }

    suspend fun resetAllPolicies() {
        context.policyDataStore.edit { it.remove(Keys.POLICIES_JSON) }
    }

    // Exports routing rules, DNS settings, proxy groups, and optionally subscriptions (NEVER exports raw proxy node passwords!).
    suspend fun exportBackupJson(
        groups: List<ProxyGroupConfig> = emptyList(),
        subscriptions: List<SubscriptionConfig> = emptyList(),
        includeSubscriptions: Boolean = false,
    ): String {
        val s = currentSettings()
        val root = JSONObject()
        root.put("schemaVersion", 7)
        root.put("resetFallbackOnRecovery", s.resetFallbackOnRecovery)
        root.put("autoStartOnBoot", s.autoStartOnBoot)
        root.put("autoStartDelaySec", s.autoStartDelaySec)
        root.put("lanBypassEnabled", s.lanBypassEnabled)
        root.put("proxyFeatureEnabled", s.proxyFeatureEnabled)
        root.put("wifiDnsMode", s.wifiDnsMode.key)
        root.put("wifiCustomDns", s.wifiCustomDns)
        root.put("cellularDnsMode", s.cellularDnsMode.key)
        root.put("cellularCustomDns", s.cellularCustomDns)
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
                    .put("urlTestUrl", g.urlTestUrl)
                    .put("toleranceMs", g.toleranceMs)
                    .put("intervalSec", g.intervalSec)
            )
        }
        root.put("proxyGroups", grpArr)
        if (includeSubscriptions && subscriptions.isNotEmpty()) {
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

    suspend fun importBackupJson(raw: String): Result<BackupRestoreSummary> = runCatching {
        val root = JSONObject(raw.trim())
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
        context.policyDataStore.edit { prefs ->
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
            if (root.has("autoStartDelaySec")) {
                prefs[Keys.AUTO_START_DELAY_SEC] = sanitizeAutoStartDelaySec(
                    root.optInt("autoStartDelaySec", DEFAULT_AUTO_START_DELAY_SEC)
                )
            }
            if (root.has("lanBypassEnabled")) {
                prefs[Keys.LAN_BYPASS_ENABLED] = root.optBoolean("lanBypassEnabled", true)
            }
            if (root.has("proxyFeatureEnabled")) {
                prefs[Keys.PROXY_FEATURE_ENABLED] = root.optBoolean("proxyFeatureEnabled", false)
            }
            if (root.has("wifiDnsMode")) {
                prefs[Keys.WIFI_DNS_MODE] = WifiDnsMode.fromKey(root.optString("wifiDnsMode")).key
            }
            if (root.has("wifiCustomDns")) {
                prefs[Keys.WIFI_CUSTOM_DNS] = root.optString("wifiCustomDns").trim()
            }
            if (root.has("cellularDnsMode")) {
                prefs[Keys.CELLULAR_DNS_MODE] = CellularDnsMode.fromKey(root.optString("cellularDnsMode")).key
            }
            if (root.has("cellularCustomDns")) {
                prefs[Keys.CELLULAR_CUSTOM_DNS] = root.optString("cellularCustomDns").trim()
            }
            if (root.has("proxyDnsMode")) {
                prefs[Keys.PROXY_DNS_MODE] = ProxyDnsMode.fromKey(root.optString("proxyDnsMode")).key
            }
            if (root.has("proxyCustomDns")) {
                prefs[Keys.PROXY_CUSTOM_DNS] = root.optString("proxyCustomDns").trim()
            }
        }
        BackupRestoreSummary(
            ruleCount = imported.size,
            groupCount = parsedGroups.size,
            subscriptionCount = parsedSubs.size,
            groups = parsedGroups,
            subscriptions = parsedSubs,
            templateCount = importedTemplates?.size ?: 0,
        )
    }
}
