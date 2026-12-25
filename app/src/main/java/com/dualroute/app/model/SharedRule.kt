package com.dualroute.app.model

internal data class SharedRule(val rule: AppRoutingRule, val conflict: Boolean) {
    // Only active fields are shared. An editor may restore its own package's dormant fields.
    fun forMember(previous: AppRoutingRule): AppRoutingRule = if (conflict) rule else rule.copy(
        wifiOutbound = if (rule.policy.usesWifiOutbound) rule.wifiOutbound else previous.wifiOutbound,
        cellularOutbound = if (rule.policy.usesCellularOutbound) rule.cellularOutbound else previous.cellularOutbound,
        fallbackOnProxyFailure = if (rule.hasPreferredProxyBinding) rule.fallbackOnProxyFailure else previous.fallbackOnProxyFailure,
    )
}

internal fun sharedRule(rules: Collection<AppRoutingRule>): SharedRule {
    val active = rules.filter { it.policy != AppNetworkPolicy.SYSTEM_DEFAULT }
        .map { it.effectiveOutboundConfig() }.distinct()
    if (active.size > 1) return SharedRule(
        AppRoutingRule(policy = AppNetworkPolicy.BLOCK_ALL, fallbackOnProxyFailure = false), true,
    )
    val common = AppRoutingRule(
        wifiOutbound = rules.map { it.wifiOutbound }.distinct().singleOrNull() ?: OutboundRef(),
        cellularOutbound = rules.map { it.cellularOutbound }.distinct().singleOrNull() ?: OutboundRef(),
        fallbackOnProxyFailure = rules.map { it.fallbackOnProxyFailure }.distinct().singleOrNull() ?: false,
    )
    val shared = SharedRule(active.singleOrNull() ?: common, false)
    return shared.copy(rule = shared.forMember(common))
}

internal fun AppRoutingRule.migrateCandidates(groups: Map<List<String>, String>): AppRoutingRule {
    fun migrate(ref: OutboundRef): OutboundRef {
        if (ref.type != OutboundType.PROXY) return ref
        val group = groups[ref.nodeIds] ?: return ref
        return ref.copy(nodeIds = listOf(group))
    }
    return copy(wifiOutbound = migrate(wifiOutbound), cellularOutbound = migrate(cellularOutbound))
}
