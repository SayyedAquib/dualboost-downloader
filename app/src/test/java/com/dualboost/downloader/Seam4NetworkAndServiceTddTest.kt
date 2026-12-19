package com.dualboost.downloader

import com.dualboost.downloader.network.NetworkTopology
import com.dualboost.downloader.service.ServiceCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Seam4NetworkAndServiceTddTest {

    @Test
    fun testNetworkTopology_VpnWithNoRadiosIsDisconnectedAndVpnWithRoamingPreservesSafeguard() {
        val noRadiosVpn = NetworkTopology.resolve(
            isWifiAvailable = false,
            isCellularAvailable = false,
            isRoamingActive = false,
            isVpnActive = true,
            isModemStandbyDetected = false
        )
        assertEquals(NetworkTopology.DISCONNECTED, noRadiosVpn)
        assertFalse(noRadiosVpn.isDualChannelAvailable)

        val roamingVpn = NetworkTopology.resolve(
            isWifiAvailable = true,
            isCellularAvailable = true,
            isRoamingActive = true,
            isVpnActive = true,
            isModemStandbyDetected = false
        )
        assertEquals(NetworkTopology.ROAMING_SAFEGUARD, roamingVpn)
        assertTrue(roamingVpn.showsRoamingBanner)
        assertFalse(roamingVpn.isDualChannelAvailable)

        val wifiOnlyVpn = NetworkTopology.resolve(
            isWifiAvailable = true,
            isCellularAvailable = false,
            isRoamingActive = false,
            isVpnActive = true,
            isModemStandbyDetected = false
        )
        assertTrue(wifiOnlyVpn.showsVpnBanner)
        assertFalse("VPN over Wi-Fi only must not claim dual channel available", wifiOnlyVpn.isDualChannelAvailable)
    }

    @Test
    fun testServiceCommand_ParsesNullSafely() {
        val cmd = ServiceCommand.fromIntent(null)
        assertTrue(cmd is ServiceCommand.Unknown)
    }
}
