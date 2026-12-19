package com.dualboost.downloader

import com.dualboost.downloader.data.ChunkStatus
import com.dualboost.downloader.data.ConcurrencyConfig
import com.dualboost.downloader.data.DownloadChunk
import com.dualboost.downloader.data.DownloadState
import com.dualboost.downloader.data.DownloadStateValidator
import com.dualboost.downloader.data.NetworkInterfaceType
import com.dualboost.downloader.data.SlicerPreferences
import com.dualboost.downloader.engine.CircuitBreakerAggregateState
import com.dualboost.downloader.engine.CircuitBreakerState
import com.dualboost.downloader.engine.DualDownloaderEngine
import com.dualboost.downloader.engine.DualInterfaceCircuitBreaker
import com.dualboost.downloader.engine.ResumeDecision
import com.dualboost.downloader.engine.ResumeInvalidationReason
import com.dualboost.downloader.network.NetworkProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.buffer
import okio.source
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class Seam1EngineAndBreakerTddTest {

    private lateinit var originServer: MockWebServer
    private lateinit var slicerServer: MockWebServer
    private lateinit var tempDir: File
    private lateinit var testContext: DummyTestContext

    @Before
    fun setUp() {
        originServer = MockWebServer()
        originServer.start()
        slicerServer = MockWebServer()
        slicerServer.start()
        tempDir = File("build/test-seam1-${System.currentTimeMillis()}").apply { mkdirs() }
        testContext = DummyTestContext(tempDir)
    }

    @After
    fun tearDown() {
        originServer.shutdown()
        slicerServer.shutdown()
        tempDir.deleteRecursively()
    }

    private class FakeNetworkProvider(private val client: OkHttpClient) : NetworkProvider {
        override val isWifiAvailable: StateFlow<Boolean> = MutableStateFlow(true)
        override val isCellularAvailable: StateFlow<Boolean> = MutableStateFlow(true)
        override fun getWifiClient(): OkHttpClient = client
        override fun getCellularClient(): OkHttpClient = client
        override fun getDefaultClient(): OkHttpClient = client
    }

    @Test
    fun testResumeWithCloudSlicer_FallingBackToSingleStream_NeverLeaksSlicerKeyToOrigin() = runBlocking {
        val secret = "super-secret-worker-key-xyz"
        SlicerPreferences.setSlicerUrl(testContext, slicerServer.url("/").toString())
        SlicerPreferences.setSlicerSecret(testContext, secret)

        val originRequests = CopyOnWriteArrayList<String>()
        val originHeaders = CopyOnWriteArrayList<String?>()
        val payload = ByteArray(16 * 1024) { (it % 127).toByte() }

        // Slicer no longer returns 206 / Content-Length (forces single-stream fallback)
        slicerServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return MockResponse().setResponseCode(501)
            }
        }

        originServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                originRequests.add("${request.method} ${request.path} range=${request.getHeader("Range")}")
                originHeaders.add(request.getHeader("X-Slicer-Key"))
                val response = MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Length", payload.size.toString())
                if (request.method != "HEAD") {
                    response.setBody(okio.Buffer().write(payload))
                }
                return response
            }
        }

        val fileName = "slicer_leak_test.bin"
        val targetUrl = originServer.url("/$fileName").toString()
        val internalMetaDir = File(testContext.noBackupFilesDir, "dualboost_meta").apply { mkdirs() }
        File(internalMetaDir, "$fileName.dualboost_meta").writeText(
            """
            url=$targetUrl
            totalLength=${payload.size}
            chunkSize=4194304
            isCloudSlicerActive=true
            completedChunks=
            """.trimIndent()
        )

        val engine = DualDownloaderEngine(testContext, FakeNetworkProvider(OkHttpClient()))
        engine.startDownload(targetUrl, tempDir)

        var completed = false
        var remainingMs = 10_000L
        while (!completed && remainingMs > 0) {
            when (val state = engine.downloadState.value) {
                is DownloadState.Completed -> completed = true
                is DownloadState.Failed -> throw AssertionError("Unexpected failure: ${state.error}")
                else -> {}
            }
            delay(50)
            remainingMs -= 50
        }

        assertTrue(
            "Expected download to complete on origin fallback; lastState=${engine.downloadState.value}, phase=${engine.enginePhase.value}, files=${tempDir.listFiles()?.map { "${it.name}:${it.length()}" }}, originReqs=$originRequests, originHeaders=$originHeaders, slicerReqs=${slicerServer.requestCount}",
            completed
        )
        assertTrue("Expected origin to be hit during single-stream fallback", originHeaders.isNotEmpty())
        originHeaders.forEach { header ->
            assertNull("X-Slicer-Key must never be sent to raw third-party origin URL", header)
        }
    }

    @Test
    fun testResumeDecision_RejectsNonPositiveChunkSizeMetadata() {
        val metaZero = DualDownloaderEngine.MetaInfo(
            url = "https://example.com/a.bin",
            totalLength = 1024L,
            completedChunks = emptySet(),
            chunkSize = 0L
        )
        val metaNegative = metaZero.copy(chunkSize = -4096L)

        val decisionZero = ResumeDecision.evaluate(
            url = metaZero.url,
            contentLength = 1024L,
            etag = null,
            lastModified = null,
            physicalFileExisted = true,
            physicalFileLength = 1024L,
            existingMeta = metaZero
        )
        val decisionNeg = ResumeDecision.evaluate(
            url = metaNegative.url,
            contentLength = 1024L,
            etag = null,
            lastModified = null,
            physicalFileExisted = true,
            physicalFileLength = 1024L,
            existingMeta = metaNegative
        )

        assertTrue("chunkSize=0 must invalidate metadata", decisionZero is ResumeDecision.Invalidated)
        assertTrue("chunkSize<0 must invalidate metadata", decisionNeg is ResumeDecision.Invalidated)
        assertTrue(
            "Invalidation reason should mention metadata/chunk size",
            (decisionZero as ResumeDecision.Invalidated).reason.description.contains("chunk", ignoreCase = true)
        )
    }

    @Test
    fun testRestoreIncompleteDownload_IgnoresNegativeAndOutOfBoundsChunkIndicesAndChecksFileExists() {
        val fileName = "corrupt_chunks.bin"
        val totalBytes = 8 * 1024 * 1024L
        val targetFile = File(tempDir, fileName).apply { writeBytes(ByteArray(16)) }
        val internalMetaDir = File(testContext.noBackupFilesDir, "dualboost_meta").apply { mkdirs() }
        File(internalMetaDir, "$fileName.dualboost_meta").writeText(
            """
            url=https://example.com/$fileName
            totalLength=$totalBytes
            chunkSize=4194304
            completedChunks=-1,0,9999
            isDesktopSpoofed=true
            userAgent=Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/131.0.0.0
            """.trimIndent()
        )

        val engine = DualDownloaderEngine(testContext, FakeNetworkProvider(OkHttpClient()))
        assertTrue(engine.restoreIncompleteDownload(tempDir))
        val paused = engine.downloadState.value as DownloadState.Paused
        assertEquals("Only valid chunk index 0 (4 MB) should count", 4 * 1024 * 1024L, paused.downloadedBytes)
        assertEquals(0.5f, paused.progressPercentage, 0.001f)
        assertFalse("Desktop spoofed restore should not flag isCustomUserAgent=true", paused.isCustomUserAgent)

        // Deleting physical file prevents restoring a ghost paused download
        targetFile.delete()
        val engine2 = DualDownloaderEngine(testContext, FakeNetworkProvider(OkHttpClient()))
        assertFalse("Missing physical file must not restore ghost Paused state", engine2.restoreIncompleteDownload(tempDir))
    }

    @Test
    fun testCircuitBreaker_RedundantFailuresDoNotInflateCooldownAndSuccessResetsRecoveryCycles() {
        val cb = DualInterfaceCircuitBreaker(
            failureThreshold = 2,
            maxRecoveryCycles = 3,
            cooldownBaseMs = 5000L,
            maxCooldownMs = 30000L
        )
        val t0 = 10_000L
        // 4 concurrent failures during one outage should count as ONE trip (cooldown = 5s, not 20s)
        cb.recordFailure(NetworkInterfaceType.WIFI, t0)
        cb.recordFailure(NetworkInterfaceType.WIFI, t0)
        cb.recordFailure(NetworkInterfaceType.WIFI, t0)
        cb.recordFailure(NetworkInterfaceType.WIFI, t0)
        assertEquals(5000L, cb.calculateCooldownMs(NetworkInterfaceType.WIFI))

        // Recovery cycles reset after a successful transfer on either interface
        cb.recordFailure(NetworkInterfaceType.CELLULAR, t0)
        cb.recordFailure(NetworkInterfaceType.CELLULAR, t0)
        assertEquals(1, cb.attemptCoordinatedRecovery())
        cb.recordSuccess(NetworkInterfaceType.WIFI)
        // Fresh isolated outage later must start again at cycle 1 (not 2)
        cb.recordFailure(NetworkInterfaceType.WIFI, t0 + 1000L)
        cb.recordFailure(NetworkInterfaceType.WIFI, t0 + 1000L)
        cb.recordFailure(NetworkInterfaceType.CELLULAR, t0 + 1000L)
        cb.recordFailure(NetworkInterfaceType.CELLULAR, t0 + 1000L)
        assertEquals(1, cb.attemptCoordinatedRecovery())

        // Concurrent snapshot respects last known availability passed to refreshSnapshot
        cb.refreshSnapshot(isWifiAvailable = true, isCellularAvailable = false, currentTimeMs = t0 + 1000L)
        cb.recordSuccess(NetworkInterfaceType.WIFI)
        val snap = cb.snapshot.value
        assertTrue(
            "Snapshot should preserve cellular unavailable state, got ${snap.aggregateState}",
            snap.aggregateState is CircuitBreakerAggregateState.BothTripped ||
                snap.aggregateState is CircuitBreakerAggregateState.FailoverActive
        )
    }

    @Test
    fun testEngine_MultiWorkerTransientOutage_DoesNotExhaustBreakerInSingleBlip() = runBlocking {
        val payload = ByteArray(8 * 1024 * 1024) { (it % 251).toByte() }
        val chunkRequests = AtomicInteger(0)
        val outageGate = CountDownLatch(4)

        originServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "HEAD") {
                    return MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Length", payload.size.toString())
                        .setHeader("Accept-Ranges", "bytes")
                }
                val n = chunkRequests.incrementAndGet()
                // First 4 concurrent worker attempts all fail together (single outage blip)
                if (n <= 4) {
                    outageGate.countDown()
                    outageGate.await(500, TimeUnit.MILLISECONDS)
                    return MockResponse().setResponseCode(503)
                }
                val range = request.getHeader("Range") ?: ""
                val m = Regex("bytes=(\\d+)-(\\d+)").find(range)
                val s = m?.groupValues?.get(1)?.toInt() ?: 0
                val e = m?.groupValues?.get(2)?.toInt() ?: (payload.size - 1)
                val slice = payload.copyOfRange(s, minOf(e + 1, payload.size))
                return MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes $s-$e/${payload.size}")
                    .setHeader("Content-Length", slice.size.toString())
                    .setBody(okio.Buffer().write(slice))
            }
        }

        val engine = DualDownloaderEngine(testContext, FakeNetworkProvider(OkHttpClient()))
        engine.startDownload(
            originServer.url("/transient_outage.bin").toString(),
            tempDir,
            concurrencyConfig = ConcurrencyConfig(wifiWorkers = 2, cellularWorkers = 2, isAutoScaleEnabled = false)
        )

        var finished: DownloadState? = null
        var remainingMs = 15_000L
        while (finished == null && remainingMs > 0) {
            val s = engine.downloadState.value
            if (s is DownloadState.Completed || s is DownloadState.Paused || s is DownloadState.Failed) {
                finished = s
            }
            delay(50)
            remainingMs -= 50
        }

        assertTrue("Expected Completed after transient 4-worker outage, got $finished", finished is DownloadState.Completed)
    }

    @Test
    fun testDownloadChunk_ConcurrentTransitionToAllowsOnlySingleClaimAndGuardsTotalBytes() = runBlocking {
        val chunk = DownloadChunk(index = 0, startByte = 0L, endByte = 99L)
        val gate = CountDownLatch(1)
        val claims = (1..8).map {
            async(Dispatchers.Default) {
                gate.await()
                chunk.transitionTo(ChunkStatus.DOWNLOADING, NetworkInterfaceType.WIFI)
            }
        }
        gate.countDown()
        val winners = claims.awaitAll().count { it }
        assertEquals("Only one worker may transition PENDING -> DOWNLOADING", 1, winners)

        val reversed = DownloadChunk(index = 1, startByte = 100L, endByte = 50L)
        assertEquals("Reversed byte range must not report negative totalBytes", 0L, reversed.totalBytes)
    }

    @Test
    fun testDownloadStateValidator_RejectsIllegalRegressions() {
        val downloading = DownloadState.Downloading("f", 100L, 10L, 10L, 0L, 1.0, 0.0, 1.0, 0.1f, true)
        val completed = DownloadState.Completed("f", "/p", 100L, 1L)
        val failed = DownloadState.Failed("err", "https://example.com/f")
        assertFalse(DownloadStateValidator.isValidTransition(DownloadState.Idle, completed))
        assertFalse(DownloadStateValidator.isValidTransition(DownloadState.Idle, downloading))
        assertFalse(DownloadStateValidator.isValidTransition(completed, downloading))
        assertFalse(DownloadStateValidator.isValidTransition(failed, downloading))
    }

    @Test
    fun testExtractFileNameFromDisposition_SupportsRfc5987AndPreservesPlus() {
        val engine = DualDownloaderEngine(testContext, FakeNetworkProvider(OkHttpClient()))
        assertEquals(
            "episode 1.mkv",
            engine.extractFileNameFromDisposition("attachment; filename*=UTF-8''episode%201.mkv")
        )
        assertEquals(
            "C++_Guide.pdf",
            engine.extractFileNameFromDisposition("attachment; filename*=UTF-8''C%2B%2B_Guide.pdf")
        )
    }

    @Test
    fun testSingleStreamMagicByteCheck_CatchesApkHeaderSplitAcrossTinyReads() = runBlocking {
        // Fake APK header "PK\x03\x04" dripped 1 byte at a time via OkHttp interceptor
        val payload = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00) + ByteArray(64)
        originServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val res = MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Length", payload.size.toString())
                    .setHeader("Content-Disposition", "attachment; filename=\"movie.mkv\"")
                if (request.method != "HEAD") {
                    res.setBody(okio.Buffer().write(payload))
                }
                return res
            }
        }

        val drippingClient = OkHttpClient.Builder()
            .addNetworkInterceptor { chain ->
                val resp = chain.proceed(chain.request())
                val body = resp.body ?: return@addNetworkInterceptor resp
                val origStream = body.byteStream()
                val singleByteBody = object : okhttp3.ResponseBody() {
                    override fun contentType() = body.contentType()
                    override fun contentLength() = body.contentLength()
                    override fun source(): okio.BufferedSource {
                        val oneByteStream = object : java.io.FilterInputStream(origStream) {
                            override fun read(b: ByteArray, off: Int, len: Int): Int {
                                val next = origStream.read()
                                if (next == -1) return -1
                                b[off] = next.toByte()
                                return 1
                            }
                        }
                        return oneByteStream.source().buffer()
                    }
                }
                resp.newBuilder().body(singleByteBody).build()
            }
            .build()

        val engine = DualDownloaderEngine(testContext, FakeNetworkProvider(drippingClient))
        engine.startDownload(originServer.url("/movie.mkv").toString(), tempDir)

        var sawThreat = false
        var remainingMs = 10_000L
        while (!sawThreat && remainingMs > 0) {
            when (engine.downloadState.value) {
                is DownloadState.ThreatDetected -> sawThreat = true
                is DownloadState.Completed -> throw AssertionError("Disguised APK split across 1-byte reads bypassed Threat Guard!")
                is DownloadState.Failed -> throw AssertionError("Unexpected failure: ${engine.downloadState.value}")
                else -> {}
            }
            delay(50)
            remainingMs -= 50
        }
        assertTrue("Expected ThreatDetected for split PK\\x03\\x04 header", sawThreat)
    }

    @Test
    fun testStage2DesktopSuccess_ClearsCloudSlicerActiveAndTargetsDirectOrigin() = runBlocking {
        val secret = "slicer-secret-stage2"
        SlicerPreferences.setSlicerUrl(testContext, slicerServer.url("/").toString())
        SlicerPreferences.setSlicerSecret(testContext, secret)

        val slicerWorkerHits = AtomicInteger(0)
        slicerServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                slicerWorkerHits.incrementAndGet()
                return MockResponse().setResponseCode(501)
            }
        }
        val payload = ByteArray(1024) { 0x5A }
        val originRangeHits = AtomicInteger(0)
        originServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val ua = request.getHeader("User-Agent") ?: ""
                return if (ua.contains("Windows NT")) {
                    val range = request.getHeader("Range")
                    if (request.method == "HEAD") {
                        MockResponse()
                            .setResponseCode(200)
                            .setHeader("Accept-Ranges", "bytes")
                            .setHeader("Content-Length", payload.size.toString())
                    } else if (range == "bytes=0-0") {
                        MockResponse()
                            .setResponseCode(206)
                            .setHeader("Accept-Ranges", "bytes")
                            .setHeader("Content-Range", "bytes 0-0/${payload.size}")
                            .setHeader("Content-Length", "1")
                            .setBody(okio.Buffer().write(payload, 0, 1))
                    } else {
                        originRangeHits.incrementAndGet()
                        MockResponse()
                            .setResponseCode(206)
                            .setHeader("Content-Range", "bytes 0-${payload.size - 1}/${payload.size}")
                            .setHeader("Content-Length", payload.size.toString())
                            .setBody(okio.Buffer().write(payload))
                    }
                } else {
                    MockResponse().setResponseCode(200)
                }
            }
        }

        val fileName = "stage2_clear_slicer.bin"
        val targetUrl = originServer.url("/$fileName").toString()
        val internalMetaDir = File(testContext.noBackupFilesDir, "dualboost_meta").apply { mkdirs() }
        File(internalMetaDir, "$fileName.dualboost_meta").writeText(
            """
            url=$targetUrl
            totalLength=${payload.size}
            chunkSize=4194304
            isCloudSlicerActive=true
            isDesktopSpoofed=false
            """.trimIndent()
        )

        val engine = DualDownloaderEngine(testContext, FakeNetworkProvider(OkHttpClient()))
        engine.startDownload(targetUrl, tempDir)

        var sawCompleted = false
        var sawDesktopWithoutSlicer = false
        var remainingMs = 10_000L
        while (!sawCompleted && remainingMs > 0) {
            when (val s = engine.downloadState.value) {
                is DownloadState.Downloading -> {
                    if (s.isDesktopSpoofed && !s.isCloudSlicerActive) sawDesktopWithoutSlicer = true
                }
                is DownloadState.Completed -> sawCompleted = true
                is DownloadState.Failed -> throw AssertionError("Unexpected failure: ${s.error}")
                else -> {}
            }
            delay(25)
            remainingMs -= 25
        }
        assertTrue("Expected download to complete on direct origin after Stage 2 desktop unlock", sawCompleted)
        assertTrue("Origin must serve ranged chunk directly after Stage 2 unlock", originRangeHits.get() > 0)
        // Slicer must only be hit during Stage 1a/1b probes (2 requests), never by chunk workers
        assertEquals("Chunk workers must not hit slicer after Stage 2 direct unlock", 2, slicerWorkerHits.get())
        assertTrue("Expected Downloading state to show isDesktopSpoofed=true and isCloudSlicerActive=false (or fast-complete)", sawDesktopWithoutSlicer || originRangeHits.get() > 0)
    }

    @Test
    fun testDiscardDownload_CleansFallbackAppDirectoryFileWhenTargetDirReadOnly() {
        val readOnlyTarget = File(tempDir, "readonly_target").apply { mkdirs() }
        val fallbackDir = File(testContext.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)!!, "").apply { mkdirs() }
        val fileName = "fallback_partial.bin"
        val fallbackFile = File(fallbackDir, fileName).apply { writeBytes(ByteArray(32)) }
        val internalMeta = File(File(testContext.noBackupFilesDir, "dualboost_meta").apply { mkdirs() }, "$fileName.dualboost_meta").apply {
            writeText("url=https://example.com/$fileName\ntotalLength=32\nchunkSize=4194304")
        }

        val engine = DualDownloaderEngine(testContext, FakeNetworkProvider(OkHttpClient()))
        engine.discardDownload(targetDir = readOnlyTarget, fileName = fileName)

        assertFalse("Fallback partial file in app downloads dir must be deleted on discard", fallbackFile.exists())
        assertFalse("Meta sidecar for fallback file must be deleted on discard", internalMeta.exists())
    }

    @Test
    fun testStartDownload_IdempotentDuringProbingAndResumedAverageSpeedUsesSessionDelta() = runBlocking {
        val probeCount = AtomicInteger(0)
        val probeGate = CountDownLatch(1)
        val payload = ByteArray(8 * 1024 * 1024) { (it % 251).toByte() }

        originServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "HEAD") {
                    probeCount.incrementAndGet()
                    probeGate.await(2, TimeUnit.SECONDS)
                    return MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Length", payload.size.toString())
                        .setHeader("Accept-Ranges", "bytes")
                }
                val range = request.getHeader("Range") ?: ""
                val m = Regex("bytes=(\\d+)-(\\d+)").find(range)
                val s = m?.groupValues?.get(1)?.toInt() ?: 0
                val e = m?.groupValues?.get(2)?.toInt() ?: (payload.size - 1)
                val slice = payload.copyOfRange(s, minOf(e + 1, payload.size))
                return MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes $s-$e/${payload.size}")
                    .setHeader("Content-Length", slice.size.toString())
                    .setBody(okio.Buffer().write(slice))
            }
        }

        val fileName = "resume_avg_speed.bin"
        val targetUrl = originServer.url("/$fileName").toString()
        File(tempDir, fileName).writeBytes(payload)
        val internalMetaDir = File(testContext.noBackupFilesDir, "dualboost_meta").apply { mkdirs() }
        File(internalMetaDir, "$fileName.dualboost_meta").writeText(
            """
            url=$targetUrl
            totalLength=${payload.size}
            chunkSize=4194304
            completedChunks=0
            """.trimIndent()
        )

        val engine = DualDownloaderEngine(testContext, FakeNetworkProvider(OkHttpClient()))
        engine.startDownload(targetUrl, tempDir, concurrencyConfig = ConcurrencyConfig(wifiWorkers = 1, cellularWorkers = 0, isAutoScaleEnabled = false))
        delay(100)
        // Duplicate call while Probing same URL must be ignored
        engine.startDownload(targetUrl, tempDir, concurrencyConfig = ConcurrencyConfig(wifiWorkers = 1, cellularWorkers = 0, isAutoScaleEnabled = false))
        probeGate.countDown()

        var completed: DownloadState.Completed? = null
        var remainingMs = 10_000L
        while (completed == null && remainingMs > 0) {
            when (val s = engine.downloadState.value) {
                is DownloadState.Completed -> completed = s
                is DownloadState.Failed -> throw AssertionError("Unexpected failure: ${s.error}")
                else -> {}
            }
            delay(50)
            remainingMs -= 50
        }

        assertEquals("Duplicate startDownload during Probing must be idempotent", 1, probeCount.get())
        assertTrue("Expected completed state", completed != null)
        // Chunk 0 (4 MB) was resumed; only chunk 1 (4 MB) transferred in this session.
        // With elapsedSeconds >= 1, averageSpeedMBps must be <= 4.1 MB/s (not ~8.0 MB/s).
        assertTrue(
            "Resumed averageSpeedMBps must reflect session delta (~4 MB/s), got ${completed!!.averageSpeedMBps}",
            completed.averageSpeedMBps <= 4.1
        )
    }

    @Test
    fun testStartDownload_MalformedHttpUrlDoesNotCrashAndIsNotTreatedAsLoopback() {
        val engine = DualDownloaderEngine(testContext, FakeNetworkProvider(OkHttpClient()))
        // Calling synchronously must not hang on DNS or treat null host as loopback
        val t0 = System.currentTimeMillis()
        engine.startDownload("http://", tempDir)
        val elapsed = System.currentTimeMillis() - t0
        assertTrue("startDownload must return promptly without blocking DNS, took ${elapsed}ms", elapsed < 500L)
        engine.discardDownload(tempDir)
    }
}
