package com.dualroute.app.vpn

import com.dualroute.app.model.AppNetworkPolicy
import com.dualroute.app.model.AppRoutingRule
import com.dualroute.app.model.OutboundRef
import com.dualroute.app.model.OutboundType
import com.dualroute.app.model.PROXY_GROUP_REF_PREFIX
import com.dualroute.app.model.ProxyGroupConfig
import com.dualroute.app.model.ProxyGroupMode
import com.dualroute.app.model.ProxyNodeConfig
import com.dualroute.app.model.ProxyProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppliedSnapshotProbeAndDiffTest {
    @Test fun widgetKeepsBindingsAndSkipsRestrictedLiteral() {
        val nodes = listOf(node("six").copy(host = "2001:db8::1"), node("four").copy(host = "192.0.2.1"))
        val rules = listOf(AppRoutingRule(policy = AppNetworkPolicy.WIFI_ONLY,
            wifiOutbound = OutboundRef(OutboundType.PROXY, listOf("six", "four"))))
        val rows = boundNodeLabels(nodes, rules, false)
        assertEquals(listOf(true, false), rows.map { it.requiresV6 })
        assertEquals("four", rows.first { !it.requiresV6 }.nodeId)
        assertFalse(boundNodeLabels(nodes, rules, true).first().requiresV6)
    }


    @Test fun statusRowsMatchEachNetworkAndNodeWithoutDuplicates() {
        val wifi = OutboundRef(OutboundType.PROXY, listOf("uk", "jp", "missing"))
        val cell = OutboundRef(OutboundType.PROXY, listOf("uk"))
        val rule = AppRoutingRule(policy = AppNetworkPolicy.WIFI_FIRST, wifiOutbound = wifi, cellularOutbound = cell)
        val rows = boundNodeLabels(listOf(node("uk"), node("jp")), listOf(rule, rule))
        assertEquals(listOf("WIFI:node:uk", "WIFI:node:jp", "CELLULAR:node:uk"), rows.map { it.healthKey })
        assertEquals(2, rows.distinctBy { it.nodeId }.size)
        assertEquals(listOf(true, true, false), rows.map { it.wifi })
        assertTrue(boundNodeLabels(emptyList(), listOf(rule)).isEmpty())
    }


    @Test fun proxyIpv6ChangeOnlyInvalidatesActiveProxyBindings() {
        val wifi = AppRoutingRule(
            policy = AppNetworkPolicy.WIFI_ONLY,
            wifiOutbound = OutboundRef(OutboundType.PROXY, listOf("n1")),
        )
        val rules = mapOf(
            "active" to wifi,
            "hidden" to wifi.copy(policy = AppNetworkPolicy.CELLULAR_ONLY),
            "direct" to AppRoutingRule(policy = AppNetworkPolicy.WIFI_FIRST),
        )
        val old = AppliedRuntimeSnapshot(rules = rules, nodes = listOf(node("n1")),
            managedPackages = rules.keys, proxyFeatureEnabled = true)
        assertFalse(old.proxyIpv6Enabled)
        assertEquals(setOf("active"), AppliedSnapshotHelper.computeAffectedPackagesForReset(
            old, old.copy(proxyIpv6Enabled = true)))
    }


    private fun node(id: String, host: String = "$id.example.com", port: Int = 443, pass: String = "p1") =
        ProxyNodeConfig(
            id = id,
            name = id,
            protocol = ProxyProtocol.SOCKS5,
            host = host,
            port = port,
            password = pass,
        )

    @Test
    fun onlyLiveBindingsCreateDemandAndDeduplicateCandidates() {
        val nodes = (1..500).map { node("n$it") }
        val stored = AppRoutingRule(policy = AppNetworkPolicy.CELLULAR_ONLY,
            wifiOutbound = OutboundRef(OutboundType.PROXY, listOf("n4", "n7")))
        assertFalse(stored.requiresProxy())
        assertTrue(runtimeNodes(nodes, listOf(stored)).isEmpty())
        val preferred = stored.copy(policy = AppNetworkPolicy.CELLULAR_FIRST)
        assertTrue(preferred.requiresProxy())
        assertEquals(listOf("n4", "n7"), runtimeNodes(nodes, listOf(preferred, preferred)).map { it.id })
        val missing = preferred.copy(wifiOutbound = OutboundRef(OutboundType.PROXY, emptyList()))
        assertTrue(missing.requiresProxy())
        assertTrue(runtimeNodes(nodes, listOf(missing)).isEmpty())
    }

    @Test
    fun automaticProbesOnlyUseLiveUrlTestGroupsOnBoundNetworks() {
        val group = ProxyGroupConfig(id = "g", name = "test", mode = ProxyGroupMode.URL_TEST, intervalSec = 60)
        val rule = AppRoutingRule(policy = AppNetworkPolicy.CELLULAR_FIRST,
            wifiOutbound = OutboundRef(OutboundType.PROXY, listOf(group.refId)))
        val snapshot = AppliedRuntimeSnapshot(rules = mapOf("pkg" to rule), managedPackages = setOf("pkg"),
            groups = listOf(group, group.copy(id = "unused")), proxyFeatureEnabled = true)
        assertEquals(listOf(GroupProbe(group, true, false)), snapshot.automaticGroups())
        assertTrue(snapshot.copy(managedPackages = emptySet()).automaticGroups().isEmpty())
        // A historical per-group manual interval no longer overrides global settings.
        assertEquals(1, snapshot.copy(groups = listOf(group.copy(intervalSec = 0))).automaticGroups().size)
        assertTrue(snapshot.copy(probeMinutes = 0).automaticGroups().isEmpty())
        assertTrue(snapshot.copy(groups = listOf(group.copy(mode = ProxyGroupMode.MANUAL))).automaticGroups().isEmpty())
        assertTrue(snapshot.copy(rules = mapOf("pkg" to rule.copy(policy = AppNetworkPolicy.CELLULAR_ONLY))).automaticGroups().isEmpty())
    }

    @Test
    fun oldDisabledBindingsRequireConfirmation() {
        val store = com.dualroute.app.data.PolicyStore
        val rule = AppRoutingRule(wifiOutbound = OutboundRef(OutboundType.PROXY, listOf("n1")))
        assertTrue(store.needsProxyMigration(null, listOf(rule)))
        assertTrue(store.needsProxyMigration(false, listOf(rule)))
        assertFalse(store.needsProxyMigration(true, listOf(rule)))
        assertFalse(store.needsProxyMigration(false, listOf(AppRoutingRule())))
    }

    @Test
    fun editingAnInactiveSlotOrFallbackDoesNotResetLiveConnections() {
        val pkg = "com.demo.app"
        val strict = AppRoutingRule(policy = AppNetworkPolicy.CELLULAR_ONLY)
        val applied = AppliedRuntimeSnapshot(rules = mapOf(pkg to strict), proxyFeatureEnabled = true)
        val savedWifi = OutboundRef(OutboundType.PROXY, listOf("n1"))
        val updated = applied.copy(
            rules = mapOf(pkg to strict.copy(wifiOutbound = savedWifi, fallbackOnProxyFailure = false)),
            nodes = listOf(node("n1")),
        )
        assertTrue(AppliedSnapshotHelper.computeAffectedPackagesForReset(applied, updated).isEmpty())
        val preferred = updated.copy(rules = mapOf(pkg to updated.rules.getValue(pkg).copy(policy = AppNetworkPolicy.WIFI_FIRST)))
        assertEquals(setOf(pkg), AppliedSnapshotHelper.computeAffectedPackagesForReset(updated, preferred))
    }

    @Test
    fun probeCandidateResolution_readsOnlyAppliedSnapshot_ignoresUnappliedPendingEdits() {
        val n1 = node("n1")
        val n2 = node("n2")
        val appliedGroup = ProxyGroupConfig(
            id = "g1",
            name = "HK",
            mode = ProxyGroupMode.MANUAL,
            useManualNodes = true,
            nodeIds = listOf("n1"),
        )
        val appliedSnap = AppliedRuntimeSnapshot(
            rules = mapOf(
                "com.demo.tg" to AppRoutingRule(
                    policy = AppNetworkPolicy.WIFI_FIRST,
                    wifiOutbound = OutboundRef(OutboundType.PROXY, listOf("${PROXY_GROUP_REF_PREFIX}g1")),
                )
            ),
            managedPackages = setOf("com.demo.tg"),
            nodes = listOf(n1),
            groups = listOf(appliedGroup),
            proxyFeatureEnabled = true,
        )

        // Even if the user edited g1 in storage to add n2 or added a brand-new group g2,
        // runtime probe strictly uses `appliedSnap` until Restart/Apply is clicked.
        assertEquals(listOf("n1"), AppliedSnapshotHelper.resolveAppliedGroupProbeCandidates(appliedSnap, "g1", emptyMap()))
        assertTrue(AppliedSnapshotHelper.resolveAppliedGroupProbeCandidates(appliedSnap, "g2", emptyMap()).isEmpty())
        assertFalse(AppliedSnapshotHelper.resolveAppliedGroupProbeCandidates(appliedSnap, "g1", emptyMap()).contains(n2.id))
    }

    @Test
    fun groupOrderOrMemberChange_resetsOnlyAffectedPackageConnectionsOnRestart() {
        val n1 = node("n1")
        val n2 = node("n2")
        val ruleGrouped = AppRoutingRule(
            policy = AppNetworkPolicy.WIFI_FIRST,
            wifiOutbound = OutboundRef(OutboundType.PROXY, listOf("${PROXY_GROUP_REF_PREFIX}g1")),
        )
        val ruleDirect = AppRoutingRule(
            policy = AppNetworkPolicy.CELLULAR_ONLY,
            cellularOutbound = OutboundRef(OutboundType.DIRECT),
        )

        val oldSnap = AppliedRuntimeSnapshot(
            rules = mapOf("com.demo.tg" to ruleGrouped, "com.demo.bank" to ruleDirect),
            managedPackages = setOf("com.demo.tg", "com.demo.bank"),
            nodes = listOf(n1, n2),
            groups = listOf(
                ProxyGroupConfig(
                    id = "g1",
                    name = "Failover",
                    mode = ProxyGroupMode.MANUAL,
                    useManualNodes = true,
                    nodeIds = listOf("n1", "n2"),
                )
            ),
            proxyFeatureEnabled = true,
        )

        // Only reorder group members [n1, n2] -> [n2, n1] (AppRoutingRule itself is identical: "group:g1"!)
        val reorderedSnap = oldSnap.copy(
            groups = listOf(
                ProxyGroupConfig(
                    id = "g1",
                    name = "Failover",
                    mode = ProxyGroupMode.MANUAL,
                    useManualNodes = true,
                    nodeIds = listOf("n2", "n1"),
                )
            ),
        )

        val affectedReorder = AppliedSnapshotHelper.computeAffectedPackagesForReset(oldSnap, reorderedSnap)
        assertEquals(setOf("com.demo.tg"), affectedReorder)

        // Edit node credentials/host on n1 without changing rule or group membership
        val editedNodeSnap = oldSnap.copy(
            nodes = listOf(node("n1", host = "new-host.example.com", pass = "new-secret"), n2),
        )
        val affectedNodeEdit = AppliedSnapshotHelper.computeAffectedPackagesForReset(oldSnap, editedNodeSnap)
        assertEquals(setOf("com.demo.tg"), affectedNodeEdit)

        // Unchanged restart affects zero packages
        val affectedNone = AppliedSnapshotHelper.computeAffectedPackagesForReset(oldSnap, oldSnap)
        assertTrue(affectedNone.isEmpty())
    }

    @Test fun groupClockIgnoresOtherGroupsAndIdleNetworks() {
        val g = ProxyGroupConfig(id = "g", name = "test", mode = ProxyGroupMode.URL_TEST, intervalSec = 60)
        val task = GroupProbe(g, true, true)
        val clock = GroupProbeClock(600_000L)
        val counts = mutableMapOf("WIFI:group:other" to 9L)
        assertEquals(null, clock.take(task, counts, 0))
        counts["WIFI:group:g"] = 1
        assertEquals(GroupProbe(g,true,false), clock.take(task, counts, 1))
        counts["WIFI:group:g"] = 2
        counts["CELLULAR:group:g"] = 1
        assertEquals(GroupProbe(g,false,true), clock.take(task, counts, 2))
        assertEquals(null, clock.take(task, counts, 600_002))
        counts["WIFI:group:g"] = 3
        assertEquals(GroupProbe(g,true,false), clock.take(task, counts, 600_003))
    }
}
