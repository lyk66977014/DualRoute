package com.dualroute.app.model

import com.dualroute.app.core.LinkCooldown
import com.dualroute.app.ui.blockLabel
import com.dualroute.app.ui.sessionExitLabel
import org.junit.Assert.*
import org.junit.Test

class Release089Test {
    @Test fun manualSampleSurvivesPassiveTrafficButCannotMaskFailure() {
        val key = "WIFI:node:a"
        val current = ProxyHealthUi(key, "WIFI", "a", "HEALTHY", lastCheckedAt = 4000)
        val manual = current.copy(latencyMs = 123, latencyAt = 3000, lastCheckedAt = 3000, probeSource = "manual")
        fun display(live: ProxyHealthUi) = EngineStatsUi(nodeHealth = mapOf(key to live),
            manualResults = mapOf(key to manual)).displayHealth().getValue(key)
        assertEquals(123L, display(current).latencyMs)
        assertEquals("manual", display(current).probeSource)
        assertEquals("UNHEALTHY", display(current.copy(status = "UNHEALTHY")).status)
        assertEquals(55L, display(current.copy(latencyAt = 3500, latencyMs = 55)).latencyMs)
    }

    @Test fun probesBackOffPerNetwork() {
        val cooldown = LinkCooldown()
        var now = 123L
        for (delay in listOf(15000L, 30000L, 60000L, 60000L)) {
            cooldown.failed(1, now)
            assertTrue(cooldown.allowed(2, now))
            assertFalse(cooldown.allowed(1, now + delay - 1))
            now += delay
            assertTrue(cooldown.allowed(1, now))
        }
        cooldown.failed(1, now)
        cooldown.reset(1)
        assertTrue(cooldown.allowed(1, now))
    }

    @Test fun literalOnlyWarningsAndProbeGuard() {
        assertTrue(needsProxyV6("[2001:db8::1]", false))
        assertTrue(needsProxyV6("2001:db8::1", false))
        assertFalse(needsProxyV6("2001:db8::1", true))
        assertFalse(needsProxyV6("proxy.example", false))
        assertFalse(needsProxyV6("192.0.2.1", false))
        assertTrue(incompatibleProbe("https://[2001:db8::1]/", false))
        assertFalse(incompatibleProbe("https://example.com:443/", false))
        assertFalse(incompatibleProbe("https://[2001:db8::1]/", true))
    }

    @Test fun confirmationOnlyForUnlockedEnable() {
        assertTrue(confirmProxyV6(false, true, false))
        assertFalse(confirmProxyV6(true, false, false))
        assertFalse(confirmProxyV6(false, true, true))
        assertFalse(confirmProxyV6(true, true, false))
    }

    @Test fun sessionSuccessRequiresReplyTime() {
        val s = UidTrafficStatsUi(lastExit = "WIFI_PROXY", blockedFlows = 1)
        assertEquals("暂无成功连接", sessionExitLabel(s))
        assertEquals("Wi-Fi·代理", sessionExitLabel(s.copy(lastExitAt = 100)))
        assertEquals("代理 IPv6 已关闭", blockLabel("proxy_ipv6_target_disabled"))
        assertEquals("代理不支持 UDP", blockLabel("proxy_udp_unsupported_fail_closed"))
    }
}
