package com.dualboost.downloader

import com.dualboost.downloader.data.SlicerPreferences
import com.dualboost.downloader.security.CloudThreatScanner
import com.dualboost.downloader.security.CrashVault
import com.dualboost.downloader.security.RootDetector
import com.dualboost.downloader.security.ThreatDetectionEngine
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

class Seam5SecurityAndPrefsTddTest {

    private lateinit var tempDir: File
    private lateinit var testContext: DummyTestContext
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        tempDir = File("build/test-seam5-${System.currentTimeMillis()}").apply { mkdirs() }
        testContext = DummyTestContext(tempDir)
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun testThreatDetectionEngine_HandlesUnencodedUrlsMixedCaseHeadersAndDualDisposition() {
        val engine = ThreatDetectionEngine()

        // Unencoded space in URL must still catch malicious domain & double extension
        val unencodedDomain = engine.inspectUrlAndHeaders("https://apk-serve.net/my movie.mkv")
        assertTrue("Unencoded URL on malicious domain must be blocked", unencodedDomain.isThreat)

        // Deceptive Content-Disposition with both safe filename* and malicious filename=
        val dualCd = engine.inspectUrlAndHeaders(
            url = "https://example.com/stream",
            headers = mapOf("content-disposition" to "attachment; filename=\"evil.mkv.apk\"; filename*=UTF-8''safe.mp4")
        )
        assertTrue("Malicious legacy filename= must not be masked by safe filename*=", dualCd.isThreat)

        // Trailing dot/space in query param must still catch executable
        val trailingParam = engine.inspectUrlAndHeaders("https://example.com/dl?file=movie.mkv.apk%20")
        assertTrue("Percent-encoded trailing space must not bypass extension check", trailingParam.isThreat)

        // Mixed-case CONTENT-TYPE header
        val mixedCaseHeader = engine.inspectUrlAndHeaders(
            url = "https://example.com/video.mp4",
            headers = mapOf("CONTENT-TYPE" to "application/vnd.android.package-archive")
        )
        assertTrue("Case-insensitive Content-Type must be inspected", mixedCaseHeader.isThreat)
    }

    @Test
    fun testThreatDetectionEngine_CatchesDexShebangEmptyZipAndBinaryFallback() {
        val engine = ThreatDetectionEngine()
        assertTrue(engine.inspectMagicBytes(byteArrayOf(0x64, 0x65, 0x78, 0x0A), "mp4").isThreat) // dex\n
        assertTrue(engine.inspectMagicBytes(byteArrayOf(0x23, 0x21, 0x2F, 0x62), "mkv").isThreat) // #!/b
        assertTrue(engine.inspectMagicBytes(byteArrayOf(0x50, 0x4B, 0x05, 0x06), "mp4").isThreat) // empty zip
        assertTrue(engine.inspectMagicBytes(byteArrayOf(0x50, 0x4B, 0x07, 0x08), "mp4").isThreat) // spanned zip
        assertTrue("Fallback .bin disguised executable must still be flagged for MZ/APK/ELF", engine.inspectMagicBytes(byteArrayOf(0x4D, 0x5A, 0x90.toByte(), 0x00), "bin").isThreat)
    }

    @Test
    fun testCrashVault_RedactsQueryWithoutSlashCredentialsHeadersAndCapsSize() {
        val raw = "GET https://api.example.com?token=SECRET123#fragX and https://user:pass@host.example/a/b ftp://u:p@ftp.example/x X-Slicer-Key: mykey999 Authorization: Bearer eyJhbGciOiJI"
        val sanitized = CrashVault.sanitizeCrashLog(raw)
        assertFalse("Query secret without slash leaked: $sanitized", sanitized.contains("SECRET123"))
        assertFalse("Fragment leaked: $sanitized", sanitized.contains("fragX"))
        assertFalse("Basic auth leaked: $sanitized", sanitized.contains("user:pass"))
        assertFalse("FTP credentials leaked: $sanitized", sanitized.contains("ftp.example/x"))
        assertFalse("X-Slicer-Key leaked: $sanitized", sanitized.contains("mykey999"))
        assertFalse("Bearer token leaked: $sanitized", sanitized.contains("eyJhbGciOiJI"))

        val vault = CrashVault(testContext)
        val bigMsg = "E".repeat(40 * 1024)
        repeat(10) { vault.recordCrash(Thread.currentThread(), RuntimeException(bigMsg)) }
        val logFile = File(testContext.noBackupFilesDir, CrashVault.CRASH_LOG_FILE)
        assertTrue("Crash log must be bounded in size, was ${logFile.length()} bytes", logFile.length() <= 256 * 1024L)
    }

    @Test
    fun testCloudThreatScanner_EscapesControlCharsEncodesApiKeyAndRespectsCancellation() = runBlocking {
        var recordedBody = ""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                recordedBody = request.body.readUtf8()
                if (request.path?.contains("slow") == true) {
                    Thread.sleep(2000)
                }
                return MockResponse().setResponseCode(200).setBody("""{"matches":[]}""")
            }
        }

        val scanner = CloudThreatScanner(
            okHttpClient = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build(),
            apiKeyProvider = { "key with spaces&x=1" },
            apiEndpointOverride = server.url("/find").toString()
        )
        scanner.checkUrlReputation("https://example.com/a\u0007b\u0008c\u000Cd")
        assertFalse("Raw control char 0x07 must be JSON-escaped", recordedBody.contains('\u0007'))
        assertFalse("Raw control char 0x08 must be JSON-escaped", recordedBody.contains('\u0008'))
        assertFalse("Raw control char 0x0C must be JSON-escaped", recordedBody.contains('\u000C'))

        val slowScanner = CloudThreatScanner(
            okHttpClient = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build(),
            apiKeyProvider = { "k" },
            apiEndpointOverride = server.url("/slow").toString()
        )
        val t0 = System.currentTimeMillis()
        val job = async { slowScanner.checkUrlReputation("https://example.com/slow") }
        delay(100)
        job.cancel()
        runCatching { job.await() }
        val elapsed = System.currentTimeMillis() - t0
        assertTrue("Cancelled CloudThreatScanner call must cancel promptly, took ${elapsed}ms", elapsed < 1000L)
    }

    @Test
    fun testSlicerPreferences_WorkerScriptMatchesHardenedSource() {
        val workerJs = File("cloud-slicer/worker.js").takeIf { it.exists() }
            ?: File("../cloud-slicer/worker.js")
        assertTrue("cloud-slicer/worker.js must exist", workerJs.exists())
        assertTrue(
            "Embedded WORKER_SCRIPT_SOURCE must include auth-before-DoH hardening",
            SlicerPreferences.WORKER_SCRIPT_SOURCE.contains("Authenticate BEFORE parsing target URL")
        )
    }

    @Test
    fun testRootDetector_EmptyPathEntryAndBenignLibsurfaceflingerDoNotFalsePositive() {
        assertFalse("Benign library libsurfaceflinger.so must not match libsu", RootDetector.containsSuspiciousMapsEntry("7f0000-7f1000 r-xp /system/lib64/libsurfaceflinger.so"))
        assertTrue("Real libsu artifact must still be detected", RootDetector.containsSuspiciousMapsEntry("7f0000-7f1000 r-xp /data/app/libsu.so"))
        assertFalse("Empty PATH entries must be ignored", RootDetector.isSafePathDir(""))
    }
}
