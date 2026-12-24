package com.dualroute.app.model

import org.junit.Assert.*
import org.junit.Test

class PolicyUpgradeTest {
    @Test fun sharedConflictBlocksIndependentlyOfPackageOrder() {
        val a = AppRoutingRule(AppNetworkPolicy.WIFI_ONLY)
        val b = AppRoutingRule(AppNetworkPolicy.CELLULAR_ONLY)
        for (rules in listOf(listOf(a,b), listOf(b,a))) {
            val resolved = sharedRule(rules)
            assertTrue(resolved.conflict)
            assertEquals(AppNetworkPolicy.BLOCK_ALL, resolved.rule.policy)
        }
        assertFalse(sharedRule(listOf(a,a)).conflict)
        assertEquals(a, sharedRule(listOf(AppRoutingRule(),a)).rule)
    }

    @Test fun migrationPreservesHiddenSlotAndOrder() {
        val ids = listOf("b","a")
        val original = AppRoutingRule(AppNetworkPolicy.CELLULAR_ONLY,
            wifiOutbound = OutboundRef(OutboundType.PROXY, ids), fallbackOnProxyFailure = false)
        val converted = original.migrateCandidates(mapOf(ids to "group:old"))
        assertEquals(listOf("group:old"), converted.wifiOutbound.nodeIds)
        assertEquals(OutboundType.DIRECT, converted.effectiveOutboundConfig().wifiOutbound.type)
        assertFalse(converted.fallbackOnProxyFailure)
        assertEquals(original, original.migrateCandidates(mapOf(ids.reversed() to "group:bad")))
    }

    @Test fun onlyHttpEndpointsWithoutEmbeddedCredentials() {
        assertTrue(URL_TEST_URL_PRESETS.all { validProbeUrl(it.second) })
        assertFalse(validProbeUrl("file:///invalid"))
        assertFalse(validProbeUrl("https://u:p@example.org/path"))
        assertFalse(validProbeUrl("https://example.org:99999"))
    }
}
