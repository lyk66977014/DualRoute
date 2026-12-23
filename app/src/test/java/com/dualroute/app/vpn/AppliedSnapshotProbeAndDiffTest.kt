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
}
