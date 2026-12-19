package com.dualboost.downloader

import com.dualboost.downloader.data.StorageDestination
import com.dualboost.downloader.data.TimeoutConfig
import com.dualboost.downloader.data.TimeoutProfile
import com.dualboost.downloader.data.UserAgentConfig
import com.dualboost.downloader.data.UserAgentPreset
import com.dualboost.downloader.engine.DualDownloaderEngine
import com.dualboost.downloader.network.NetworkProvider
import com.dualboost.downloader.sniffer.MediaSnifferEngine
import com.dualboost.downloader.sniffer.SniffOutcome
import com.dualboost.downloader.social.MediaQuality
import com.dualboost.downloader.social.SocialMediaDetector
import com.dualboost.downloader.social.SocialMediaResolver
import com.dualboost.downloader.social.SocialPlatform
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

class Seam6SocialSnifferAndConfigTddTest {

    private lateinit var tempDir: File
    private lateinit var testContext: DummyTestContext
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        tempDir = File("build/test-seam6-${System.currentTimeMillis()}").apply { mkdirs() }
        testContext = DummyTestContext(tempDir)
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    private class FakeNet : NetworkProvider {
        override val isWifiAvailable: StateFlow<Boolean> = MutableStateFlow(true)
        override val isCellularAvailable: StateFlow<Boolean> = MutableStateFlow(true)
        override fun getWifiClient(): OkHttpClient = OkHttpClient()
        override fun getCellularClient(): OkHttpClient = OkHttpClient()
        override fun getDefaultClient(): OkHttpClient = OkHttpClient()
    }

    @Test
    fun testSocialMediaResolver_PrefersMuxedFormatStreamsDecodesUnicodeAndHandlesMalformedCobalt() {
        val resolver = SocialMediaResolver(instances = emptyList(), youtubeInstances = emptyList())
        val invidiousJson = """
            {
              "title": "Demo [Official] {HD}",
              "videoId": "abc12345678",
              "adaptiveFormats": [
                {
                  "url": "https://rr1.googlevideo.com/silent?a=1\u0026b=2",
                  "type": "video/mp4; codecs=\"avc1.640028\"",
                  "qualityLabel": "1080p",
                  "container": "mp4"
                }
              ],
              "formatStreams": [
                {
                  "url": "https://rr1.googlevideo.com/muxed?a=1\u0026b=2",
                  "type": "video/mp4; codecs=\"avc1.4d401f, mp4a.40.2\"",
                  "qualityLabel": "720p",
                  "container": "mp4"
                }
              ]
            }
        """.trimIndent()

        val maxAsset = resolver.parseInvidiousResponse(invidiousJson, "abc12345678", "https://youtu.be/abc12345678", MediaQuality.MAX)
        assertNotNull(maxAsset)
        assertTrue("MAX must prefer muxed formatStreams with audio over silent adaptiveFormats", maxAsset!!.streamUrl.contains("/muxed?"))
        assertTrue("Unicode escape \\u0026 must decode to '&'", maxAsset.streamUrl.contains("a=1&b=2"))

        val cobaltError = "{\n  \"status\"\n  :\n  \"error\",\n  \"url\": \"https://evil.example/err\"\n}"
        assertNull("Whitespace-formatted Cobalt error must return null", resolver.parseCobaltResponse(cobaltError, "https://x.com/i/status/1", SocialPlatform.TWITTER, false))

        val cobaltJs = """{"status":"redirect","url":"javascript:alert(1)"}"""
        assertNull("Non-HTTP scheme from Cobalt must be rejected", resolver.parseCobaltResponse(cobaltJs, "https://x.com/i/status/1", SocialPlatform.TWITTER, false))

        val dirJson = """[{"uri" : "https://inv1.example"}, {"uri" : "https://inv2.example"}, {"uri" : "https://inv3.example"}, {"uri" : "https://inv4.example"}, {"uri" : "https://inv5.example"}, {"uri" : "https://inv6.example"}, {"uri" : "https://inv7.example"}, {"uri" : "https://inv8.example"}]"""
        val dir = resolver.parseInvidiousDirectory(dirJson)
        assertTrue("Directory parser must tolerate whitespace and cap instance count", dir.size in 1..6)
    }

    @Test
    fun testSocialMediaResolver_CancelsOkHttpCallPromptlyAndRedactsErrorUrlAndScrapesSecureOgVideo() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path?.contains("/reel/") == true) {
                    return MockResponse().setResponseCode(200).setBody(
                        """<html><head><meta data-x="1" property="og:video:secure_url" content="https://cdn.ig.example/v.mp4?a=1&#x26;b=2" /></head></html>"""
                    )
                }
                Thread.sleep(2500)
                return MockResponse().setResponseCode(200).setBody("{}")
            }
        }
        val resolver = SocialMediaResolver(
            client = OkHttpClient.Builder().readTimeout(15, TimeUnit.SECONDS).build(),
            instances = listOf(server.url("/").toString()),
            youtubeInstances = listOf(server.url("/").toString())
        )

        val t0 = System.currentTimeMillis()
        val job = async { resolver.resolve("https://youtu.be/dQw4w9WgXcQ", MediaQuality.MAX) }
        delay(120)
        job.cancel()
        runCatching { job.await() }
        val elapsed = System.currentTimeMillis() - t0
        assertTrue("Cancelled resolve() must abort in-flight OkHttp call promptly, took ${elapsed}ms", elapsed < 1000L)

        val nonSocial = resolver.resolve("https://example.com/private.zip?token=TOPSECRET", MediaQuality.MAX)
        assertFalse(nonSocial.exceptionOrNull()?.message?.contains("TOPSECRET") == true)

        val scraped = resolver.scrapeInstagramDirectly(server.url("/reel/123/").toString())
        assertTrue("Expected og:video:secure_url scrape success, got $scraped", scraped.isSuccess)
        assertEquals("https://cdn.ig.example/v.mp4?a=1&b=2", scraped.getOrNull()?.streamUrl)
    }

    @Test
    fun testSocialMediaDetector_RejectsHttpAndPreservesFragmentAndTimestamp() {
        assertNull("Cleartext http:// social URLs must be rejected", SocialMediaDetector.detectPlatform("http://youtube.com/watch?v=dQw4w9WgXcQ"))
        val cleaned = SocialMediaDetector.cleanUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ&si=track&t=42s#section")
        assertTrue("YouTube timestamp t= should be preserved: $cleaned", cleaned.contains("t=42s"))
        assertFalse("Tracking param si= must be stripped: $cleaned", cleaned.contains("si="))
        assertTrue("Fragment should be preserved after cleaning: $cleaned", cleaned.endsWith("#section"))
    }

    @Test
    fun testMediaSnifferEngine_PreventsTraversalFalsePositivesDuplicateDropAndHandlesHeaders() {
        val sniffer = MediaSnifferEngine()

        // Path traversal and '+' preservation
        val trav = sniffer.inspectRequest(
            "https://cdn.example.com/stream",
            headers = mapOf("content-disposition" to "attachment; filename=\"../../C++_evil.mp4\""),
            mimeType = "video/mp4"
        )
        assertNotNull(trav)
        assertFalse("Traversal sequences must be stripped: ${trav!!.fileName}", trav.fileName.contains(".."))
        assertFalse("Path separators must be stripped: ${trav.fileName}", trav.fileName.contains("/"))
        assertTrue("Literal '+' must be preserved: ${trav.fileName}", trav.fileName.contains("+"))

        // Legitimate videos containing "telemetry" / "banner" must NOT be flagged as ads
        assertTrue(sniffer.inspectRequestWithOutcome("https://cdn.example.com/space_telemetry_101.mp4") is SniffOutcome.Detected)
        assertTrue(sniffer.inspectRequestWithOutcome("https://cdn.example.com/the_banner_of_kings.mp4") is SniffOutcome.Detected)

        // Distinct URLs sharing basename master.m3u8 must both be detected
        assertNotNull(sniffer.inspectRequest("https://cdn1.example.com/show1/master.m3u8"))
        assertNotNull(sniffer.inspectRequest("https://cdn2.example.com/show2/master.m3u8"))

        // Blank mimeType must not shadow Content-Type header, and case-insensitive Content-Length works
        val fromHeader = sniffer.inspectRequest(
            "https://cdn.example.com/media?id=9",
            headers = mapOf("CONTENT-TYPE" to "video/quicktime", "CONTENT-LENGTH" to "0"),
            mimeType = ""
        )
        assertNotNull(fromHeader)
        assertEquals("mov", fromHeader!!.extension)
        assertNull("Non-positive Content-Length must map to null", fromHeader.contentLength)

        // data:/blob: schemes rejected
        assertNull(sniffer.inspectRequest("blob:https://example.com/1234", mimeType = "video/mp4"))
        assertNull(sniffer.inspectRequest("data:video/mp4;base64,AAAA", mimeType = "video/mp4"))
    }

    @Test
    fun testUserAgentConfig_SanitizesCrlfAndPreservesCustomWindowsUa() {
        val evil = UserAgentConfig(UserAgentPreset.CUSTOM, "MyBrowser/1.0\r\nX-Evil: 1\u0000\u00E9")
        val resolved = evil.resolveUserAgentString()
        assertFalse(resolved.contains('\r'))
        assertFalse(resolved.contains('\n'))
        assertFalse(resolved.contains('\u0000'))
        assertTrue(resolved.all { it.code in 0x20..0x7E })

        val customWin = UserAgentConfig(UserAgentPreset.CUSTOM, "Mozilla/5.0 (Windows NT 10.0; Win64; x64) MyCustom/2.0")
        assertTrue(customWin.isDesktopFastTrack())
        val engine = DualDownloaderEngine(testContext, FakeNet())
        val reqBuilder = Request.Builder().url("https://example.com/")
        engine.applyConfiguredUserAgentHeaders(reqBuilder, isDesktop = false, configOverride = customWin)
        assertEquals(
            "Custom Windows UA must NOT be overwritten with default DESKTOP_UA",
            customWin.customUserAgentString,
            reqBuilder.build().header("User-Agent")
        )
    }

    @Test
    fun testTimeoutConfig_ClampsZeroAndNegativeValues() {
        val bad = TimeoutConfig(
            profile = TimeoutProfile.CUSTOM,
            customConnectTimeoutSeconds = 0,
            customReadTimeoutSeconds = -5,
            customMaxChunkRetries = 0,
            customRetryBackoffMs = -100L
        )
        assertTrue(bad.effectiveConnectTimeoutSeconds >= 3)
        assertTrue(bad.effectiveReadTimeoutSeconds >= 5)
        assertTrue(bad.effectiveMaxChunkRetries >= 1)
        assertTrue(bad.effectiveRetryBackoffMs >= 50L)
    }

    @Test
    fun testStorageDestination_RejectsRelativePathTraversal() {
        val pubBase = File(tempDir, "public_downloads").apply { mkdirs() }
        val traversal = StorageDestination(id = "bad", displayName = "Bad", relativePath = "../../escape")
        val resolved = traversal.resolveDirectory(testContext, basePublicDir = pubBase)
        assertTrue(
            "Resolved directory must stay inside public_downloads or app fallback, got ${resolved.canonicalPath}",
            resolved.canonicalPath == pubBase.canonicalPath ||
                resolved.canonicalPath.startsWith(pubBase.canonicalPath + File.separator) ||
                resolved.canonicalPath.startsWith(testContext.filesDir.canonicalPath)
        )
    }
}
