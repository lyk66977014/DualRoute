package com.dualroute.app.ui

import com.dualroute.app.model.*
import org.junit.Assert.*
import org.junit.Test

class PolicyGroupingTest {
    private val jp = OutboundRef(OutboundType.PROXY, listOf("jp"))
    private val uk = OutboundRef(OutboundType.PROXY, listOf("uk"))
    private val rule = AppRoutingRule(AppNetworkPolicy.WIFI_FIRST, jp)
    private fun app(name: String, r: AppRoutingRule) = InstalledAppItem(
        packageName = name, label = name, uid = 1000, isSystem = false, policy = r.policy, rule = r)

    @Test fun distinctFallbackOnlyInFullMode() {
        val rows = listOf(app("z", rule), app("a", rule.copy(fallbackOnProxyFailure = false)))
        assertEquals(2, groupApps(rows, AppListMode.FULL).size)
        assertEquals(1, groupApps(rows, AppListMode.EXIT).size)
        assertEquals("a", groupApps(rows, AppListMode.NAME).getValue(null).first().label)
        assertTrue(groupHint(rule, 10)!!.contains("10 分钟"))
        assertFalse(groupHint(rule.copy(fallbackOnProxyFailure = false), 10)!!.contains("10"))
    }

    @Test fun hiddenValuesNeverSplitSections() {
        for (p in listOf(AppNetworkPolicy.SYSTEM_DEFAULT, AppNetworkPolicy.BLOCK_ALL, AppNetworkPolicy.CELLULAR_ONLY)) {
            assertEquals(AppRoutingRule(p).listKey(), rule.copy(policy = p).listKey())
        }
        val backup = rule.copy(policy = AppNetworkPolicy.CELLULAR_FIRST)
        assertEquals(backup.listKey(), backup.copy(fallbackOnProxyFailure = false).listKey())
        assertNull(groupHint(backup, 5))
    }

    @Test fun separateNodesGroupsOrderAndBackup() {
        val rules = listOf(rule, rule.copy(wifiOutbound = uk), rule.copy(cellularOutbound = uk),
            rule.copy(wifiOutbound = jp.copy(nodeIds = listOf("group:jp"))),
            rule.copy(policy = AppNetworkPolicy.CELLULAR_FIRST),
            rule.copy(wifiOutbound = jp.copy(nodeIds = listOf("jp", "uk"))),
            rule.copy(wifiOutbound = jp.copy(nodeIds = listOf("uk", "jp"))))
        assertEquals(rules.size, rules.map { it.listKey() }.distinct().size)
    }

    @Test fun selectOnlyMatchedMembers() {
        val start = setOf("hidden","a")
        val result = selectSection(start, setOf("a","b"))
        assertEquals(setOf("a","b","hidden"), result)
        assertEquals(setOf("hidden"), selectSection(result, setOf("a","b")))
    }

    @Test fun pinsDoNotDuplicateTemplatesOrChangeRule() {
        val one = RoutingPolicyTemplate("1","UK",rule)
        val two = RoutingPolicyTemplate("2","JP",rule)
        val all = listOf(one,two)
        assertEquals(listOf(two,one),templateSections(all,setOf("2"),"").values.flatten())
        assertEquals(listOf(one),templateSections(all,setOf("2")," uk ").values.flatten())
        assertEquals(listOf(one,two),all)
    }
}
