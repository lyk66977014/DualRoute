package com.dualroute.app.ui

import com.dualroute.app.model.*
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogUsageTest {
    private val one = ProxyNodeConfig("n", "Demo", host = "127.0.0.1", port = 8080, subscriptionId = "s")
    private val other = one.copy(id = "other", subscriptionId = "other")
    private val manual = ProxyGroupConfig("m", "Manual", mode = ProxyGroupMode.MANUAL, nodeIds = listOf("n"))
    private val auto = ProxyGroupConfig("a", "Auto", subscriptionIds = listOf("s"))
    private fun proxy(id: String) = OutboundRef(OutboundType.PROXY, listOf(id))
    private val paused = AppRoutingRule(wifiOutbound = proxy("n"), cellularOutbound = proxy(manual.refId))
    private val usage = CatalogUsage(listOf(one, other), listOf(manual, auto), mapOf(
        "paused" to paused, "another" to AppRoutingRule(wifiOutbound = proxy("other")),
        "current" to AppRoutingRule(AppNetworkPolicy.WIFI_ONLY, proxy(auto.refId))),
        listOf(RoutingPolicyTemplate("t", "example", paused)))

    @Test fun subscriptionCountsDistinctRulesAndBothGroupKinds() {
        val text = usage.impact(CatalogKind.SUB, "s")
        assertTrue(text.contains("1 个节点") && text.contains("2 个策略组"))
        assertTrue(text.contains("2 个应用、1 个模板"))
    }

    @Test fun nodeIncludesIndirectBindingsAndGroupDoesNotDeleteNodes() {
        assertTrue(usage.impact(CatalogKind.NODE, "n").contains("2 个应用、1 个模板"))
        val group = usage.impact(CatalogKind.GROUP, "m")
        assertTrue(group.contains("节点将保留") && group.contains("1 个应用、1 个模板"))
        assertTrue(usage.impact(CatalogKind.NODE, "other").contains("1 个应用、0 个模板"))
    }
}
