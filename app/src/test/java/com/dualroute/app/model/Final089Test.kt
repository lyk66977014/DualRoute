package com.dualroute.app.model

import com.dualroute.app.vpn.failedPolicySummary
import org.junit.Assert.*
import org.junit.Test

class Final089Test {
    @Test fun scopeCannotBeEnabledBySwitch() {
        for (enabled in listOf(true, false)) {
            assertNotNull(proxyRestriction("[fe80::1%25wlan0]", enabled))
            assertNotNull(proxyRestriction("fe80::1%eth0", enabled))
            assertNull(proxyRestriction("example.org", enabled))
            assertNull(proxyRestriction("192.0.2.1", enabled))
        }
        assertNull(proxyRestriction("[2001:db8::1]", true))
        assertEquals("需要 IPv6", proxyRestriction("[2001:db8::1]", false))
    }

    @Test fun enabledDoesNotMakeScopedAddressUsable() {
        val node = ProxyNodeConfig("n", "scoped", host = "fe80::1%eth0", port = 443)
        val rule = AppRoutingRule(policy = AppNetworkPolicy.WIFI_ONLY,
            wifiOutbound = OutboundRef(OutboundType.PROXY, listOf(node.id)))
        val row = com.dualroute.app.vpn.boundNodeLabels(listOf(node), listOf(rule), true).single()
        assertFalse(row.requiresV6)
        assertEquals("不支持作用域地址", row.restriction)
    }

    @Test fun groupWarningsPreserveMembers() {
        val nodes = listOf("2001:db8::1", "example.org").map { ProxyNodeConfig(it, it, host = it, port = 443) }
        val group = ProxyGroupConfig("g", "test", useManualNodes = true, nodeIds = nodes.map { it.id })
        assertTrue(groupPickerSubtitle(group, nodes, false).contains("已跳过 1"))
        assertTrue(groupPickerSubtitle(group, nodes.take(1), false).contains("全部跳过 1"))
        assertEquals(group.mode.labelZh, groupPickerSubtitle(group, nodes, true))
        assertEquals(2, group.nodeIds.size)
        assertNull(groupAvailability(emptyList(), false))
    }

    @Test fun warningOnlyDetailsRequestedFailures() {
        val rules = mapOf("a" to AppRoutingRule(policy = AppNetworkPolicy.WIFI_ONLY),
            "b" to AppRoutingRule(policy = AppNetworkPolicy.BLOCK_ALL))
        assertEquals(mapOf("b" to AppNetworkPolicy.BLOCK_ALL), failedPolicySummary(rules, setOf("b", "absent")))
        assertTrue(failedPolicySummary(rules, emptySet()).isEmpty())
    }
}
