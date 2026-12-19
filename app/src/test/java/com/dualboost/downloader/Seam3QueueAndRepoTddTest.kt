package com.dualboost.downloader

import com.dualboost.downloader.data.DownloadChannelMode
import com.dualboost.downloader.data.DownloadHistoryItem
import com.dualboost.downloader.data.DownloadHistoryRepository
import com.dualboost.downloader.data.DownloadQueueRepository
import com.dualboost.downloader.data.DownloadRepository
import com.dualboost.downloader.data.DownloadState
import com.dualboost.downloader.data.QueueItem
import com.dualboost.downloader.data.QueueItemStatus
import com.dualboost.downloader.data.QueuePhase
import com.dualboost.downloader.data.WorkerTestStatus
import com.dualboost.downloader.data.formatSpeed
import com.dualboost.downloader.data.formatSpeedComponents
import com.dualboost.downloader.engine.QueueCoordinator
import com.dualboost.downloader.engine.QueueDownloadDispatcher
import com.dualboost.downloader.network.CellularGeneration
import com.dualboost.downloader.network.NetworkProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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

@OptIn(ExperimentalCoroutinesApi::class)
class Seam3QueueAndRepoTddTest {

    private lateinit var tempDir: File
    private lateinit var testContext: DummyTestContext
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        tempDir = File("build/test-seam3-${System.currentTimeMillis()}").apply { mkdirs() }
        testContext = DummyTestContext(tempDir)
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    private class FakeDispatcher : QueueDownloadDispatcher {
        val state = MutableStateFlow<DownloadState>(DownloadState.Idle)
        override val downloadState: StateFlow<DownloadState> = state
        val startedUrls = mutableListOf<String>()
        var pauseCalls = 0
        override fun startDownload(url: String, forceSequentialMode: Boolean?) {
            startedUrls.add(url)
        }
        override fun pauseDownload() {
            pauseCalls++
        }
    }

    private class FakeNetProvider : NetworkProvider {
        val cellGen = MutableStateFlow(CellularGeneration.FOUR_G)
        override val isWifiAvailable: StateFlow<Boolean> = MutableStateFlow(true)
        override val isCellularAvailable: StateFlow<Boolean> = MutableStateFlow(true)
        override val cellularGeneration: StateFlow<CellularGeneration> = cellGen
        override fun getWifiClient(): OkHttpClient = OkHttpClient()
        override fun getCellularClient(): OkHttpClient = OkHttpClient()
        override fun getDefaultClient(): OkHttpClient = OkHttpClient.Builder().readTimeout(10, TimeUnit.SECONDS).build()
    }

    @Test
    fun testHistoryItemAndQueueItem_JsonRoundTripPreservesEscapesWhitespaceNullLiteralAndRejectsEmptyObject() {
        val hist = DownloadHistoryItem(
            id = "h1",
            fileName = "  C:\\new\\test.zip  ",
            filePath = "C:\\new\\test.zip",
            fileSize = 10L,
            sha256Checksum = "null",
            averageSpeedMBps = Double.NaN,
            timestamp = 1234L
        )
        val histJson = hist.toJsonString()
        assertFalse("NaN must never be emitted as raw JSON", histJson.contains("NaN"))
        val parsedHist = DownloadHistoryItem.fromJsonString(histJson)
        assertNotNull(parsedHist)
        assertEquals("C:\\new\\test.zip", parsedHist!!.filePath)
        assertEquals("  C:\\new\\test.zip  ", parsedHist.fileName)
        assertEquals("null", parsedHist.sha256Checksum)
        assertNull("Empty object must return null", DownloadHistoryItem.fromJsonString("{}"))

        val qItem = QueueItem(
            id = "q1",
            url = "https://example.com/a.zip",
            fileName = "  C:\\new\\tab\tfile.zip  ",
            errorMessage = "null",
            progressPercentage = Float.POSITIVE_INFINITY
        )
        val qJson = qItem.toJsonString()
        assertFalse("Infinity must never be emitted as raw JSON", qJson.contains("Infinity"))
        val parsedQ = QueueItem.fromJsonString(qJson)
        assertNotNull(parsedQ)
        assertEquals("  C:\\new\\tab\tfile.zip  ", parsedQ!!.fileName)
        assertEquals("null", parsedQ.errorMessage)
        assertNull("Empty queue object must return null", QueueItem.fromJsonString("{}"))
    }

    @Test
    fun testQueueRepository_DedupsActiveAndPausedPersistsProgressAndAllowsPausedToCompleted() = runTest {
        val queueFile = File(tempDir, "queue.json")
        val repo = DownloadQueueRepository(queueFileOverride = queueFile, ioDispatcher = StandardTestDispatcher(testScheduler))
        val first = QueueItem(id = "id-1", url = "https://example.com/f.bin", fileName = "f.bin")
        repo.enqueueSync(first)
        repo.updateStatusSync("id-1", QueueItemStatus.DOWNLOADING)

        // Duplicate while DOWNLOADING must not create a second record
        repo.enqueueSync(QueueItem(id = "id-2", url = "https://example.com/f.bin", fileName = "f.bin"))
        assertEquals("Must not duplicate actively DOWNLOADING URL", 1, repo.queueItems.value.size)

        // Progress persists across reload
        repo.updateProgressSync("id-1", downloadedBytes = 50L, totalBytes = 100L)
        val reloaded = DownloadQueueRepository(queueFileOverride = queueFile, ioDispatcher = StandardTestDispatcher(testScheduler))
        assertEquals(0.5f, reloaded.queueItems.value.first().progressPercentage, 0.001f)

        // PAUSED -> COMPLETED transition must be allowed (race when pause lands right at completion)
        assertTrue(QueueItemStatus.PAUSED.canTransitionTo(QueueItemStatus.COMPLETED))
        assertTrue(QueueItemStatus.PAUSED.canTransitionTo(QueueItemStatus.THREAT_DETECTED))
    }

    @Test
    fun testHistoryRepository_BlocksInternalStateDirDeletionAndConcurrentWritesKeepAllEntries() = runBlocking {
        val repo = DownloadHistoryRepository(testContext)
        val internalSecret = File(testContext.noBackupFilesDir, "download_queue.json").apply { writeText("keep-me") }
        val rogue = DownloadHistoryItem(
            id = "rogue",
            fileName = "download_queue.json",
            filePath = internalSecret.absolutePath,
            fileSize = internalSecret.length()
        )
        repo.recordDownloadSync(rogue)
        repo.deleteItem("rogue", deleteFileFromDisk = true)
        assertTrue("History delete must NOT remove internal app state files in noBackupFilesDir", internalSecret.exists())

        // Concurrent recordDownload calls must not drop entries
        val jobs = (1..20).map { i ->
            async {
                repo.recordDownload(
                    DownloadHistoryItem(
                        id = "c-$i",
                        fileName = "f$i.bin",
                        filePath = File(tempDir, "f$i.bin").absolutePath,
                        fileSize = i.toLong(),
                        timestamp = i.toLong()
                    )
                )
            }
        }
        jobs.forEach { it.await() }
        delay(200)
        assertEquals("All 20 concurrent history entries must be preserved", 20, repo.historyItems.value.size)
        assertEquals("Entries must be sorted descending by timestamp", 20L, repo.historyItems.value.first().timestamp)
    }

    @Test
    fun testQueueCoordinator_IgnoresUnrelatedFailureUrlAndHandlesStopRestart() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val queueFile = File(tempDir, "coord_queue.json")
        val qRepo = DownloadQueueRepository(queueFileOverride = queueFile, ioDispatcher = dispatcher)
        val fake = FakeDispatcher()
        val coordinator = QueueCoordinator(qRepo, fake, scope)

        val item = QueueItem(id = "q1", url = "https://example.com/item1.bin", fileName = "item1.bin")
        qRepo.enqueueSync(item)
        coordinator.startQueue()
        advanceUntilIdle()
        assertEquals(QueuePhase.Running("q1"), coordinator.queuePhase.value)

        // Unrelated manual download failure must NOT fail q1
        fake.state.value = DownloadState.Failed("manual error", url = "https://other.example/manual.bin")
        advanceUntilIdle()
        assertEquals(QueueItemStatus.DOWNLOADING, qRepo.queueItems.value.first().status)

        // stop() resets queuePhase to Idle so startQueue() can resume cleanly
        coordinator.stop()
        assertEquals(QueuePhase.Idle, coordinator.queuePhase.value)
        assertFalse(coordinator.isQueueActive.value)
    }

    @Test
    fun testDownloadRepository_TracksLiveCellularGenerationAndRethrowsCancellationOnWorkerTest() = runBlocking {
        val netProvider = FakeNetProvider()
        val repo = DownloadRepository(context = testContext, networkProvider = netProvider, isServiceEnabled = false)
        assertEquals(CellularGeneration.FOUR_G, repo.cellularNetworkConfig.value.detectedGeneration)

        netProvider.cellGen.value = CellularGeneration.FIVE_G
        delay(50)
        assertEquals(
            "cellularNetworkConfig.detectedGeneration must update dynamically on 4G->5G handoff",
            CellularGeneration.FIVE_G,
            repo.cellularNetworkConfig.value.detectedGeneration
        )

        server.enqueue(MockResponse().setBodyDelay(2, TimeUnit.SECONDS).setResponseCode(200).setBody("DualBoost Cloud Slicer"))
        val job = async { repo.testWorkerConnectivity(server.url("/").toString(), "") }
        delay(50)
        job.cancel()
        var cancelled = false
        try {
            job.await()
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue("testWorkerConnectivity must propagate CancellationException instead of swallowing it", cancelled)
        assertFalse("Cancelled worker test must not emit Error status", repo.workerTestStatus.value is WorkerTestStatus.Error)
    }

    @Test
    fun testFormatSpeedAndChannelMode_HandlesRoundingBoundaryNaNAndCellularOnlyAtZeroBytes() {
        assertEquals("1.0 MB/s", formatSpeed(0.9999))
        assertEquals(Pair("1.0", "MB/s"), formatSpeedComponents(0.9999f))
        assertEquals("0.0 MB/s", formatSpeed(Double.NaN))
        assertEquals("0.0 MB/s", formatSpeed(Double.POSITIVE_INFINITY))
        assertEquals(Pair("0.0", "MB/s"), formatSpeedComponents(Float.NaN))
        assertEquals(
            DownloadChannelMode.SINGLE_STREAM_CELLULAR,
            DownloadChannelMode.resolve(supportsRanges = false, wifiDownloadedBytes = 0L, cellularDownloadedBytes = 0L, isWifiAvailable = false)
        )
    }
}
