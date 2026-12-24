package com.dualroute.app.ui

import com.dualroute.app.data.AppSettings
import com.dualroute.app.data.PolicyStore
import com.dualroute.app.model.AppNetworkPolicy
import com.dualroute.app.model.AppRoutingRule
import com.dualroute.app.model.OutboundRef
import com.dualroute.app.model.OutboundType
import com.dualroute.app.model.RoutingPolicyPatch
import com.dualroute.app.model.RoutingPolicyTemplate
import com.dualroute.app.model.usesCellularOutbound
import com.dualroute.app.model.usesWifiOutbound
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchPolicyTest {
    @Test fun batchMatchesTemplateForEveryPolicyAndPreservesDormantSettings() {
        val proxy = OutboundRef(OutboundType.PROXY, listOf("test"))
        for (policy in AppNetworkPolicy.entries) {
            for (wifi in listOf(proxy, OutboundRef())) for (cell in listOf(proxy, OutboundRef())) {
                val rule = AppRoutingRule(policy, wifi, cell, false)
                val patch = RoutingPolicyPatch.fromRule(rule).visibleBatchPatch()
                assertEquals(RoutingPolicyTemplate("id", "example", rule).applicationPatch(), patch)
                val old = AppRoutingRule(AppNetworkPolicy.WIFI_FIRST, proxy, proxy, true)
                val result = checkNotNull(patch).applyTo(old)
                if (!policy.usesWifiOutbound) assertEquals(proxy, result.wifiOutbound)
                if (!policy.usesCellularOutbound) assertEquals(proxy, result.cellularOutbound)
                if (!rule.hasPreferredProxyBinding) assertTrue(result.fallbackOnProxyFailure)
            }
        }
    }

    @Test fun mixedBatchRequiresExplicitVisibleChoices() {
        val a = AppRoutingRule(AppNetworkPolicy.WIFI_FIRST, OutboundRef(OutboundType.PROXY, listOf("test")))
        val mixed = listOf(a, a.copy(wifiOutbound = OutboundRef(), fallbackOnProxyFailure = false)).commonRuleValues()
        assertNull(mixed.visibleBatchPatch())
        assertNull(mixed.copy(wifiOutbound = a.wifiOutbound).visibleBatchPatch())
        assertEquals(OutboundRef(), mixed.copy(wifiOutbound = OutboundRef()).visibleBatchPatch()?.wifiOutbound)
        assertNull(mixed.copy(policy = AppNetworkPolicy.SYSTEM_DEFAULT).visibleBatchPatch()!!.wifiOutbound)
        assertNull(mixed.copy(policy = null).visibleBatchPatch())
    }

    @Test fun customProbeMinutesNeverTruncateOrStripInvalidInput() {
        for (minutes in listOf(1, 3, 5, 10, 17, 1440)) {
            assertEquals(minutes, parseProbeMinutes(minutes.toString()))
        }
        for (invalid in listOf("", "0", "-5", "1.5", "10分", "1441", "10000", "999999999999")) {
            assertNull(parseProbeMinutes(invalid))
        }
    }

    @Test fun fallbackDescriptionUsesConfiguredMinutesAndCorrectNetwork() {
        for (minutes in listOf(3, 5, 10, 17)) {
            for (backup in listOf("Wi-Fi", "移动数据", "备用网络")) {
                val text = fallbackHint(minutes, backup)
                assertTrue(text.contains(" $minutes 分钟"))
                assertTrue(text.contains("尝试使用$backup"))
                assertEquals(backup == "移动数据", text.contains("漫游流量"))
            }
        }
    }

    private val proxy = OutboundRef(OutboundType.PROXY, listOf("node-1", "node-2", "group:fast"))
    private val rule = AppRoutingRule(
        policy = AppNetworkPolicy.CELLULAR_FIRST,
        wifiOutbound = proxy,
        fallbackOnProxyFailure = false,
    )

    @Test
    fun templateOnlyTransfersApplicableFields() {
        val target = AppRoutingRule(cellularOutbound = proxy, fallbackOnProxyFailure = true)
        fun applied(policy: AppNetworkPolicy) = RoutingPolicyTemplate("t", "test", rule.copy(policy = policy))
            .applicationPatch().applyTo(target)
        for (policy in listOf(AppNetworkPolicy.SYSTEM_DEFAULT, AppNetworkPolicy.BLOCK_ALL)) {
            assertEquals(target.copy(policy = policy), applied(policy))
        }
        assertEquals(target.copy(policy = AppNetworkPolicy.CELLULAR_ONLY, cellularOutbound = OutboundRef()), applied(AppNetworkPolicy.CELLULAR_ONLY))
        assertEquals(target.copy(policy = AppNetworkPolicy.WIFI_ONLY, wifiOutbound = proxy), applied(AppNetworkPolicy.WIFI_ONLY))
        assertEquals(rule.copy(fallbackOnProxyFailure = true), applied(AppNetworkPolicy.CELLULAR_FIRST))
        assertEquals(rule.copy(policy = AppNetworkPolicy.WIFI_FIRST), applied(AppNetworkPolicy.WIFI_FIRST))
    }

    @Test
    fun editorOrdersOnlyCommonNetworks() {
        val cell = AppNetworkPolicy.CELLULAR_FIRST
        val wifi = AppNetworkPolicy.WIFI_FIRST
        assertEquals(listOf(EditorNetwork.CELLULAR, EditorNetwork.WIFI), listOf(cell, cell).editorNetworks())
        assertEquals(listOf(EditorNetwork.WIFI, EditorNetwork.CELLULAR), listOf(wifi).editorNetworks())
        assertEquals(listOf(EditorNetwork.WIFI), listOf(cell, AppNetworkPolicy.WIFI_ONLY).editorNetworks())
        assertTrue(listOf(wifi, AppNetworkPolicy.BLOCK_ALL).editorNetworks().isEmpty())
    }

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
    fun changingPolicyHidesButDoesNotDiscardTemplateBindings() {
        val original = rule.copy(policy = AppNetworkPolicy.WIFI_FIRST, fallbackOnProxyFailure = true)
        val strict = RoutingPolicyPatch(policy = AppNetworkPolicy.CELLULAR_ONLY).applyTo(original)
        assertEquals(proxy, strict.wifiOutbound)
        assertTrue(strict.fallbackOnProxyFailure)
        assertEquals(OutboundRef(), strict.effectiveOutboundConfig().wifiOutbound)
        assertFalse(strict.effectiveOutboundConfig().fallbackOnProxyFailure)
        val persisted = PolicyStore.decodeTemplates(PolicyStore.encodeTemplates(
            listOf(RoutingPolicyTemplate("strict", "保留配置", strict)),
        )).single().rule
        assertEquals(original, RoutingPolicyPatch(policy = AppNetworkPolicy.WIFI_FIRST).applyTo(persisted))
    }

    @Test
    fun onlyPreferredConfiguredProxyMakesFallbackApplicable() {
        val expectedSlots = mapOf(
            AppNetworkPolicy.SYSTEM_DEFAULT to (false to false),
            AppNetworkPolicy.WIFI_ONLY to (true to false),
            AppNetworkPolicy.CELLULAR_ONLY to (false to true),
            AppNetworkPolicy.WIFI_FIRST to (true to true),
            AppNetworkPolicy.CELLULAR_FIRST to (true to true),
            AppNetworkPolicy.BLOCK_ALL to (false to false),
        )
        for ((policy, slots) in expectedSlots) {
            assertEquals(slots, policy.usesWifiOutbound to policy.usesCellularOutbound)
            val current = rule.copy(policy = policy, fallbackOnProxyFailure = true)
            assertEquals(policy == AppNetworkPolicy.WIFI_FIRST, current.hasPreferredProxyBinding)
            assertEquals(policy == AppNetworkPolicy.WIFI_FIRST, current.effectiveOutboundConfig().fallbackOnProxyFailure)
        }
        val noCandidates = rule.copy(policy = AppNetworkPolicy.WIFI_FIRST, wifiOutbound = OutboundRef(OutboundType.PROXY))
        assertFalse(noCandidates.hasPreferredProxyBinding)
        assertEquals(OutboundType.PROXY, noCandidates.effectiveOutboundConfig().wifiOutbound.type)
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
