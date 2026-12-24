package com.dualroute.app.vpn

import com.dualroute.app.model.*

internal data class GroupProbe(val group: ProxyGroupConfig, val wifi: Boolean, val cellular: Boolean)

internal fun AppRoutingRule.requiresProxy(): Boolean {
    val active = effectiveOutboundConfig()
    return active.wifiOutbound.type == OutboundType.PROXY || active.cellularOutbound.type == OutboundType.PROXY
}

internal fun AppliedRuntimeSnapshot.automaticGroups() = boundUrlGroups().filter { probeMinutes > 0 }

internal fun AppliedRuntimeSnapshot.boundUrlGroups(): List<GroupProbe> {
    if (!proxyFeatureEnabled) return emptyList()
    val wifi = hashSetOf<String>()
    val cell = hashSetOf<String>()
    for ((pkg, rule) in rules) {
        if (pkg !in managedPackages) continue
        val active = rule.effectiveOutboundConfig()
        if (active.wifiOutbound.type == OutboundType.PROXY) wifi.addAll(active.wifiOutbound.nodeIds)
        if (active.cellularOutbound.type == OutboundType.PROXY) cell.addAll(active.cellularOutbound.nodeIds)
    }
    return groups.filter {
        it.mode == ProxyGroupMode.URL_TEST && (it.refId in wifi || it.refId in cell)
    }.map { GroupProbe(it, it.refId in wifi, it.refId in cell) }
}

internal fun runtimeNodes(nodes: List<ProxyNodeConfig>, rules: Collection<AppRoutingRule>): List<ProxyNodeConfig> {
    val ids = hashSetOf<String>()
    for (rule in rules) {
        val active = rule.effectiveOutboundConfig()
        if (active.wifiOutbound.type == OutboundType.PROXY) ids.addAll(active.wifiOutbound.nodeIds)
        if (active.cellularOutbound.type == OutboundType.PROXY) ids.addAll(active.cellularOutbound.nodeIds)
    }
    return nodes.filter { it.id in ids }
}

// No traffic on this particular group and physical network means no periodic probe.
internal class GroupProbeClock(private val intervalMs: Long) {
    private class Slot(var count: Long = 0, var changed: Long = 0, var due: Long = 0, var pending: Boolean = false)
    private val slots = mutableMapOf<String, Slot>()

    fun take(task: GroupProbe, activity: Map<String, Long>, now: Long): GroupProbe? {
        fun ready(kind: String): Boolean {
            val key = kind + ":" + task.group.refId
            val count = activity[key] ?: return false
            val slot = slots.getOrPut(key) { Slot() }
            if (count != slot.count) {
                slot.count = count
                slot.changed = now
                slot.pending = count > 0
            }
            if (!slot.pending || now < slot.due || now - slot.changed >= 300_000L) return false
            slot.pending = false
            slot.due = now + intervalMs
            return true
        }
        val wifi = task.wifi && ready("WIFI")
        val cell = task.cellular && ready("CELLULAR")
        return if (wifi || cell) GroupProbe(task.group, wifi, cell) else null
    }
}
