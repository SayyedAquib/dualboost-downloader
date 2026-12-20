package com.dualboost.downloader

import com.dualboost.downloader.network.CellularGeneration
import com.dualboost.downloader.service.DownloadForegroundService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Seam5NotificationPolishTddTest {

    @Test
    fun testBuildNotificationActionLabels_ReturnsExpectedButtonsPerState() {
        assertEquals(
            listOf("Pause", "Cancel"),
            DownloadForegroundService.buildNotificationActionLabels(isPaused = false, isPlayable = false)
        )
        assertEquals(
            listOf("Preview", "Pause", "Cancel"),
            DownloadForegroundService.buildNotificationActionLabels(isPaused = false, isPlayable = true)
        )
        assertEquals(
            listOf("Resume", "Cancel"),
            DownloadForegroundService.buildNotificationActionLabels(isPaused = true, isPlayable = false)
        )
    }

    @Test
    fun testFormatRichNotificationContent_IncludesEtaAndMobileDataWhenPresent() {
        val rich = DownloadForegroundService.formatRichNotificationContent(
            wifiSpeedMBps = 22.1,
            cellularSpeedMBps = 16.3,
            totalSpeedMBps = 38.4,
            cellularGeneration = CellularGeneration.FIVE_G,
            wifiLabel = "Wi-Fi 6",
            etaSeconds = 45L,
            cellularUsedBytes = 240L * 1024L * 1024L
        )
        assertTrue(rich.contains("38.4 MB/s"))
        assertTrue(rich.contains("Wi-Fi 6"))
        assertTrue(rich.contains("5G"))
        assertTrue(rich.contains("45s left"))
        assertTrue(rich.contains("240.0 MB mobile"))

        val wifiOnly = DownloadForegroundService.formatRichNotificationContent(
            wifiSpeedMBps = 15.0,
            cellularSpeedMBps = 0.0,
            totalSpeedMBps = 15.0,
            cellularGeneration = CellularGeneration.FOUR_G,
            wifiLabel = "Wi-Fi 5",
            etaSeconds = null,
            cellularUsedBytes = 0L
        )
        assertTrue(wifiOnly.contains("15.0 MB/s"))
        assertTrue(!wifiOnly.contains("mobile"))
    }
}
