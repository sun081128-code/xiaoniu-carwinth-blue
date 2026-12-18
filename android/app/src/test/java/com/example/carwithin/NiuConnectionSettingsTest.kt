package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NiuConnectionSettingsTest {
    private val model = InstrumentModel.NIU_OS_FIVE

    @Test fun nxDefaultConnectionIsP2pAndWheelOff() {
        val settings = NiuSettings.defaultFor(model)
        assertEquals(NiuConnectionMode.WIFI_DIRECT_P2P, settings.connectionMode)
        assertEquals("", settings.targetOverride())
        assertEquals("", settings.hotspotIpOverride)
        assertEquals("", settings.configuredIpOverride)
        assertFalse(settings.wheelZoomEnabled)
        assertFalse(settings.wheelInvert)
        assertNull(settings.validationMessage(model))
    }

    @Test fun nonNxDefaultConnectionKeepsDashboardRoute() {
        val settings = NiuSettings.defaultFor(InstrumentModel.NIU_NXT_HYPER)
        assertEquals(NiuConnectionMode.DASHBOARD_WIFI, settings.connectionMode)
        assertFalse(settings.nxPro2026)
    }

    @Test fun modeAndTargetsRoundTripIndependently() {
        val settings = NiuSettings.defaultFor(model).copy(
            connectionMode = NiuConnectionMode.PHONE_HOTSPOT,
            ipOverride = "192.168.1.1",
            hotspotIpOverride = "192.168.43.2",
            configuredIpOverride = "10.0.0.23",
            wheelZoomEnabled = true,
            wheelInvert = true,
        )
        val decoded = NiuSettingsCodec.decode(
            NiuSettingsCodec.encode(settings),
            NiuSettings.defaultFor(model),
            model,
        )
        assertEquals(settings, decoded)
        assertEquals("192.168.43.2", decoded.targetOverride())
        assertEquals("192.168.1.1", decoded.targetOverride(NiuConnectionMode.DASHBOARD_WIFI))
        assertEquals("10.0.0.23", decoded.targetOverride(NiuConnectionMode.CONFIGURED_NETWORK))
    }

    @Test fun changingModeNeverOverwritesTheOtherTargets() {
        val base = NiuSettings.defaultFor(model).copy(
            ipOverride = "192.168.1.1",
            hotspotIpOverride = "192.168.43.2",
        )
        val switched = base.copy(connectionMode = NiuConnectionMode.CONFIGURED_NETWORK)
            .withTargetOverride(NiuConnectionMode.CONFIGURED_NETWORK, "10.0.0.23")
        assertEquals("192.168.1.1", switched.ipOverride)
        assertEquals("192.168.43.2", switched.hotspotIpOverride)
        assertEquals("10.0.0.23", switched.configuredIpOverride)
        assertEquals(NiuConnectionMode.CONFIGURED_NETWORK, switched.connectionMode)
    }

    @Test fun unknownStoredModeFallsBackWithoutBreakingLegacySettings() {
        assertEquals(
            NiuConnectionMode.DASHBOARD_WIFI,
            niuConnectionMode("SOMETHING_NEW", NiuConnectionMode.DASHBOARD_WIFI),
        )
        val decoded = NiuSettingsCodec.decode(
            """{"v":2,"preset":"STANDARD","w":800,"h":480,"mode":"FUTURE","ip":"192.168.1.1"}""",
            NiuSettings.defaultFor(model),
            model,
        )
        assertEquals(NiuConnectionMode.WIFI_DIRECT_P2P, decoded.connectionMode)
        assertEquals("192.168.1.1", decoded.ipOverride)
    }

    @Test fun nxExplicitDashboardModeSurvivesRoundTrip() {
        val settings = NiuSettings.defaultFor(model).copy(
            connectionMode = NiuConnectionMode.DASHBOARD_WIFI,
            checksum = false,
            strictNavigation = false,
            heartbeatEnabled = true,
        )
        val decoded = NiuSettingsCodec.decode(
            NiuSettingsCodec.encode(settings),
            NiuSettings.defaultFor(model),
            model,
        )
        assertEquals(settings, decoded)
        assertEquals(NiuConnectionMode.DASHBOARD_WIFI, decoded.connectionMode)
        assertFalse(decoded.p2pTransmitActive)
        assertFalse(decoded.toStreamOptions().checksum())
        assertFalse(decoded.toStreamOptions().strictNavigation())
        assertTrue(decoded.toStreamOptions().heartbeatEnabled())
    }

    @Test fun invalidTargetsAreRejectedAndSanitizedPerMode() {
        val bad = NiuSettings.defaultFor(model).copy(
            ipOverride = "999.1.1.1",
            hotspotIpOverride = "bad",
            configuredIpOverride = "10.0.0.256",
        )
        assertTrue(bad.validationMessage(model)!!.contains("格式无效"))
        val safe = bad.sanitizedFor(model)
        assertEquals("", safe.ipOverride)
        assertEquals("", safe.hotspotIpOverride)
        assertEquals("", safe.configuredIpOverride)
    }

    @Test fun subnetSelectionNeverGuessesTheFirstLanPeer() {
        val target = requireNotNull(NiuIpv4.parse("192.168.43.2"))
        val unrelated = NiuSubnetInterface(
            "wlan0", requireNotNull(NiuIpv4.parse("192.168.1.10")), 24,
        )
        val hotspot = NiuSubnetInterface(
            "ap0", requireNotNull(NiuIpv4.parse("192.168.43.1")), 24,
        )
        val selected = niuChooseSubnetInterface(listOf(unrelated, hotspot), target)
        assertEquals(NiuSubnetChoice.Selected(hotspot), selected)
        assertEquals(NiuSubnetChoice.NoMatch, niuChooseSubnetInterface(listOf(unrelated), target))
        val ambiguous = niuChooseSubnetInterface(
            listOf(hotspot, hotspot.copy(name = "wlan1")),
            target,
        )
        assertEquals(NiuSubnetChoice.Ambiguous, ambiguous)
    }

    @Test fun addressValidationRejectsSelfLoopbackAndOtherSubnets() {
        val local = requireNotNull(NiuIpv4.parse("192.168.43.1"))
        assertNull(
            niuAddressProblem(local, requireNotNull(NiuIpv4.parse("192.168.43.2")), 24).toString(),
            niuAddressProblem(local, requireNotNull(NiuIpv4.parse("192.168.43.2")), 24),
        )
        assertTrue(
            niuAddressProblem(local, local, 24).toString(),
            niuAddressProblem(local, local, 24)?.contains("相同") == true,
        )
        assertTrue(
            niuAddressProblem(local, requireNotNull(NiuIpv4.parse("127.0.0.1")), 24).toString(),
            niuAddressProblem(local, requireNotNull(NiuIpv4.parse("127.0.0.1")), 24)?.contains("回环") == true,
        )
        assertTrue(
            niuAddressProblem(local, requireNotNull(NiuIpv4.parse("10.0.0.2")), 24).toString(),
            niuAddressProblem(local, requireNotNull(NiuIpv4.parse("10.0.0.2")), 24)?.contains("网段") == true,
        )
    }
}
