package com.dualboost.downloader

import com.dualboost.downloader.data.DownloadState
import com.dualboost.downloader.ui.UrlTrailingAction
import com.dualboost.downloader.ui.resolveUrlTrailingAction
import com.dualboost.downloader.ui.shouldTriggerKeyboardGo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlInputAndKeyboardTddTest {

    @Test
    fun testEmptyOrWhitespaceUrl_ShowsPasteAction() {
        assertEquals(UrlTrailingAction.PASTE, resolveUrlTrailingAction(""))
        assertEquals(UrlTrailingAction.PASTE, resolveUrlTrailingAction("   \t\n "))
    }

    @Test
    fun testNonEmptyUrl_SwapsToClearAction() {
        assertEquals(UrlTrailingAction.CLEAR, resolveUrlTrailingAction("https://example.com/file.zip"))
        assertEquals(UrlTrailingAction.CLEAR, resolveUrlTrailingAction("h"))
    }

    @Test
    fun testKeyboardGo_TriggersOnlyForValidHttpsWhenStartAllowed() {
        assertTrue(shouldTriggerKeyboardGo(DownloadState.Idle, "https://example.com/archive.zip"))
        assertFalse(shouldTriggerKeyboardGo(DownloadState.Idle, "http://example.com/archive.zip"))
        assertFalse(shouldTriggerKeyboardGo(DownloadState.Idle, ""))
        assertFalse(shouldTriggerKeyboardGo(DownloadState.Probing("Probing"), "https://example.com/archive.zip"))
    }
}
