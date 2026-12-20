package com.dualboost.downloader

import com.dualboost.downloader.data.DownloadState
import com.dualboost.downloader.data.formatMobileDataUsage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Seam3MobileDataUsageTddTest {

    @Test
    fun testFormatMobileDataUsage_HiddenWhenZeroOrNegative() {
        assertNull(formatMobileDataUsage(0L))
        assertNull(formatMobileDataUsage(-512L))
    }

    @Test
    fun testFormatMobileDataUsage_FormatsMegabytesAndGigabytes() {
        assertEquals("Used 240.0 MB of mobile data", formatMobileDataUsage(240L * 1024L * 1024L))
        assertEquals("Used 1.50 GB of mobile data", formatMobileDataUsage(1_610_612_736L))
        assertEquals("Used 0.5 MB of mobile data", formatMobileDataUsage(512L * 1024L))
    }

    @Test
    fun testCompletedState_CarriesCellularDownloadedBytes() {
        val wifiOnly = DownloadState.Completed(
            fileName = "archive.zip",
            filePath = "/tmp/archive.zip",
            totalBytes = 1024L,
            durationSeconds = 1L
        )
        assertEquals(0L, wifiOnly.cellularDownloadedBytes)

        val dual = DownloadState.Completed(
            fileName = "movie.mkv",
            filePath = "/tmp/movie.mkv",
            totalBytes = 1000L * 1024L * 1024L,
            durationSeconds = 30L,
            cellularDownloadedBytes = 350L * 1024L * 1024L
        )
        assertEquals(350L * 1024L * 1024L, dual.cellularDownloadedBytes)
    }
}
