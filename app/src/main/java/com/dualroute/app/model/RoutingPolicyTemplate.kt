package com.dualroute.app.model

data class RoutingPolicyTemplate(val id: String, val name: String, val rule: AppRoutingRule) {
    // Keep the full draft in storage. Only fields shown for this policy travel to another app.
    fun applicationPatch() = RoutingPolicyPatch(
        policy = rule.policy,
        wifiOutbound = rule.wifiOutbound.takeIf { rule.policy.usesWifiOutbound },
        cellularOutbound = rule.cellularOutbound.takeIf { rule.policy.usesCellularOutbound },
        fallbackOnProxyFailure = rule.fallbackOnProxyFailure.takeIf { rule.hasPreferredProxyBinding },
    )
}

/** A null field leaves that part of each existing application rule untouched. */
data class RoutingPolicyPatch(
    val policy: AppNetworkPolicy? = null,
    val wifiOutbound: OutboundRef? = null,
    val cellularOutbound: OutboundRef? = null,
    val fallbackOnProxyFailure: Boolean? = null,
) {
    val isEmpty: Boolean
        get() = policy == null && wifiOutbound == null && cellularOutbound == null && fallbackOnProxyFailure == null

    fun applyTo(rule: AppRoutingRule): AppRoutingRule = AppRoutingRule(
        policy = policy ?: rule.policy,
        wifiOutbound = wifiOutbound ?: rule.wifiOutbound,
        cellularOutbound = cellularOutbound ?: rule.cellularOutbound,
        fallbackOnProxyFailure = fallbackOnProxyFailure ?: rule.fallbackOnProxyFailure,
    )

    fun asCompleteRule(): AppRoutingRule? {
        return AppRoutingRule(
            policy = policy ?: return null,
            wifiOutbound = wifiOutbound ?: return null,
            cellularOutbound = cellularOutbound ?: return null,
            fallbackOnProxyFailure = fallbackOnProxyFailure ?: return null,
        )
    }

    companion object {
        fun fromRule(rule: AppRoutingRule) = RoutingPolicyPatch(
            rule.policy, rule.wifiOutbound, rule.cellularOutbound, rule.fallbackOnProxyFailure,
        )
    }
}
