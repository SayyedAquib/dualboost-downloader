package com.dualboost.downloader

import com.dualboost.downloader.ui.formatSparklinePeakLabel
import com.dualboost.downloader.ui.shouldAnimateBridgePulse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTelemetryAndPulseTddTest {

    @Test
    fun testFormatSparklinePeakLabel_HandlesMbKbZeroAndNaN() {
        assertEquals("Peak 32.0 MB/s", formatSparklinePeakLabel(32.0))
        assertEquals("Peak 512 KB/s", formatSparklinePeakLabel(0.5))
        assertEquals("Peak 0.0 MB/s", formatSparklinePeakLabel(0.0))
        assertEquals("Peak 0.0 MB/s", formatSparklinePeakLabel(-4.2))
        assertEquals("Peak 0.0 MB/s", formatSparklinePeakLabel(Double.NaN))
    }

    @Test
    fun testShouldAnimateBridgePulse_RespectsTransferStateAnimatorsAndRadios() {
        assertTrue(shouldAnimateBridgePulse(isTransferring = true, animatorsEnabled = true, isWifiActive = true, isCellularActive = true))
        assertTrue(shouldAnimateBridgePulse(isTransferring = true, animatorsEnabled = true, isWifiActive = true, isCellularActive = false))
        assertFalse(shouldAnimateBridgePulse(isTransferring = false, animatorsEnabled = true, isWifiActive = true, isCellularActive = true))
        assertFalse(shouldAnimateBridgePulse(isTransferring = true, animatorsEnabled = false, isWifiActive = true, isCellularActive = true))
        assertFalse(shouldAnimateBridgePulse(isTransferring = true, animatorsEnabled = true, isWifiActive = false, isCellularActive = false))
    }
}
