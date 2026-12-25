package com.dualroute.app.vpn

import com.dualroute.app.data.validSubscriptionUrl
import org.junit.Assert.*
import org.junit.Test
import com.dualroute.app.core.forNativeJson

class Review088Test {
    @Test fun rapidToggleFollowsPendingRequestUntilLastCompletion() {
        for (actual in listOf(true, false)) {
            val gate = ToggleTarget()
            val sent = mutableListOf<Long>()
            repeat(2) {
                gate.submit(!gate.running(actual)) { sent.add(it) }
                assertEquals(if (it == 0) !actual else actual, gate.running(actual))
            }
            gate.complete(sent.first())
            assertEquals(actual, gate.running(!actual))
            gate.submit(!actual) { false }
            assertEquals(actual, gate.running(!actual))
            gate.complete(sent.last())
            assertEquals(!actual, gate.running(!actual))
        }
    }

    @Test fun preserveSupplementaryCharacters() {
        val raw = "节点🇬🇧🔐"
        val escaped = org.json.JSONObject().put("text", raw).toString().forNativeJson()
        assertFalse(escaped.any { it.isSurrogate() })
        assertEquals(raw, org.json.JSONObject(escaped).getString("text"))
    }
    @Test fun stopCannotDemoteNewStart() {
        val gate = ServiceCommands()
        gate.delivered(1)
        val old = gate.transition()
        gate.delivered(2)
        var foreground = false
        val start = gate.transition { foreground = true }
        gate.finish(old) { fail("stale stop") }
        assertTrue(foreground && gate.current(start))
        gate.delivered(3)
        val stop = gate.transition()
        gate.finish(stop) { assertEquals(3, it); foreground = false }
        assertFalse(foreground || gate.current(start))
    }
    @Test fun portableSubscriptionAuthority() {
        assertTrue(validSubscriptionUrl("https://example.test/path?q=a|b c"))
        for (url in listOf("https:///x", "httpx://example.test", "https://bad host/", "https://example.test/?a\nb")) {
            assertFalse(validSubscriptionUrl(url))
        }
    }
}
