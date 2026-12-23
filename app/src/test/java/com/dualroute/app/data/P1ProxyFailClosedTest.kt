package com.dualroute.app.data

import com.dualroute.app.model.AppNetworkPolicy
import com.dualroute.app.model.AppRoutingRule
import com.dualroute.app.model.OutboundRef
import com.dualroute.app.model.OutboundType
import com.dualroute.app.model.PROXY_GROUP_REF_PREFIX
import com.dualroute.app.model.ProxyGroupConfig
import com.dualroute.app.model.ProxyGroupMode
import com.dualroute.app.model.ProxyNodeConfig
import com.dualroute.app.model.ProxyProtocol
import com.dualroute.app.model.expandOutboundRef
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class P1ProxyFailClosedTest {

    @Test
    fun deleteLastNode_preservesExplicitProxyOnWifiAndCellular() {
        val wifiProxy = OutboundRef(type = OutboundType.PROXY, nodeIds = listOf("n1"))
        val cellProxy = OutboundRef(type = OutboundType.PROXY, nodeIds = listOf("n1"))

        val strippedWifi = PolicyStore.stripNode(wifiProxy, "n1")
        val strippedCell = PolicyStore.stripNode(cellProxy, "n1")

        assertEquals(OutboundType.PROXY, strippedWifi.type)
        assertTrue(strippedWifi.nodeIds.isEmpty())
        assertEquals(OutboundType.PROXY, strippedCell.type)
        assertTrue(strippedCell.nodeIds.isEmpty())

        val rule = AppRoutingRule(
            policy = AppNetworkPolicy.WIFI_ONLY,
            wifiOutbound = strippedWifi,
            cellularOutbound = strippedCell,
        )
        assertTrue(rule.hasProxyOutbound)
    }

    @Test
    fun subscriptionRefreshLeavesEmptyGroup_expandPreservesProxy() {
        val grp = ProxyGroupConfig(
            id = "grp_hk",
            name = "HK Auto",
            mode = ProxyGroupMode.URL_TEST,
            subscriptionIds = listOf("sub1"),
            aliasRegex = "HK|香港",
        )
        // Subscription refreshed and now has only US nodes -> HK group matches 0 nodes
        val remainingNodes = listOf(
            ProxyNodeConfig(
                id = "us1",
                name = "US Node",
                protocol = ProxyProtocol.SOCKS5,
                host = "us.example.com",
                port = 1080,
                subscriptionId = "sub1",
            )
        )
        val ref = OutboundRef(type = OutboundType.PROXY, nodeIds = listOf("${PROXY_GROUP_REF_PREFIX}grp_hk"))
        val expanded = expandOutboundRef(ref = ref, nodes = remainingNodes, groups = listOf(grp))

        assertEquals(OutboundType.PROXY, expanded.type)
        assertTrue(expanded.nodeIds.isEmpty())
    }

    @Test
    fun restoredRuleBeforeNodesImported_decodeAndExpandPreserveProxy() {
        val jsonEmptyIds = JSONObject()
            .put("type", "PROXY")
            .put("nodeIds", JSONArray())
        val decodedEmpty = PolicyStore.decodeOutbound(jsonEmptyIds)
        assertEquals(OutboundType.PROXY, decodedEmpty.type)
        assertTrue(decodedEmpty.nodeIds.isEmpty())

        val jsonRestoredRef = JSONObject()
            .put("type", "PROXY")
            .put("nodeIds", JSONArray(listOf("missing_node_id")))
        val decodedRestored = PolicyStore.decodeOutbound(jsonRestoredRef)
        assertEquals(OutboundType.PROXY, decodedRestored.type)
        assertEquals(listOf("missing_node_id"), decodedRestored.nodeIds)

        val expanded = expandOutboundRef(ref = decodedRestored, nodes = emptyList(), groups = emptyList())
        assertEquals(OutboundType.PROXY, expanded.type)
        assertTrue(expanded.nodeIds.isEmpty())

        // Explicit DIRECT still decodes and expands as DIRECT
        val directJson = JSONObject().put("type", "DIRECT").put("nodeIds", JSONArray())
        val decodedDirect = PolicyStore.decodeOutbound(directJson)
        assertEquals(OutboundType.DIRECT, decodedDirect.type)
        assertEquals(OutboundType.DIRECT, expandOutboundRef(decodedDirect, emptyList(), emptyList()).type)
    }
}
