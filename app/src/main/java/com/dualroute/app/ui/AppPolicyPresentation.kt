package com.dualroute.app.ui

import com.dualroute.app.model.AppNetworkPolicy
import com.dualroute.app.model.AppRoutingRule
import com.dualroute.app.model.OutboundRef
import com.dualroute.app.model.OutboundType

internal enum class AppCategory(val label: String) {
    ALL("全部"),
    SYSTEM("系统默认"),
    DATA("数据"),
    WIFI("Wi-Fi"),
    FIREWALL("防火墙"),
}

internal fun AppNetworkPolicy.category(): AppCategory = when (this) {
    AppNetworkPolicy.SYSTEM_DEFAULT -> AppCategory.SYSTEM
    AppNetworkPolicy.CELLULAR_ONLY, AppNetworkPolicy.CELLULAR_FIRST -> AppCategory.DATA
    AppNetworkPolicy.WIFI_ONLY, AppNetworkPolicy.WIFI_FIRST -> AppCategory.WIFI
    AppNetworkPolicy.BLOCK_ALL -> AppCategory.FIREWALL
}

internal fun AppCategory.options(): List<AppNetworkPolicy> = when (this) {
    AppCategory.DATA -> listOf(AppNetworkPolicy.CELLULAR_ONLY, AppNetworkPolicy.CELLULAR_FIRST)
    AppCategory.WIFI -> listOf(AppNetworkPolicy.WIFI_ONLY, AppNetworkPolicy.WIFI_FIRST)
    else -> emptyList()
}

internal data class AppPolicySummary(
    val primary: String,
    val backup: String? = null,
    val showNetworkRole: Boolean = true,
)

internal fun summarizeAppPolicy(
    rule: AppRoutingRule,
    proxyEnabled: Boolean,
    referenceNames: Map<String, String>,
): AppPolicySummary {
    fun label(network: String, slot: OutboundRef): String {
        if (!proxyEnabled || slot.type == OutboundType.DIRECT) return network
        val configured = slot.nodeIds.mapNotNull(referenceNames::get)
        val name = configured.firstOrNull()?.ifBlank { "未命名节点" } ?: "代理不可用"
        val remaining = configured.size - 1
        return if (remaining > 0) "$network · $name (+$remaining)" else "$network · $name"
    }

    return when (rule.policy) {
        AppNetworkPolicy.SYSTEM_DEFAULT, AppNetworkPolicy.BLOCK_ALL ->
            AppPolicySummary(rule.policy.labelZh, showNetworkRole = false)
        AppNetworkPolicy.WIFI_ONLY -> AppPolicySummary(label("Wi-Fi", rule.wifiOutbound))
        AppNetworkPolicy.CELLULAR_ONLY -> AppPolicySummary(label("数据", rule.cellularOutbound))
        AppNetworkPolicy.WIFI_FIRST ->
            AppPolicySummary(label("Wi-Fi", rule.wifiOutbound), label("数据", rule.cellularOutbound))
        AppNetworkPolicy.CELLULAR_FIRST ->
            AppPolicySummary(label("数据", rule.cellularOutbound), label("Wi-Fi", rule.wifiOutbound))
    }
}
