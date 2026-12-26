package com.dualroute.app.data

import com.dualroute.app.model.*
import org.json.JSONObject

internal fun backupLinks(root: JSONObject): LinkChecks {
    fun field(key: String, default: String) = if (root.has(key))
        root.get(key) as? String ?: error("无效的检测地址") else default
    val defaults = LinkChecks()
    return LinkChecks(
        LinkPair(field("wifiProbe", defaults.wifi.main), field("wifiSpare", defaults.wifi.spare)),
        LinkPair(field("mobileProbe", defaults.mobile.main), field("mobileSpare", defaults.mobile.spare)),
    ).also { require(it.wifi.valid && it.mobile.valid) { "请检查主备检测地址" } }
}

// Only the import boundary is strict. Keep tolerant readers for existing on-device data.
internal fun validateBackup(root: JSONObject, full: Boolean) {
    fun JSONObject.integer(key: String): Int = get(key) as? Int ?: error("无效整数")
    fun JSONObject.text(key: String): String = (get(key) as? String)?.takeIf { it.isNotBlank() }
        ?: error("无效文本")
    fun JSONObject.flag(key: String) {
        if (has(key)) require(get(key) is Boolean)
    }
    fun JSONObject.ids(key: String) {
        if (!has(key)) return
        val list = getJSONArray(key)
        val seen = hashSetOf<String>()
        for (i in 0 until list.length()) {
            val id = list.get(i)
            require(id is String && id.isNotBlank() && seen.add(id))
        }
    }
    val version = if (root.has("schemaVersion")) root.integer("schemaVersion") else 1
    require(if (full) version == 8 else version in 1..7)
    fun policy(v: Any) = require(v is Int && AppNetworkPolicy.entries.any { it.code == v })
    fun rule(o: JSONObject, complete: Boolean) {
        policy(o.get("policy"))
        o.flag("fallbackOnProxyFailure")
        if (complete) require(o.has("fallbackOnProxyFailure"))
        for (field in listOf("wifiOutbound", "cellularOutbound")) {
            if (!complete && !o.has(field)) continue
            val slot = o.getJSONObject(field)
            val type = slot.text("type")
            require(type == "PROXY" || type == "DIRECT")
            if (complete || type == "PROXY") require(slot.has("nodeIds"))
            slot.ids("nodeIds")
            if (type == "DIRECT") require((slot.optJSONArray("nodeIds")?.length() ?: 0) == 0)
        }
    }
    require(root.has("rules") || (!full && root.has("policies")))
    for (field in listOf("rules","policies")) {
        if (!root.has(field)) continue
        val map = root.getJSONObject(field)
        for (pkg in map.keys()) {
            require(pkg.isNotBlank())
            val value = map.get(pkg)
            if (field == "rules" && value is JSONObject) rule(value, version >= 7)
            else {
                require(!full || field == "policies")
                policy(value)
            }
        }
    }
    fun section(key: String, validate: (JSONObject) -> Unit) {
        if (!full && !root.has(key)) return
        val items = root.getJSONArray(key)
        val ids = hashSetOf<String>()
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            require(ids.add(item.text("id")))
            validate(item)
        }
    }
    section("routingTemplates") {
        require(it.text("name").trim().length <= 60)
        rule(it.getJSONObject("rule"), true)
    }
    section("proxyGroups") { group ->
        if (full || group.has("mode")) require(ProxyGroupMode.entries.any { it.key == group.text("mode") })
        group.flag("useManualNodes")
        group.ids("nodeIds")
        group.ids("subscriptionIds")
        if (full) require(group.has("useManualNodes") && group.has("nodeIds") && group.has("subscriptionIds"))
        if (group.has("aliasRegex")) require(group.get("aliasRegex") is String)
    }
    section("subscriptions") {
        require(validSubscriptionUrl(it.text("url")))
    }
    if (full) section("nodes") {
        require(!it.text("id").startsWith(PROXY_GROUP_REF_PREFIX))
        val protocol = ProxyProtocol.entries.single { p -> p.key == it.text("protocol") }
        require(protocol.acceptsSecurity(it.text("security")))
        it.text("host")
        require(it.integer("port") in 1..65535)
        it.flag("udpEnabled")
        it.flag("allowInsecure")
    } else require(!root.has("nodes"))
    for (key in listOf("showSystemApps", "resetFallbackOnRecovery", "autoStartOnBoot", "lanBypassEnabled", "proxyFeatureEnabled")) {
        if (full) require(root.has(key))
        root.flag(key)
    }
    if (full || root.has("probeMinutes")) require(root.integer("probeMinutes") in 1..1440)
    if (full || root.has("probeUrl")) require(validProbeUrl(root.text("probeUrl"))) { "代理检测地址无效，请检查网址并移除 IPv6 作用域" }
    if (root.has("autoStartDelaySec")) require(root.integer("autoStartDelaySec") in PolicyStore.AUTO_START_DELAY_OPTIONS_SEC)
    if (full || root.has("wifiDnsMode")) require(WifiDnsMode.entries.any { it.key == root.text("wifiDnsMode") })
    if (full || root.has("cellularDnsMode")) require(CellularDnsMode.entries.any { it.key == root.text("cellularDnsMode") })
    for (network in listOf("wifi", "cellular", "proxy")) {
        val key = network + "CustomDns"
        if (root.has(key)) require(root.get(key) is String) { "自定义 DNS 必须是文本" }
        if (full && root.optString(network + "DnsMode") == "custom") {
            require(parseCustomDnsServers(root.text(key)).isNotEmpty()) { "缺少有效的自定义 DNS 地址" }
        }
    }
    if (full) { root.flag("proxyIpv6Enabled"); root.flag("hideRecent"); backupLinks(root) }
    if (full || root.has("proxyDnsMode")) require(ProxyDnsMode.entries.any { it.key == root.text("proxyDnsMode") })
}

// Legacy tokens may contain spaces or pipes. Validate authority without rewriting the token.
internal fun validSubscriptionUrl(raw: String): Boolean {
    if (raw.any { it.isISOControl() } || raw != raw.trim()) return false
    return runCatching {
        val uri = java.net.URI(raw.substringBefore('?').substringBefore('#'))
        uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank() &&
            (uri.port == -1 || uri.port in 1..65535)
    }.getOrDefault(false)
}
