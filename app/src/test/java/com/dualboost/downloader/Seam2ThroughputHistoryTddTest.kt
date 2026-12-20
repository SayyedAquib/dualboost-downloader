package com.dualboost.downloader

import com.dualboost.downloader.ui.ThroughputHistoryBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Seam2ThroughputHistoryTddTest {

    @Test
    fun testThroughputHistoryBuffer_ClampsInvalidValuesAndBoundsWindow() {
        val buffer = ThroughputHistoryBuffer(maxSamples = 30)

        buffer.record(wifiMBps = -5.0, cellularMBps = Double.NaN)
        buffer.record(wifiMBps = Double.POSITIVE_INFINITY, cellularMBps = 12.5)
        assertEquals(2, buffer.samples().size)
        assertEquals(0.0, buffer.samples()[0].wifiMBps, 0.0001)
        assertEquals(0.0, buffer.samples()[0].cellularMBps, 0.0001)
        assertEquals(0.0, buffer.samples()[1].wifiMBps, 0.0001)
        assertEquals(12.5, buffer.samples()[1].cellularMBps, 0.0001)

        repeat(35) { i ->
            buffer.record(wifiMBps = (i + 1).toDouble(), cellularMBps = 2.0)
        }
        val current = buffer.samples()
        assertEquals("Buffer must cap strictly at 30 samples", 30, current.size)
        assertEquals(6.0, current.first().wifiMBps, 0.0001)
        assertEquals(35.0, current.last().wifiMBps, 0.0001)
        assertEquals(35.0, buffer.peakSpeedMBps(), 0.0001)
    }

    @Test
    fun testThroughputHistoryBuffer_ResetAndZeroFloor() {
        val buffer = ThroughputHistoryBuffer(maxSamples = 30)
        assertEquals("Empty buffer peak must return safe 1.0 floor", 1.0, buffer.peakSpeedMBps(), 0.0001)

        buffer.record(18.0, 9.0)
        assertTrue(buffer.samples().isNotEmpty())
        buffer.reset()
        assertTrue(buffer.samples().isEmpty())
        assertEquals(1.0, buffer.peakSpeedMBps(), 0.0001)
    }
}
