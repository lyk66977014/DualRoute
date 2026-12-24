package com.dualroute.app.model

internal data class SharedRule(val rule: AppRoutingRule, val conflict: Boolean)

// Android's network owner is a UID. Never resolve two different policies by iteration order.
internal fun sharedRule(rules: Collection<AppRoutingRule>): SharedRule {
    val active = rules.filter { it.policy != AppNetworkPolicy.SYSTEM_DEFAULT }
    val conflict = active.map { it.effectiveOutboundConfig() }.distinct().size > 1
    val base = active.firstOrNull() ?: rules.firstOrNull() ?: AppRoutingRule()
    return SharedRule(if (conflict) base.copy(policy = AppNetworkPolicy.BLOCK_ALL) else base, conflict)
}

internal fun AppRoutingRule.migrateCandidates(groups: Map<List<String>, String>): AppRoutingRule {
    fun migrate(ref: OutboundRef): OutboundRef {
        if (ref.type != OutboundType.PROXY) return ref
        val group = groups[ref.nodeIds] ?: return ref
        return ref.copy(nodeIds = listOf(group))
    }
    return copy(wifiOutbound = migrate(wifiOutbound), cellularOutbound = migrate(cellularOutbound))
}
