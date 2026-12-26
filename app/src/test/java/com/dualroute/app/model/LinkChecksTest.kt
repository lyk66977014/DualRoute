package com.dualroute.app.model

import com.dualroute.app.data.backupLinks
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LinkChecksTest {
    @Test fun defaultPairsAndLegacyBackup() {
        val old = backupLinks(JSONObject())
        assertEquals(LinkPair(MS_CHECK, QC_CHECK), old.wifi)
        assertEquals(LinkPair(CF_CHECK, GOOGLE_CHECK), old.mobile)
        assertTrue(old.wifi.valid && old.mobile.valid)
        assertEquals(LinkPair(QC_CHECK, ""), backupLinks(JSONObject().put("wifiProbe", QC_CHECK).put("wifiSpare", "")).wifi)
    }

    @Test fun invalidInputs() {
        assertFalse(LinkPair(CF_CHECK, CF_CHECK).valid)
        assertFalse(LinkPair("", CF_CHECK).valid)
        for (bad in listOf("http://example.org", "https://u:p@example.org", "https://example.org?a=1", "https://example.org#x")) {
            assertFalse(validLinkUrl(bad))
        }
        assertTrue(runCatching { backupLinks(JSONObject().put("mobileProbe", 42)) }.isFailure)
    }

    @Test fun rejectCaptivePortal() {
        assertTrue(matchesProbe(MS_CHECK, 200, "Microsoft Connect Test"))
        assertFalse(matchesProbe(MS_CHECK, 200, "Microsoft Connect Test!"))
        assertFalse(matchesProbe(MS_CHECK, 204, ""))
        assertTrue(matchesProbe(CF_CHECK, 204, ""))
        assertFalse(matchesProbe(CF_CHECK, 302, ""))
        assertFalse(matchesProbe(QC_CHECK, 200, "login"))
    }

    @Test fun exitNeverRanksOrChangesRouteHealth() {
        val k = "WIFI:node:n"
        val exit = ProxyHealthUi(k, "WIFI", "n", "", exitState = "failed", exitAt = 10)
        val stats = EngineStatsUi(proxyExits = mapOf(k to exit))
        assertEquals("UNKNOWN", stats.displayHealth()[k]?.status)
        assertTrue(stats.nodeHealth.isEmpty())
        val live = exit.copy(status = "HEALTHY", latencyMs = 85, exitState = "")
        val failed = stats.copy(nodeHealth = mapOf(k to live), manualResults = mapOf(k to live.copy(status = "UNHEALTHY")))
        assertEquals("HEALTHY", failed.displayHealth()[k]?.status)
        assertTrue(failed.displayHealth().getValue(k).manualFailed)
        assertEquals("failed", failed.displayHealth()[k]?.exitState)
        assertEquals(live, failed.nodeHealth[k])
    }
}
