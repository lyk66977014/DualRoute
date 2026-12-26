package com.dualroute.app.core

import com.dualroute.app.model.*
import org.junit.Assert.*
import org.junit.Test

class Freeze089Test {
    @Test fun mappedLiteralMatchesNativeProbeGate() {
        for (host in listOf("::ffff:192.0.2.1", "::ffff:c000:201", "2001:db8::1")) {
            val url = "https://[$host]:8443/test"
            assertTrue(validProbeUrl(url))
            assertTrue(incompatibleProbe(url, false))
            assertFalse(incompatibleProbe(url, true))
            assertTrue(validLinkUrl(url))
        }
    }

    @Test fun scopeBlockedOnBothLinksAndProxy() {
        for (zone in listOf("%wlan0", "%25wlan0", "%3")) {
            val url = "https://[fe80::1$zone]/generate_204"
            assertFalse(validProbeUrl(url))
            assertFalse(LinkPair(url, "").valid)
            assertFalse(LinkPair(CF_CHECK, url).valid)
        }
    }

    @Test fun portPathAndPresetsRemainUsable() {
        for (url in listOf("https://example.org:443/a%20b", "https://192.0.2.3:443/a:b")) {
            assertTrue(validLinkUrl(url))
            assertFalse(incompatibleProbe(url, false))
        }
        assertTrue(linkPresets.all { validLinkUrl(it.second) })
        assertTrue(validProbeUrl("https://[2001:db8::1]/a%20b"))
    }

    private val live = PhysicalNetworkInfo(handle = 3L, hasV4 = true, hasV6 = true,
        localIpv4 = "192.0.2.3", localIpv6 = "2001:db8::3")
    private val old = live.copy(v4Reachable = false, v6Reachable = true, publicIp = "2001:db8::5",
        publicIpv6 = "2001:db8::5", publicRegion = "JP", probingPublicIp = true)

    @Test fun badgesFollowCurrentAddresses() {
        assertFalse(old.copy(hasV6 = false).effectiveHasV6)
        assertTrue(old.copy(v6Reachable = false).effectiveHasV6)
        assertTrue(old.effectiveHasV4)
        assertFalse(old.copy(hasV4 = false, v4Reachable = true).effectiveHasV4)
    }

    @Test fun exitDiscardedOnPathChangeOnly() {
        for (next in listOf(live.copy(handle = 4L), live.copy(hasV6 = false), live.copy(hasV4 = false),
            live.copy(localIpv4 = "192.0.2.7"), live.copy(localIpv6 = "2001:db8::4"), live.copy(interfaceName = "new"))) {
            assertFalse(next.sameExitPath(old))
            assertEquals(next, next.withPreviousExit(old))
        }
        assertEquals(old.copy(signalDbm = -56), live.copy(signalDbm = -56).withPreviousExit(old))
    }

    @Test fun oversizedResponseStopsAtFirstExtraByte() {
        val stream = ByteArray(16384).inputStream()
        assertNull(readExitBody(stream))
        assertEquals(8191, stream.available())
        assertEquals(8192, readExitBody(ByteArray(8192).inputStream())?.length)
    }

    @Test fun ipv4ResponseChecksTypeAddressAndRegion() {
        fun sample(ip: String, city: String) =
            parseIpApi("""{"status":"success","query":"$ip","countryCode":"JP","city":"$city"}""")
        assertEquals("192.0.2.3" to "JP · 东京", sample("192.0.2.3", "东京"))
        for (bad in listOf("192.0.2.999", "01.2.3.4", "::1", "example.org", "127.1", "bad"))
            assertNull(sample(bad, ""))
        assertEquals("JP", sample("192.0.2.3", "a".repeat(49))?.second)
        assertEquals("JP", sample("192.0.2.3", "test\\ncity")?.second)
        assertNull(parseIpApi("<html>"))
        assertNull(parseIpApi("""{"status":"success","query":123}"""))
        assertNull(parseIpApi("""{"status":"fail","query":"192.0.2.3"}"""))
    }

    @Test fun traceEnforcesFamilyAndUniqueAddress() {
        val v6 = "ip=2001:db8::1\r\nloc=GB\r\n"
        val v4 = "ip=192.0.2.3\nloc=JP\n"
        assertEquals("2001:db8::1" to "GB", parseExitTrace(v6, true))
        assertEquals("192.0.2.3" to "JP", parseExitTrace(v4, false))
        assertNull(parseExitTrace(v6, false))
        assertNull(parseExitTrace(v4, true))
        assertNull(parseExitTrace(v4 + v4, false))
        assertNull(parseExitTrace("ip=::ffff:192.0.2.1", true))
        assertNull(parseExitTrace("ip=fe80::1%wlan0", true))
        assertNull(parseExitTrace("ip=localhost", true))
    }
}
