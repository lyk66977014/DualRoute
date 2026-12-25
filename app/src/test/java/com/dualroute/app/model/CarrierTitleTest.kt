package com.dualroute.app.model

import org.junit.Assert.assertEquals
import org.junit.Test

class CarrierTitleTest {
    private fun PhysicalNetworkInfo.title() = carrierBadgeZh().replace('\u00a0', ' ')

    @Test fun showSimAndServingNetworkNotPublicExit() {
        val info = PhysicalNetworkInfo(simCarrierName = "DemoTel", simCountryIso = "gb",
            carrierName = "示例通信", carrierCountryIso = "CN", isRoaming = true, publicRegion = "US")
        assertEquals("🇬🇧 DemoTel → 🇨🇳 示例通信", info.title())
        assertEquals("🇬🇧 DemoTel → 🇨🇳 示例通信", info.copy(isRoaming = false).title())
    }

    @Test fun noDuplicateOperators() {
        val info = PhysicalNetworkInfo(simCarrierName = "Example", simCountryIso = "gb",
            carrierName = "Example", carrierCountryIso = "GB", isRoaming = true)
        assertEquals("🇬🇧 Example", info.title())
    }

    @Test fun fallbacksForIncompleteMetadata() {
        assertEquals("", PhysicalNetworkInfo().title())
        assertEquals("🇨🇳 示例通信", PhysicalNetworkInfo(simCarrierName = "Android",
            carrierName = "示例通信", carrierCountryIso = "cn").title())
        assertEquals("Example", PhysicalNetworkInfo(simCarrierName = "Example", simCountryIso = "N/A").title())
    }
}
