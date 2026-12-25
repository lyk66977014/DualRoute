package com.dualroute.app.ui

import com.dualroute.app.model.*

internal enum class AppListMode(val title: String) {
    FULL("按完整策略"), EXIT("按出站"), NAME("按名称")
}

// UI equality uses saved references, never the display name or selected live group member.
internal fun AppRoutingRule.listKey(mode: AppListMode = AppListMode.FULL): AppRoutingRule {
    fun OutboundRef.displayRef() = if (type == OutboundType.DIRECT) OutboundRef() else OutboundRef(type, nodeIds)
    val active = effectiveOutboundConfig()
    return active.copy(wifiOutbound = active.wifiOutbound.displayRef(),
        cellularOutbound = active.cellularOutbound.displayRef(),
        fallbackOnProxyFailure = mode == AppListMode.FULL && active.fallbackOnProxyFailure)
}

internal fun groupApps(apps: List<InstalledAppItem>, mode: AppListMode): Map<AppRoutingRule?, List<InstalledAppItem>> =
    if (mode == AppListMode.NAME) mapOf(null to apps.sortedBy { it.label.lowercase() })
    else apps.groupBy { it.rule.listKey(mode) }

internal fun groupHint(rule: AppRoutingRule, minutes: Int): String? = when {
    rule.hasPreferredProxyBinding && rule.fallbackOnProxyFailure -> "代理故障持续 ${minutes} 分钟后尝试切换"
    rule.hasPreferredProxyBinding -> "代理故障时等待恢复"
    rule.policy == AppNetworkPolicy.WIFI_ONLY -> "不回退移动数据"
    rule.policy == AppNetworkPolicy.CELLULAR_ONLY -> "不回退 Wi-Fi"
    else -> null
}

internal fun selectSection(current: Set<String>, members: Set<String>): Set<String> =
    if (current.containsAll(members)) current - members else current + members

internal fun templateSections(templates: List<RoutingPolicyTemplate>, pinned: Set<String>, query: String) =
    templates.filter { it.name.contains(query.trim(), ignoreCase = true) }
        .sortedBy { if (it.id in pinned) -1 else it.rule.policy.code }
        .groupBy { if (it.id in pinned) "已置顶" else it.rule.policy.labelZh }
