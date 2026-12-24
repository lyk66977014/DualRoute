package com.dualroute.app.ui

import com.dualroute.app.data.AppSettings
import com.dualroute.app.data.PolicyStore
import com.dualroute.app.model.AppNetworkPolicy
import com.dualroute.app.model.AppRoutingRule
import com.dualroute.app.model.OutboundRef
import com.dualroute.app.model.OutboundType
import com.dualroute.app.model.RoutingPolicyPatch
import com.dualroute.app.model.RoutingPolicyTemplate
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchPolicyTest {
    private val proxy = OutboundRef(OutboundType.PROXY, listOf("node-1", "node-2", "group:fast"))
    private val rule = AppRoutingRule(
        policy = AppNetworkPolicy.CELLULAR_FIRST,
        wifiOutbound = proxy,
        fallbackOnProxyFailure = false,
    )

    @Test
    fun partialOverlayChangesOnlySpecifiedFields() {
        val patch = RoutingPolicyPatch(cellularOutbound = proxy)
        val other = AppRoutingRule(policy = AppNetworkPolicy.WIFI_ONLY)
        assertEquals(rule.copy(cellularOutbound = proxy), patch.applyTo(rule))
        assertEquals(other.copy(cellularOutbound = proxy), patch.applyTo(other))
        assertNull(patch.asCompleteRule())
        assertEquals(rule, RoutingPolicyPatch.fromRule(rule).asCompleteRule())
    }

    @Test
    fun mixedSelectionCannotBecomeACompleteRuleWithoutExplicitValues() {
        val other = rule.copy(wifiOutbound = OutboundRef(), fallbackOnProxyFailure = true)
        val common = listOf(rule, other).commonRuleValues()
        assertEquals(rule.policy, common.policy)
        assertNull(common.wifiOutbound)
        assertNull(common.fallbackOnProxyFailure)
        assertNull(common.asCompleteRule())
        assertEquals(rule, common.applyTo(rule))
        assertEquals(other, common.applyTo(other))
    }

    @Test
    fun templateWithDeletedReferenceStaysExplicitlyProxy() {
        val snapshot = RoutingPolicyPatch.fromRule(rule)
        assertFalse(snapshot.hasUnavailableReference(proxy.nodeIds.toSet()))
        assertTrue(snapshot.hasUnavailableReference(setOf("node-1", "node-2")))
        assertEquals(proxy, snapshot.applyTo(AppRoutingRule()).wifiOutbound)
        assertTrue(snapshot.copy(wifiOutbound = OutboundRef(OutboundType.PROXY)).hasUnavailableReference(emptySet()))
    }

    @Test
    fun systemDefaultRoundTripsWithPausedBindingsAndNoManagedPolicy() {
        val paused = RoutingPolicyPatch(policy = AppNetworkPolicy.SYSTEM_DEFAULT).applyTo(rule)
        val restored = PolicyStore.decodeRules(PolicyStore.encodeRules(mapOf("sample.app" to paused)))
        assertEquals(paused, restored.getValue("sample.app"))
        assertTrue(AppSettings(rules = restored).policies.isEmpty())
        assertEquals(rule, RoutingPolicyPatch(policy = rule.policy).applyTo(restored.getValue("sample.app")))
    }

    @Test
    fun oldRulesAndEmptyProxyRemainCompatible() {
        val restored = PolicyStore.decodeRules(
            """{"legacy":1,"empty":{"policy":2,"cellularOutbound":{"type":"PROXY","nodeIds":[]}}}""",
        )
        assertEquals(AppRoutingRule(policy = AppNetworkPolicy.WIFI_ONLY), restored["legacy"])
        assertEquals(OutboundRef(OutboundType.PROXY), restored.getValue("empty").cellularOutbound)
        assertEquals(restored, PolicyStore.decodeRules(PolicyStore.encodeRules(restored)))
    }

    @Test
    fun templateRoundTripPreservesCandidateOrderAndFalseFallback() {
        val templates = listOf(RoutingPolicyTemplate("test-id", "原策略", rule))
        val json = PolicyStore.encodeTemplates(templates).toString()
        assertEquals(templates, PolicyStore.decodeTemplates(JSONArray(json)))
        assertFalse(json.contains("password"))
        assertFalse(json.contains("url"))
    }

    @Test
    fun summaryKeepsProxyOnItsOwnPhysicalSlot() {
        val names = mapOf("node-1" to "香港01 Hyper", "node-2" to "日本 S4", "group:fast" to "自动优选")
        assertEquals(
            AppPolicySummary("数据", "Wi-Fi · 香港01 Hyper (+2)"),
            summarizeAppPolicy(rule, true, names),
        )
        assertEquals(AppPolicySummary("数据", "Wi-Fi"), summarizeAppPolicy(rule, false, names))
        val grouped = rule.copy(
            policy = AppNetworkPolicy.WIFI_ONLY,
            wifiOutbound = OutboundRef(OutboundType.PROXY, listOf("group:fast")),
        )
        assertEquals(AppPolicySummary("Wi-Fi · 自动优选"), summarizeAppPolicy(grouped, true, names))
        assertEquals(AppPolicySummary("Wi-Fi · 代理不可用"), summarizeAppPolicy(grouped, true, emptyMap()))
    }

    @Test
    fun categoriesCountBothVariantsAndOtherPoliciesHaveNoSecondaryFilter() {
        for (category in listOf(AppCategory.DATA, AppCategory.WIFI)) {
            assertEquals(2, category.options().size)
            assertTrue(category.options().all { it.category() == category })
        }
        for (category in listOf(AppCategory.ALL, AppCategory.SYSTEM, AppCategory.FIREWALL)) {
            assertTrue(category.options().isEmpty())
        }
        assertFalse(summarizeAppPolicy(AppRoutingRule(), true, emptyMap()).showNetworkRole)
        assertFalse(summarizeAppPolicy(AppRoutingRule(AppNetworkPolicy.BLOCK_ALL), true, emptyMap()).showNetworkRole)
    }
}
