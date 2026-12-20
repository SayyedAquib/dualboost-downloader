package com.dualboost.downloader

import com.dualboost.downloader.ui.buildNetworkCardAccessibilityLabel
import com.dualboost.downloader.ui.buildProgressAccessibilityLabel
import com.dualboost.downloader.ui.buildSparklineAccessibilityLabel
import org.junit.Assert.assertEquals
import org.junit.Test

class AccessibilityLabelsTddTest {

    @Test
    fun testNetworkCardLabel_FormatsActiveAndInactiveReadableSentences() {
        assertEquals(
            "Wi-Fi 5, 5 GHz, 702 Mbps, signal 4 of 4",
            buildNetworkCardAccessibilityLabel("Wi-Fi 5", "5 GHz • 702 Mbps", isActive = true, signalLevel = 4)
        )
        assertEquals(
            "4G LTE Cellular, Paused while roaming, off",
            buildNetworkCardAccessibilityLabel("4G LTE Cellular", "Paused while roaming", isActive = false, signalLevel = 3)
        )
        assertEquals(
            "Wi-Fi, Not connected, off",
            buildNetworkCardAccessibilityLabel("Wi-Fi", "Not connected", isActive = false, signalLevel = 0)
        )
        assertEquals(
            "5G Cellular, airtel, Excellent, signal 4 of 4",
            buildNetworkCardAccessibilityLabel("5G Cellular", "airtel • Excellent", isActive = true, signalLevel = 9)
        )
    }

    @Test
    fun testSparklineLabel_AnnouncesBothChannelsAndPeak() {
        assertEquals(
            "Speed graph: Wi-Fi 5 18.0 MB/s, 5G 12.0 MB/s, peak 20.0 MB/s",
            buildSparklineAccessibilityLabel(
                wifiMBps = 18.0,
                cellularMBps = 12.0,
                peakMBps = 20.0,
                wifiLabel = "Wi-Fi 5",
                cellularLabel = "5G"
            )
        )
    }

    @Test
    fun testProgressLabel_HandlesNormalAndZeroByteSplit() {
        assertEquals(
            "Download progress 42 percent: 60 percent Wi-Fi 5, 40 percent 5G",
            buildProgressAccessibilityLabel(
                progress = 0.42f,
                wifiRatio = 0.6f,
                cellularRatio = 0.4f,
                wifiLabel = "Wi-Fi 5",
                cellularLabel = "5G"
            )
        )
        assertEquals(
            "Download progress 0 percent",
            buildProgressAccessibilityLabel(
                progress = 0f,
                wifiRatio = 0f,
                cellularRatio = 0f,
                wifiLabel = "Wi-Fi",
                cellularLabel = "5G"
            )
        )
    }
}
