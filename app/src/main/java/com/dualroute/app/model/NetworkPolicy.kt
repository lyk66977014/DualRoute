package com.dualroute.app.model

import android.net.InetAddresses

enum class AppNetworkPolicy(
    val code: Int,
    val labelZh: String,
    val shortZh: String,
    val descriptionZh: String,
    val needsCellularKeepAlive: Boolean,
) {
    SYSTEM_DEFAULT(
        code = 0,
        labelZh = "系统默认",
        shortZh = "系统默认",
        descriptionZh = "由系统管理网络，不接管该应用流量",
        needsCellularKeepAlive = false,
    ),
    WIFI_ONLY(
        code = 1,
        labelZh = "仅 Wi-Fi",
        shortZh = "仅 Wi-Fi",
        descriptionZh = "仅允许使用 Wi-Fi，不可用时断网，不回退移动数据",
        needsCellularKeepAlive = false,
    ),
    CELLULAR_ONLY(
        code = 2,
        labelZh = "仅移动数据",
        shortZh = "仅移动数据",
        descriptionZh = "仅允许使用移动数据，不可用时断网，不回退 Wi-Fi",
        needsCellularKeepAlive = true,
    ),
    WIFI_FIRST(
        code = 3,
        labelZh = "Wi-Fi 优先",
        shortZh = "Wi-Fi 优先",
        descriptionZh = "优先使用 Wi-Fi，Wi-Fi 不可用时自动尝试移动数据",
        needsCellularKeepAlive = true,
    ),
    CELLULAR_FIRST(
        code = 4,
        labelZh = "移动数据优先",
        shortZh = "数据优先",
        descriptionZh = "优先使用移动数据，移动数据不可用时自动尝试 Wi-Fi",
        needsCellularKeepAlive = true,
    ),
    BLOCK_ALL(
        code = 5,
        labelZh = "禁止联网",
        shortZh = "禁止联网",
        descriptionZh = "阻断该应用的网络连接",
        needsCellularKeepAlive = false,
    );

    companion object {
        fun fromCode(code: Int): AppNetworkPolicy =
            entries.firstOrNull { it.code == code } ?: SYSTEM_DEFAULT
    }
}

fun parseCustomDnsServers(raw: String): List<String> {
    if (raw.isBlank()) return emptyList()
    return raw.split(',', ';', ' ', '\t', '\n', '\r')
        .map { it.trim() }
        .filter { it.isNotEmpty() && InetAddresses.isNumericAddress(it) }
        .distinct()
}

enum class WifiDnsMode(
    val key: String,
    val labelZh: String,
    val descZh: String,
    val servers: List<String>,
) {
    ROUTER_AUTO(
        key = "router",
        labelZh = "Wi-Fi 路由器默认",
        descZh = "优先使用 Wi-Fi / 随身 Wi-Fi 下发的 DNS（国内 CDN 调度最准）",
        servers = emptyList(),
    ),
    ALIDNS(
        key = "alidns",
        labelZh = "阿里 AliDNS",
        descZh = "223.5.5.5 / 223.6.6.6 · 2400:3200::1",
        servers = listOf("223.5.5.5", "223.6.6.6", "2400:3200::1", "2400:3200:baba::1"),
    ),
    DNSPOD(
        key = "dnspod",
        labelZh = "腾讯 DNSPod",
        descZh = "119.29.29.29 · 2402:4e00::",
        servers = listOf("119.29.29.29", "2402:4e00::"),
    ),
    VOLCENGINE(
        key = "volcengine",
        labelZh = "火山引擎 TrafficRoute",
        descZh = "180.184.1.1 / 180.184.2.2（IPv4）",
        servers = listOf("180.184.1.1", "180.184.2.2"),
    ),
    CUSTOM(
        key = "custom",
        labelZh = "自定义 IP",
        descZh = "手动填写 IPv4 / IPv6 DNS（逗号或换行分隔）",
        servers = emptyList(),
    );

    companion object {
        fun fromKey(key: String?): WifiDnsMode =
            entries.firstOrNull { it.key == key } ?: ROUTER_AUTO
    }
}

enum class CellularDnsMode(
    val key: String,
    val labelZh: String,
    val descZh: String,
    val servers: List<String>,
) {
    CARRIER_AUTO(
        key = "carrier",
        labelZh = "漫游运营商默认",
        descZh = "优先使用移动数据网卡下发的运营商 DNS（无则回退 1.1.1.1）",
        servers = emptyList(),
    ),
    CLOUDFLARE(
        key = "cloudflare",
        labelZh = "Cloudflare (1.1.1.1)",
        descZh = "1.1.1.1 / 1.0.0.1 · 2606:4700:4700::1111",
        servers = listOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111"),
    ),
    GOOGLE(
        key = "google",
        labelZh = "Google (8.8.8.8)",
        descZh = "8.8.8.8 / 8.8.4.4 · 2001:4860:4860::8888",
        servers = listOf("8.8.8.8", "8.8.4.4", "2001:4860:4860::8888"),
    ),
    QUAD9(
        key = "quad9",
        labelZh = "Quad9 (9.9.9.9)",
        descZh = "9.9.9.9 / 149.112.112.112 · 2620:fe::fe",
        servers = listOf("9.9.9.9", "149.112.112.112", "2620:fe::fe"),
    ),
    ADGUARD(
        key = "adguard",
        labelZh = "AdGuard DNS（去广告）",
        descZh = "94.140.14.14 / 94.140.15.15 · 2a10:50c0::ad1:ff",
        servers = listOf("94.140.14.14", "94.140.15.15", "2a10:50c0::ad1:ff", "2a10:50c0::ad2:ff"),
    ),
    CUSTOM(
        key = "custom",
        labelZh = "自定义 IP",
        descZh = "手动填写 IPv4 / IPv6 DNS（逗号或换行分隔）",
        servers = emptyList(),
    );

    companion object {
        fun fromKey(key: String?): CellularDnsMode =
            entries.firstOrNull { it.key == key } ?: CARRIER_AUTO
    }
}

enum class ProxyDnsMode(
    val key: String,
    val labelZh: String,
    val descZh: String,
    val servers: List<String>,
) {
    CLOUDFLARE(
        key = "cloudflare",
        labelZh = "Cloudflare (1.1.1.1 · 默认)",
        descZh = "1.1.1.1 · 2606:4700:4700::1111（经代理隧道解析）",
        servers = listOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111"),
    ),
    GOOGLE(
        key = "google",
        labelZh = "Google (8.8.8.8)",
        descZh = "8.8.8.8 · 2001:4860:4860::8888（经代理隧道解析）",
        servers = listOf("8.8.8.8", "8.8.4.4", "2001:4860:4860::8888"),
    ),
    QUAD9(
        key = "quad9",
        labelZh = "Quad9 (9.9.9.9)",
        descZh = "9.9.9.9 · 2620:fe::fe（经代理隧道解析）",
        servers = listOf("9.9.9.9", "149.112.112.112", "2620:fe::fe"),
    ),
    ADGUARD(
        key = "adguard",
        labelZh = "AdGuard DNS（去广告）",
        descZh = "94.140.14.14 · 2a10:50c0::ad1:ff（经代理隧道解析）",
        servers = listOf("94.140.14.14", "94.140.15.15", "2a10:50c0::ad1:ff", "2a10:50c0::ad2:ff"),
    ),
    CUSTOM(
        key = "custom",
        labelZh = "自定义 IP",
        descZh = "手动填写 IPv4 / IPv6 DNS（逗号或换行分隔）",
        servers = emptyList(),
    );

    companion object {
        fun fromKey(key: String?): ProxyDnsMode =
            entries.firstOrNull { it.key == key } ?: CLOUDFLARE
    }
}

// Forward-compatible outbound schema for V0.5+ per-network proxy node binding.
enum class OutboundType { DIRECT, PROXY }

enum class ProxyProtocol(
    val key: String,
    val labelZh: String,
    val supportsUdpDefault: Boolean,
) {
    VLESS("vless", "VLESS", supportsUdpDefault = true),
    HYSTERIA2("hysteria2", "Hysteria2", supportsUdpDefault = true),
    SHADOWSOCKS("shadowsocks", "Shadowsocks", supportsUdpDefault = true),
    TROJAN("trojan", "Trojan", supportsUdpDefault = true),
    VMESS("vmess", "VMess", supportsUdpDefault = true),
    SOCKS5("socks5", "SOCKS5", supportsUdpDefault = true),
    HTTP("http", "HTTP 代理", supportsUdpDefault = false);

    companion object {
        fun fromKey(key: String?): ProxyProtocol = when (key?.lowercase()?.trim()) {
            "vless" -> VLESS
            "hysteria2", "hy2", "hysteria" -> HYSTERIA2
            "shadowsocks", "ss" -> SHADOWSOCKS
            "trojan" -> TROJAN
            "vmess" -> VMESS
            "http", "https" -> HTTP
            else -> SOCKS5
        }
    }
}

internal fun ProxyProtocol.acceptsSecurity(value: String): Boolean {
    val mode = value.trim().lowercase()
    return when (this) {
        ProxyProtocol.HTTP -> mode in setOf("none", "tls")
        ProxyProtocol.SOCKS5 -> mode == "none"
        ProxyProtocol.HYSTERIA2 -> mode == "tls" || mode == "none" // transport always enables TLS
        else -> mode in setOf("none", "tls", "reality")
    }
}

data class ProxyNodeConfig(
    val id: String,
    val name: String,
    val protocol: ProxyProtocol = ProxyProtocol.VLESS,
    val host: String,
    val port: Int,
    val username: String = "",
    val password: String = "",
    val udpEnabled: Boolean = true,
    // V0.6 Xray-core protocol parameters
    val uuid: String = "",
    val flow: String = "",
    val encryption: String = "",
    val network: String = "tcp",
    val security: String = "none",
    val sni: String = "",
    val fingerprint: String = "",
    val publicKey: String = "",
    val shortId: String = "",
    val spiderX: String = "",
    val alpn: String = "",
    val allowInsecure: Boolean = false,
    val pinSha256: String = "",
    val transportHost: String = "",
    val transportPath: String = "",
    val transportMode: String = "",
    val hy2Obfs: String = "",
    val hy2ObfsPassword: String = "",
    val hy2Ports: String = "",
    val hy2UpMbps: Int = 0,
    val hy2DownMbps: Int = 0,
    val subscriptionId: String = "",
    val subscriptionName: String = "",
) {
    val maskedEndpoint: String get() = "$host:$port"

    val isInfoPlaceholder: Boolean
        get() {
            if (host == "0.0.0.0" ||
                ((host == "127.0.0.1" || host == "::1" || host.equals("localhost", ignoreCase = true)) &&
                    (port == 53 || port == 1 || port == 80))
            ) {
                return true
            }
            val n = name.trim()
            return n.contains("剩余流量") ||
                n.contains("流量剩余") ||
                n.contains("套餐到期") ||
                n.contains("到期时间") ||
                n.contains("过期时间") ||
                n.contains("距离下次重置") ||
                n.contains("更新订阅") ||
                n.contains("最新官网") ||
                n.contains("官网:") ||
                n.contains("官网：")
        }

    val protocolBadgeZh: String
        get() = when {
            protocol == ProxyProtocol.VLESS && security.equals("reality", ignoreCase = true) -> "VLESS·REALITY"
            protocol == ProxyProtocol.HYSTERIA2 -> "Hysteria2"
            protocol == ProxyProtocol.SHADOWSOCKS && encryption.startsWith("2022-", ignoreCase = true) -> "SS-2022"
            else -> protocol.labelZh
        }
}

data class SubscriptionConfig(
    val id: String,
    val name: String,
    val url: String,
    val userAgent: String = "",
    val lastUpdatedAt: Long = 0L,
    val nodeCount: Int = 0,
    val uploadBytes: Long = -1L,
    val downloadBytes: Long = -1L,
    val totalBytes: Long = -1L,
    val expireEpochSec: Long = -1L,
) {
    fun hasUsageInfo(): Boolean = totalBytes > 0L || expireEpochSec > 0L
}

data class ProxyHealthUi(
    val pathKey: String,
    val kind: String,
    val nodeId: String,
    val status: String,
    val latencyMs: Long = 0,
    val lastError: String = "",
    val probeSource: String = "",
    val latencyAt: Long = 0,
    val exitState: String = "",
    val exitAt: Long = 0,
    val lastCheckedAt: Long = 0,
    val exitIpv4: String = "",
    val exitIpv6: String = "",
    val exitLoc: String = "",
    val hasV4: Boolean = false,
    val hasV6: Boolean = false,
    val exitChecked: Boolean = false,
    val manualSample: Boolean = false,
    val manualFailed: Boolean = false,
)

const val PROXY_GROUP_REF_PREFIX = "group:"
const val DEFAULT_URL_TEST_URL = "https://cp.cloudflare.com/generate_204"
const val DEFAULT_URL_TEST_TOLERANCE_MS = 100
const val DEFAULT_URL_TEST_INTERVAL_SEC = 300

val URL_TEST_URL_PRESETS = listOf(
    "Cloudflare" to DEFAULT_URL_TEST_URL,
    "Google" to "https://www.google.com/generate_204",
    "Google Connectivity" to "https://connectivitycheck.gstatic.com/generate_204",
)
val URL_TEST_INTERVAL_OPTIONS = listOf("3 分钟" to 180, "5 分钟" to 300, "10 分钟" to 600)

internal fun proxyRestriction(host: String, enabled: Boolean): String? = when {
    ':' in host && '%' in host -> "不支持作用域地址"
    needsProxyV6(host, enabled) -> "需要 IPv6"
    else -> null
}

internal fun groupAvailability(hosts: List<String>, enabled: Boolean): String? {
    val reasons = hosts.mapNotNull { proxyRestriction(it, enabled) }
    if (reasons.isEmpty()) return null
    val prefix = if (hosts.size == reasons.size) "全部跳过" else "已跳过"
    val kind = if (reasons.all { it == "需要 IPv6" }) "需要 IPv6 的" else "不兼容"
    return "$prefix ${reasons.size} 个${kind}节点"
}

internal fun groupPickerSubtitle(group: ProxyGroupConfig, nodes: List<ProxyNodeConfig>, enabled: Boolean): String {
    val ids = resolveGroupNodeIds(group, nodes).toSet()
    val warning = groupAvailability(nodes.filter { it.id in ids }.map { it.host }, enabled)
    return listOfNotNull(group.mode.labelZh, warning).joinToString(" · ")
}

internal fun needsProxyV6(host: String, enabled: Boolean): Boolean {
    if (enabled || ':' !in host) return false
    val literal = host.trim().removeSurrounding("[", "]").substringBefore('%')
    // A colon is mandatory, so no hostname resolution is necessary.
    return literal.all { it in "0123456789abcdefABCDEF:." } &&
        runCatching { java.net.InetAddress.getByName(literal) is java.net.Inet6Address }.getOrDefault(false)
}

internal fun confirmProxyV6(current: Boolean, requested: Boolean, locked: Boolean) =
    !current && requested && !locked

internal fun incompatibleProbe(url: String, enabled: Boolean) =
    // Match Go's URL hostname check even for IPv4-mapped IPv6 literals.
    !enabled && runCatching { java.net.URI(url).host?.contains(':') == true }.getOrDefault(false)

private fun scopedHost(host: String?) = host != null && ':' in host && '%' in host

internal fun scopedProbeUrl(url: String) =
    runCatching { scopedHost(java.net.URI(url).host) }.getOrDefault(false)

fun validProbeUrl(value: String) = runCatching {
    val uri = java.net.URI(value)
    uri.scheme in listOf("https", "http") && !uri.host.isNullOrBlank() && !scopedHost(uri.host) &&
        uri.userInfo == null && uri.fragment == null && (uri.port == -1 || uri.port in 1..65535)
}.getOrDefault(false)

enum class ProxyGroupMode(
    val key: String,
    val labelZh: String,
    val descZh: String,
) {
    URL_TEST(
        key = "urltest",
        labelZh = "最低延迟 (URLTest)",
        descZh = "按实测延迟自动挑最快健康节点，支持容差防抖、多订阅与别名正则筛选",
    ),
    MANUAL(
        key = "manual",
        labelZh = "故障转移 (主备)",
        descZh = "严格按「主 → 备1 → 备2」顺序故障切换，主节点恢复自动切回",
    );

    companion object {
        fun fromKey(key: String?): ProxyGroupMode =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: MANUAL
    }
}

data class ProxyGroupConfig(
    val id: String,
    val name: String,
    val mode: ProxyGroupMode = ProxyGroupMode.URL_TEST,
    val useManualNodes: Boolean = false,
    val nodeIds: List<String> = emptyList(),
    val subscriptionIds: List<String> = emptyList(),
    val aliasRegex: String = "",
    val urlTestUrl: String = DEFAULT_URL_TEST_URL,
    val toleranceMs: Int = DEFAULT_URL_TEST_TOLERANCE_MS,
    val intervalSec: Int = DEFAULT_URL_TEST_INTERVAL_SEC,
) {
    val refId: String get() = "$PROXY_GROUP_REF_PREFIX$id"
}

/**
 * Validates [pattern] as a case-insensitive regular expression.
 * Returns `(regex, null)` on success (or `(null, null)` if blank), or `(null, errorMessage)` if invalid.
 */
fun compileAliasRegex(pattern: String): Pair<Regex?, String?> {
    val p = pattern.trim()
    if (p.isEmpty()) return null to null
    return try {
        Regex(p, RegexOption.IGNORE_CASE) to null
    } catch (e: Exception) {
        null to (e.message?.lineSequence()?.firstOrNull() ?: "正则表达式语法错误")
    }
}

/**
 * Resolves a [ProxyGroupConfig] into an ordered concrete list of real proxy node IDs.
 * For [ProxyGroupMode.URL_TEST], applies husi/sing-box-style [ProxyGroupConfig.toleranceMs]
 * against [currentPrimaryId] so minor latency jitter never flaps the active node.
 */
fun resolveGroupNodeIds(
    group: ProxyGroupConfig,
    nodes: List<ProxyNodeConfig>,
    nodeHealth: Map<String, ProxyHealthUi> = emptyMap(),
    currentPrimaryId: String? = null,
    maxAutoNodes: Int = Int.MAX_VALUE,
): List<String> {
    val nodeById = nodes.associateBy { it.id }
    if (group.mode == ProxyGroupMode.MANUAL) {
        return group.nodeIds.filter { it in nodeById }.distinct()
    }

    val candidates: List<ProxyNodeConfig> = if (group.useManualNodes) {
        group.nodeIds.mapNotNull { nodeById[it] }.distinctBy { it.id }
    } else {
        val subSet = group.subscriptionIds.filter { it.isNotBlank() }.toSet()
        val rawPattern = group.aliasRegex.trim()
        val (compiledRegex, _) = compileAliasRegex(rawPattern)
        val fallbackTerms = if (rawPattern.isNotEmpty() && compiledRegex == null) {
            rawPattern.split(',', '，', '|', ';', ' ').map { it.trim() }.filter { it.isNotEmpty() }
        } else {
            emptyList()
        }
        nodes.asSequence()
            .filterNot { it.isInfoPlaceholder }
            .filter { n -> subSet.isEmpty() || n.subscriptionId in subSet }
            .filter { n ->
                when {
                    rawPattern.isEmpty() -> true
                    compiledRegex != null -> compiledRegex.containsMatchIn(n.name)
                    else -> fallbackTerms.any { kw -> n.name.contains(kw, ignoreCase = true) }
                }
            }
            .toList()
    }

    if (candidates.isEmpty()) return emptyList()

    fun healthOf(n: ProxyNodeConfig): ProxyHealthUi? =
        nodeHealth["WIFI:node:${n.id}"] ?: nodeHealth["CELLULAR:node:${n.id}"]

    val sorted = candidates.sortedWith(
        compareBy<ProxyNodeConfig>(
            { n ->
                when (healthOf(n)?.status) {
                    "HEALTHY" -> 0
                    "RECOVERING", "DEGRADED" -> 1
                    null -> 2
                    else -> 3
                }
            },
            { n ->
                val h = healthOf(n)
                if (h != null && h.status == "HEALTHY" && h.latencyMs > 0L) h.latencyMs else Long.MAX_VALUE
            },
            { it.name.lowercase() },
        )
    )

    // Apply URLTest tolerance (husi / sing-box semantics):
    // Keep currentPrimaryId at index 0 if it is still HEALTHY and best is NOT strictly faster by > toleranceMs.
    val tol = group.toleranceMs.coerceAtLeast(0).toLong()
    val ordered = if (!currentPrimaryId.isNullOrBlank() && tol > 0L && sorted.size > 1) {
        val best = sorted.first()
        val curIdx = sorted.indexOfFirst { it.id == currentPrimaryId }
        if (curIdx > 0) {
            val curNode = sorted[curIdx]
            val bestH = healthOf(best)
            val curH = healthOf(curNode)
            val curHealthy = curH != null && curH.status == "HEALTHY" && curH.latencyMs > 0L
            val bestHealthy = bestH != null && bestH.status == "HEALTHY" && bestH.latencyMs > 0L
            if (curHealthy && (!bestHealthy || bestH!!.latencyMs >= curH!!.latencyMs - tol)) {
                val reordered = ArrayList<ProxyNodeConfig>(sorted.size)
                reordered.add(curNode)
                for (i in sorted.indices) {
                    if (i != curIdx) reordered.add(sorted[i])
                }
                reordered
            } else {
                sorted
            }
        } else {
            sorted
        }
    } else {
        sorted
    }

    return ordered.asSequence().map { it.id }.take(maxAutoNodes).toList()
}

/**
 * Expands any `group:<id>` references in [rawIds] into concrete real proxy node IDs,
 * preserving priority order and deduplicating.
 */
fun expandOutboundNodeIds(
    rawIds: List<String>,
    nodes: List<ProxyNodeConfig>,
    groups: List<ProxyGroupConfig>,
    nodeHealth: Map<String, ProxyHealthUi> = emptyMap(),
    activeGroupPrimary: Map<String, String> = emptyMap(),
    onGroupResolved: ((groupId: String, primaryNodeId: String) -> Unit)? = null,
): List<String> {
    if (rawIds.isEmpty()) return emptyList()
    val groupById = groups.associateBy { it.id }
    val nodeIdsSet = nodes.mapTo(HashSet()) { it.id }
    val out = ArrayList<String>()
    val seen = HashSet<String>()
    for (entry in rawIds) {
        if (entry.startsWith(PROXY_GROUP_REF_PREFIX)) {
            val gid = entry.removePrefix(PROXY_GROUP_REF_PREFIX)
            val grp = groupById[gid] ?: continue
            val resolved = resolveGroupNodeIds(
                group = grp,
                nodes = nodes,
                nodeHealth = nodeHealth,
                currentPrimaryId = activeGroupPrimary[gid],
            )
            if (resolved.isNotEmpty()) {
                onGroupResolved?.invoke(gid, resolved.first())
            }
            for (nid in resolved) {
                if (seen.add(nid)) out.add(nid)
            }
        } else if (entry in nodeIdsSet && seen.add(entry)) {
            out.add(entry)
        }
    }
    return out
}

/**
 * Expands an [OutboundRef] while strictly preserving explicit [OutboundType.PROXY] intent
 * even when all referenced nodes/groups currently resolve to an empty candidate list.
 */
fun expandOutboundRef(
    ref: OutboundRef,
    nodes: List<ProxyNodeConfig>,
    groups: List<ProxyGroupConfig>,
    nodeHealth: Map<String, ProxyHealthUi> = emptyMap(),
    activeGroupPrimary: Map<String, String> = emptyMap(),
    onGroupResolved: ((groupId: String, primaryNodeId: String) -> Unit)? = null,
): OutboundRef {
    if (ref.type != OutboundType.PROXY) {
        return OutboundRef(type = OutboundType.DIRECT)
    }
    val ids = expandOutboundNodeIds(
        rawIds = ref.nodeIds,
        nodes = nodes,
        groups = groups,
        nodeHealth = nodeHealth,
        activeGroupPrimary = activeGroupPrimary,
        onGroupResolved = onGroupResolved,
    )
    return OutboundRef(type = OutboundType.PROXY, nodeIds = ids)
}

data class OutboundRef(
    val type: OutboundType = OutboundType.DIRECT,
    val nodeIds: List<String> = emptyList(),
    // Runtime only. Preserve the selected group identity after expansion.
    val binding: String = "",
    val autoGroup: Boolean = false,
)

data class AppRoutingRule(
    val policy: AppNetworkPolicy = AppNetworkPolicy.SYSTEM_DEFAULT,
    val wifiOutbound: OutboundRef = OutboundRef(),
    val cellularOutbound: OutboundRef = OutboundRef(),
    val fallbackOnProxyFailure: Boolean = true,
) {
    val hasProxyOutbound: Boolean
        get() = wifiOutbound.type == OutboundType.PROXY || cellularOutbound.type == OutboundType.PROXY

    val hasPreferredProxyBinding: Boolean
        get() = when (policy) {
            AppNetworkPolicy.WIFI_FIRST -> wifiOutbound
            AppNetworkPolicy.CELLULAR_FIRST -> cellularOutbound
            else -> null
        }?.let { it.type == OutboundType.PROXY && it.nodeIds.isNotEmpty() } == true

    fun effectiveOutboundConfig() = copy(
        wifiOutbound = if (policy.usesWifiOutbound) wifiOutbound else OutboundRef(),
        cellularOutbound = if (policy.usesCellularOutbound) cellularOutbound else OutboundRef(),
        fallbackOnProxyFailure = hasPreferredProxyBinding && fallbackOnProxyFailure,
    )
}

internal val AppNetworkPolicy.usesWifiOutbound: Boolean
    get() = this == AppNetworkPolicy.WIFI_ONLY || this == AppNetworkPolicy.WIFI_FIRST || this == AppNetworkPolicy.CELLULAR_FIRST

internal val AppNetworkPolicy.usesCellularOutbound: Boolean
    get() = this == AppNetworkPolicy.CELLULAR_ONLY || this == AppNetworkPolicy.CELLULAR_FIRST || this == AppNetworkPolicy.WIFI_FIRST

enum class PhysicalLinkState(val labelZh: String) {
    UNAVAILABLE("未连接"),
    VALIDATING("检测中"),
    READY("可用"),
}

data class PhysicalNetworkInfo(
    val state: PhysicalLinkState = PhysicalLinkState.UNAVAILABLE,
    val handle: Long = 0L,
    val hasV4: Boolean = false,
    val hasV6: Boolean = false,
    val localIpv4: String = "",
    val localIpv6: String = "",
    val signalDbm: Int? = null,
    val signalLevel: Int? = null,
    val isRoaming: Boolean = false,
    val downKbps: Int = 0,
    val publicIp: String = "",
    val publicIpv6: String = "",
    val publicRegion: String = "",
    val probingPublicIp: Boolean = false,
    val v4Reachable: Boolean? = null,
    val v6Reachable: Boolean? = null,
    val dnsServers: List<String> = emptyList(),
    val linkSample: LinkSample? = null,
    val checkingLink: Boolean = false,
    val validatedBySystem: Boolean = false,
    val validatedByProbe: Boolean = false,
    val interfaceName: String = "",
    val wifiSsid: String = "",
    val simCarrierName: String = "",
    val simCountryIso: String = "",
    val carrierName: String = "",
    val carrierCountryIso: String = "",
) {
    val isReady: Boolean get() = state == PhysicalLinkState.READY && handle != 0L && (hasV4 || hasV6)

    val effectiveHasV4: Boolean get() = hasV4
    val effectiveHasV6: Boolean get() = hasV6

    fun carrierBadgeZh(): String {
        val simIso = simCountryIso.trim().uppercase()
        val netIso = carrierCountryIso.trim().uppercase()
        val rawSimOp = simCarrierName.trim()
        val netOp = carrierName.trim()
        val simOp = if (rawSimOp.equals("Android", ignoreCase = true) && netOp.isNotEmpty()) "" else rawSimOp
        fun label(name: String, iso: String): String {
            if (iso.length != 2 || iso.any { it !in 'A'..'Z' }) return name
            val flag = buildString { iso.forEach { appendCodePoint(0x1F1E6 + (it - 'A')) } }
            return "$flag ${name.ifBlank { iso }}"
        }
        val home = label(simOp, simIso)
        val current = label(netOp, netIso)
        val abroad = simIso.isNotEmpty() && netIso.isNotEmpty() && simIso != netIso
        return when {
            (isRoaming || abroad) && home.isNotEmpty() && current.isNotEmpty() &&
                !home.equals(current, ignoreCase = true) -> "$home → $current"
            simOp.isNotEmpty() -> home
            else -> current.ifBlank { home }
        }
    }
}

data class DualNetworkSnapshot(
    val wifi: PhysicalNetworkInfo = PhysicalNetworkInfo(),
    val cellular: PhysicalNetworkInfo = PhysicalNetworkInfo(),
    val other: PhysicalNetworkInfo = PhysicalNetworkInfo(),
    val cellularRequested: Boolean = false,
    val privateDnsMode: String = "unknown",
)

data class RouteEventUi(
    val time: Long,
    val proto: String,
    val uid: Int,
    val policy: Int,
    val target: String,
    val result: String,
    val reason: String,
)

data class UidTrafficStatsUi(
    val wifiBytes: Long = 0,
    val cellularBytes: Long = 0,
    val blockedFlows: Long = 0,
    val lastExit: String = "",
    val lastExitAt: Long = 0,
    val lastBlockReason: String = "",
    val lastBlockProto: String = "",
    val lastBlockIsV6: Boolean = false,
    val lastBlockPort: Int = 0,
    val lastBlockAt: Long = 0,
)

data class EngineStatsUi(
    val running: Boolean = false,
    val activeTcp: Long = 0,
    val activeUdp: Long = 0,
    val wifiBytes: Long = 0,
    val cellularBytes: Long = 0,
    val blockedFlows: Long = 0,
    val uidUnresolved: Long = 0,
    val dnsWifiCount: Long = 0,
    val dnsCellCount: Long = 0,
    val groupActivity: Map<String, Long> = emptyMap(),
    val uidStats: Map<Int, UidTrafficStatsUi> = emptyMap(),
    val nodeHealth: Map<String, ProxyHealthUi> = emptyMap(),
    val proxyExits: Map<String, ProxyHealthUi> = emptyMap(),
    val manualResults: Map<String, ProxyHealthUi> = emptyMap(),
    val recentEvents: List<RouteEventUi> = emptyList(),
) {
    /** UI only. Routing and URLTest must always read nodeHealth directly. */
    fun displayHealth(): Map<String, ProxyHealthUi> {
        if (manualResults.isEmpty() && proxyExits.isEmpty()) return nodeHealth
        val shown = nodeHealth.toMutableMap()
        for ((key, sample) in manualResults) {
            val live = nodeHealth[key]
            if (live != null && (live.status != "HEALTHY" ||
                    (if (sample.status == "HEALTHY") sample.latencyAt else sample.lastCheckedAt) < live.latencyAt)) continue
            shown[key] = when {
                sample.status != "HEALTHY" && live != null -> live.copy(manualFailed = true)
                else -> sample.copy(manualSample = true)
            }
        }
        for ((key, exit) in proxyExits) {
            val sample = shown[key] ?: exit.copy(status = "UNKNOWN")
            val latest = manualResults[key]?.takeIf { it.exitAt > exit.exitAt } ?: exit
            shown[key] = sample.copy(
                exitState = latest.exitState.ifEmpty { if (latest.exitChecked) "ok" else "failed" },
                exitAt = latest.exitAt, exitChecked = latest.exitChecked,
                exitIpv4 = latest.exitIpv4, exitIpv6 = latest.exitIpv6, exitLoc = latest.exitLoc,
                hasV4 = latest.hasV4, hasV6 = latest.hasV6,
            )
        }
        return shown
    }
}

data class InstalledAppItem(
    val sharedCount: Int = 1,
    val sharedConflict: Boolean = false,
    val sharedPartiallyManaged: Boolean = false,
    val packageName: String,
    val label: String,
    val uid: Int,
    val isSystem: Boolean,
    val policy: AppNetworkPolicy,
    val rule: AppRoutingRule = AppRoutingRule(policy = policy),
)
