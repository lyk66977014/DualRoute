package com.dualroute.app.core

import com.dualroute.app.model.AppRoutingRule
import com.dualroute.app.model.EngineStatsUi
import com.dualroute.app.model.ProxyHealthUi
import com.dualroute.app.model.ProxyNodeConfig
import com.dualroute.app.model.RouteEventUi
import com.dualroute.app.model.UidTrafficStatsUi
import org.json.JSONArray
import org.json.JSONObject

interface NativeCallback {
    fun protectFd(fd: Int): Boolean
    fun resolveOwnerUid(proto: Int, srcIp: String, srcPort: Int, dstIp: String, dstPort: Int): Int
}

object NativeEngine {

    init {
        System.loadLibrary("dualroute")
    }

    external fun nativeStart(tunFd: Int, mtu: Int, callback: NativeCallback): Int
    external fun nativeStop()
    external fun nativeUpdateNetworks(
        wifiHandle: Long,
        wifiV4: Boolean,
        wifiV6: Boolean,
        wifiDnsJson: String,
        cellHandle: Long,
        cellV4: Boolean,
        cellV6: Boolean,
        cellDnsJson: String,
        otherHandle: Long,
        otherV4: Boolean,
        otherV6: Boolean,
    )

    external fun nativeUpdatePolicies(policiesJson: String)
    external fun nativeResetConnectionsForNetwork(oldHandle: Long)
    external fun nativeResetConnectionsForUid(uid: Int)
    external fun nativeResetFallbackForKind(kind: String)
    external fun nativeAttachCallback(callback: NativeCallback)
    external fun nativeProbeCatalog(requestJson: String)
    external fun nativeGetStatsJson(): String
    external fun nativeDiagnostic(cmd: Int): String

    fun encodeDnsList(dns: List<String>, explicit: Boolean): String = JSONObject().put("servers", JSONArray(dns)).put("explicit", explicit).toString()

    fun encodePoliciesEnvelope(
        lanBypass: Boolean,
        resetFallbackOnRecovery: Boolean,
        proxyFeatureEnabled: Boolean,
        proxyDns: List<String>,
        proxyNodes: List<ProxyNodeConfig>,
        uidRules: Map<Int, AppRoutingRule>,
        probeUrl: String = "",
        fallbackWaitSec: Int = 300,
        probeEpoch: Long = 0L,
        manual: Boolean = false,
        probeWifi: Boolean = false,
        probeCellular: Boolean = false,
        proxyIpv6Enabled: Boolean = false,
    ): String {
        val rulesObj = JSONObject()
        for ((uid, rule) in uidRules) {
            val rObj = JSONObject()
            rObj.put("policy", rule.policy.code)
            rObj.put(
                "wifiOutbound",
                JSONObject()
                    .put("type", rule.wifiOutbound.type.name)
                    .put("nodeIds", JSONArray(rule.wifiOutbound.nodeIds))
                    .put("binding", rule.wifiOutbound.binding)
                    .put("autoGroup", rule.wifiOutbound.autoGroup)
            )
            rObj.put(
                "cellularOutbound",
                JSONObject()
                    .put("type", rule.cellularOutbound.type.name)
                    .put("nodeIds", JSONArray(rule.cellularOutbound.nodeIds))
                    .put("binding", rule.cellularOutbound.binding)
                    .put("autoGroup", rule.cellularOutbound.autoGroup)
            )
            rObj.put("fallbackOnProxyFailure", rule.fallbackOnProxyFailure)
            rulesObj.put(uid.toString(), rObj)
        }
        val nodesArr = JSONArray()
        if (proxyFeatureEnabled) {
            for (n in proxyNodes) {
                nodesArr.put(
                    JSONObject()
                        .put("id", n.id)
                        .put("name", n.name)
                        .put("protocol", n.protocol.key)
                        .put("host", n.host)
                        .put("port", n.port)
                        .put("username", n.username)
                        .put("password", n.password)
                        .put("udpEnabled", n.udpEnabled)
                        .put("uuid", n.uuid)
                        .put("flow", n.flow)
                        .put("encryption", n.encryption)
                        .put("network", n.network)
                        .put("security", n.security)
                        .put("sni", n.sni)
                        .put("fingerprint", n.fingerprint)
                        .put("publicKey", n.publicKey)
                        .put("shortId", n.shortId)
                        .put("spiderX", n.spiderX)
                        .put("alpn", n.alpn)
                        .put("allowInsecure", n.allowInsecure)
                        .put("pinSha256", n.pinSha256)
                        .put("transportHost", n.transportHost)
                        .put("transportPath", n.transportPath)
                        .put("transportMode", n.transportMode)
                        .put("hy2Obfs", n.hy2Obfs)
                        .put("hy2ObfsPassword", n.hy2ObfsPassword)
                        .put("hy2Ports", n.hy2Ports)
                        .put("hy2UpMbps", n.hy2UpMbps)
                        .put("hy2DownMbps", n.hy2DownMbps)
                )
            }
        }
        return JSONObject()
            .put("lanBypass", lanBypass)
            .put("resetFallbackOnRecovery", resetFallbackOnRecovery)
            .put("proxyFeatureEnabled", proxyFeatureEnabled)
            .put("proxyIPv4Only", !proxyIpv6Enabled)
            .put("explicitProxyDns", true)
            .put("proxyDns", JSONArray(proxyDns))
            .put("probeUrl", probeUrl)
            .put("fallbackWaitSec", fallbackWaitSec)
            .put("probeEpoch", probeEpoch)
            .put("manual", manual)
            .put("wifi", probeWifi)
            .put("cellular", probeCellular)
            .put("proxyNodes", nodesArr)
            .put("rules", rulesObj)
            .toString().forNativeJson()
    }

    fun getStats(): EngineStatsUi {
        val raw = runCatching { nativeGetStatsJson() }.getOrDefault("{}")
        return runCatching {
            val obj = JSONObject(raw)
            val arr = obj.optJSONArray("recentEvents") ?: JSONArray()
            val events = ArrayList<RouteEventUi>(arr.length())
            for (i in 0 until arr.length()) {
                val e = arr.getJSONObject(i)
                events.add(
                    RouteEventUi(
                        time = e.optLong("time"),
                        proto = e.optString("proto"),
                        uid = e.optInt("uid"),
                        policy = e.optInt("policy"),
                        target = e.optString("target"),
                        result = e.optString("result"),
                        reason = e.optString("reason"),
                    )
                )
            }
            val groupActivity = mutableMapOf<String, Long>()
            obj.optJSONObject("groupActivity")?.let { counts ->
                counts.keys().forEach { key -> groupActivity[key] = counts.optLong(key) }
            }
            val uidStatsMap = HashMap<Int, UidTrafficStatsUi>()
            val uObj = obj.optJSONObject("uidStats")
            if (uObj != null) {
                val keys = uObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val uid = k.toIntOrNull() ?: continue
                    val st = uObj.optJSONObject(k) ?: continue
                    uidStatsMap[uid] = UidTrafficStatsUi(
                        wifiBytes = st.optLong("wifiBytes"),
                        cellularBytes = st.optLong("cellularBytes"),
                        blockedFlows = st.optLong("blockedFlows"),
                        lastExit = st.optString("lastExit"),
                        lastBlockReason = st.optString("lastBlockReason"),
                        lastBlockProto = st.optString("lastBlockProto"),
                        lastBlockIsV6 = st.optBoolean("lastBlockIsV6"),
                        lastBlockPort = st.optInt("lastBlockPort"),
                        lastBlockAt = st.optLong("lastBlockAt"),
                        lastExitAt = st.optLong("lastExitAt"),
                    )
                }
            }
            fun readHealth(field: String): Map<String, ProxyHealthUi> {
                val nodeHealthMap = HashMap<String, ProxyHealthUi>()
                val hObj = obj.optJSONObject(field)
                if (hObj != null) {
                    val keys = hObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val h = hObj.optJSONObject(k) ?: continue
                        nodeHealthMap[k] = ProxyHealthUi(
                            pathKey = h.optString("pathKey", k),
                            kind = h.optString("kind"),
                            nodeId = h.optString("nodeId"),
                            status = h.optString("status"),
                            latencyMs = h.optLong("latencyMs"),
                            lastError = h.optString("lastError"),
                            probeSource = h.optString("probeSource"),
                            latencyAt = h.optLong("latencyAt"),
                            exitState = h.optString("exitState"),
                            exitAt = h.optLong("exitAt"),
                            lastCheckedAt = h.optLong("lastCheckedAt"),
                            exitIpv4 = h.optString("exitIpv4"),
                            exitIpv6 = h.optString("exitIpv6"),
                            exitLoc = h.optString("exitLoc"),
                            hasV4 = h.optBoolean("hasV4", false),
                            hasV6 = h.optBoolean("hasV6", false),
                            exitChecked = h.optBoolean("exitChecked", false),
                        )
                    }
                }
                return nodeHealthMap
            }
            EngineStatsUi(
                running = obj.optBoolean("running"),
                activeTcp = obj.optLong("activeTcp"),
                activeUdp = obj.optLong("activeUdp"),
                wifiBytes = obj.optLong("wifiBytes"),
                cellularBytes = obj.optLong("cellularBytes"),
                blockedFlows = obj.optLong("blockedFlows"),
                uidUnresolved = obj.optLong("uidUnresolved"),
                dnsWifiCount = obj.optLong("dnsWifiCount"),
                dnsCellCount = obj.optLong("dnsCellCount"),
                uidStats = uidStatsMap,
                groupActivity = groupActivity,
                nodeHealth = readHealth("nodeHealth"),
                proxyExits = readHealth("proxyExits"),
                manualResults = readHealth("manualResults"),
                recentEvents = events.reversed(),
            )
        }.getOrDefault(EngineStatsUi())
    }
}

// JNI uses Modified UTF-8. JSON escapes preserve UTF-16 pairs without changing the JNI ABI.
internal fun String.forNativeJson(): String {
    if (none { it.isSurrogate() }) return this
    return buildString {
        for (c in this@forNativeJson) {
            if (c.isSurrogate()) append("\\u").append(c.code.toString(16)) else append(c)
        }
    }
}
