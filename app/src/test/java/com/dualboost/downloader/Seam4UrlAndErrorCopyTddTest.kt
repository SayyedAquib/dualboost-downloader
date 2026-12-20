package com.dualboost.downloader

import com.dualboost.downloader.ui.FriendlyErrorFormatter
import com.dualboost.downloader.ui.UrlInputValidation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Seam4UrlAndErrorCopyTddTest {

    @Test
    fun testUrlInputValidation_PlainEnglishHints() {
        assertNull(UrlInputValidation.resolve(""))
        assertNull(UrlInputValidation.resolve("   "))
        assertNull(UrlInputValidation.resolve("https://dl.google.com/file.zip"))
        assertEquals(
            "Use a secure link starting with https://",
            UrlInputValidation.resolve("http://example.com/file.zip")
        )
        assertEquals(
            "Check the link — it should start with https://",
            UrlInputValidation.resolve("not a url")
        )
        assertEquals(
            "Check the link — it should start with https://",
            UrlInputValidation.resolve("https://")
        )
    }

    @Test
    fun testFriendlyErrorFormatter_MapsCommonFailuresToPlainEnglish() {
        assertTrue(FriendlyErrorFormatter.format("HTTP 403 Forbidden").contains("blocked"))
        assertTrue(FriendlyErrorFormatter.format("HTTP 404 Not Found").contains("expired"))
        assertTrue(FriendlyErrorFormatter.format("HTTP 429 Too Many Requests").contains("Wait a moment"))
        assertTrue(FriendlyErrorFormatter.format("java.net.UnknownHostException: foo.bar").contains("Check your internet"))
        assertTrue(FriendlyErrorFormatter.format("SocketTimeoutException: read timed out").contains("took too long"))
        assertTrue(FriendlyErrorFormatter.format("No space left on device (ENOSPC)").contains("storage space"))
        assertTrue(FriendlyErrorFormatter.format("Server rejected byte range (HTTP 416)").contains("start fresh"))
        assertTrue(FriendlyErrorFormatter.format("javax.net.ssl.SSLHandshakeException: bad cert").contains("secure connection"))
        assertTrue(FriendlyErrorFormatter.format("java.net.ConnectException: failed to connect").contains("internet connection"))
        assertTrue(FriendlyErrorFormatter.format("HTTP 502 Bad Gateway").contains("having trouble"))
        assertTrue(FriendlyErrorFormatter.format("java.io.EOFException: unexpected end of stream").contains("connection dropped"))
        assertTrue(FriendlyErrorFormatter.format("SomeRandomException: weird").contains("Something went wrong"))
        assertEquals("Custom upstream message", FriendlyErrorFormatter.format("  Custom upstream message  "))
    }
}
