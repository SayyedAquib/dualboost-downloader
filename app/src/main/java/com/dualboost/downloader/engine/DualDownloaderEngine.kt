package com.dualboost.downloader.engine

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.util.Log
import android.webkit.MimeTypeMap
import com.dualboost.downloader.data.ChunkConfig
import com.dualboost.downloader.data.ChunkSnapshot
import com.dualboost.downloader.data.ChunkStatus
import com.dualboost.downloader.data.ConcurrencyConfig
import com.dualboost.downloader.data.DownloadChunk
import com.dualboost.downloader.data.DownloadState
import com.dualboost.downloader.data.NetworkInterfaceType
import com.dualboost.downloader.data.SlicerPreferences
import com.dualboost.downloader.data.StorageDestination
import com.dualboost.downloader.data.TimeoutConfig
import com.dualboost.downloader.data.UserAgentConfig
import com.dualboost.downloader.data.UserAgentPreset
import com.dualboost.downloader.network.NetworkProvider
import com.dualboost.downloader.security.SecurityPreferences
import com.dualboost.downloader.thermal.ThermalThrottlePolicy
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min

class ThreatDetectedException(
    val threat: com.dualboost.downloader.security.ThreatAssessment,
    val url: String,
    val fileName: String
) : IOException("Threat detected: ${threat.description}")

class DualDownloaderEngine(
    private val context: Context,
    private val networkManager: NetworkProvider,
    historyRepositoryOverride: com.dualboost.downloader.data.DownloadHistoryRepository? = null,
    thermalStatusProviderOverride: com.dualboost.downloader.thermal.ThermalStatusProvider? = null,
    threatEngineOverride: com.dualboost.downloader.security.ThreatDetectionEngine? = null,
    cloudScannerOverride: com.dualboost.downloader.security.CloudThreatScanner? = null
) {
    val historyRepository: com.dualboost.downloader.data.DownloadHistoryRepository by lazy {
        historyRepositoryOverride ?: com.dualboost.downloader.data.DownloadHistoryRepository(context)
    }

    val thermalStatusProvider: com.dualboost.downloader.thermal.ThermalStatusProvider by lazy {
        thermalStatusProviderOverride ?: com.dualboost.downloader.thermal.SystemThermalStatusProvider(context)
    }

    val threatEngine: com.dualboost.downloader.security.ThreatDetectionEngine by lazy {
        threatEngineOverride ?: com.dualboost.downloader.security.ThreatDetectionEngine()
    }

    val cloudScanner: com.dualboost.downloader.security.CloudThreatScanner? = cloudScannerOverride

    private val _downloadState = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val downloadState: StateFlow<DownloadState> = _downloadState.asStateFlow()

    private val _enginePhase = MutableStateFlow(EnginePhase.IDLE)
    val enginePhase: StateFlow<EnginePhase> = _enginePhase.asStateFlow()

    private val _circuitBreakerSnapshot = MutableStateFlow(CircuitBreakerSnapshot())
    val circuitBreakerSnapshot: StateFlow<CircuitBreakerSnapshot> = _circuitBreakerSnapshot.asStateFlow()

    // Explicit state query convenience properties
    val isExecuting: Boolean get() = _enginePhase.value == EnginePhase.EXECUTING
    val isPaused: Boolean get() = _enginePhase.value == EnginePhase.PAUSED
    val isDiscarding: Boolean get() = _enginePhase.value == EnginePhase.DISCARDING

    @Volatile private var downloadJob: Job? = null
    private val sessionGeneration = AtomicLong(0L)
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // Active calls tracking to guarantee instantaneous cancellation upon Pause / Cancel
    private val activeCalls = ConcurrentHashMap.newKeySet<Call>()
    internal val activeCallsCount: Int get() = activeCalls.size
    internal var initialSpeedMBps: Double = 0.0

    internal val workerExecutionCounts = ConcurrentHashMap<String, AtomicInteger>()

    fun getWorkerExecutionCount(interfaceType: NetworkInterfaceType, workerIndex: Int): Int {
        return workerExecutionCounts["${interfaceType.name}_$workerIndex"]?.get() ?: 0
    }

    // Active download tracking for seamless resume and discard
    @Volatile private var currentOutputFile: File? = null
    @Volatile private var currentUrl: String? = null

    private fun registerActiveCall(call: Call): Boolean {
        val isJobAlive = downloadJob?.isActive ?: (_enginePhase.value == EnginePhase.EXECUTING)
        if (_enginePhase.value != EnginePhase.EXECUTING || !isJobAlive) {
            try { call.cancel() } catch (_: Exception) {}
            return false
        }
        activeCalls.add(call)
        val secondJobAlive = downloadJob?.isActive ?: (_enginePhase.value == EnginePhase.EXECUTING)
        if (_enginePhase.value != EnginePhase.EXECUTING || !secondJobAlive) {
            try { call.cancel() } catch (_: Exception) {}
            activeCalls.remove(call)
            return false
        }
        return true
    }

    @Synchronized
    private fun transitionEnginePhase(next: EnginePhase, reason: String): Boolean {
        val current = _enginePhase.value
        if (!current.canTransitionTo(next)) {
            Log.w(TAG, "Blocked invalid EnginePhase transition: $current -> $next ($reason)")
            return false
        }
        _enginePhase.value = next
        return true
    }

    @Synchronized
    private fun setDownloadState(newState: DownloadState) {
        val current = _downloadState.value
        if (!com.dualboost.downloader.data.DownloadStateValidator.isValidTransition(current, newState)) {
            Log.w(TAG, "Prevented invalid state transition: ${current::class.simpleName} -> ${newState::class.simpleName}")
            return
        }
        _downloadState.value = newState
    }

    private fun setDownloadingStateIfActive(generation: Long, state: DownloadState.Downloading) {
        if (sessionGeneration.get() == generation && _enginePhase.value == EnginePhase.EXECUTING) {
            setDownloadState(state)
        }
    }

    private fun setProbingState(stage: ProbeStage, message: String = stage.displayMessage, generation: Long? = null) {
        if ((generation == null || sessionGeneration.get() == generation) && _enginePhase.value == EnginePhase.EXECUTING) {
            setDownloadState(DownloadState.Probing(message = message, stage = stage))
        }
    }

    private val CHUNK_SIZE = 4 * 1024 * 1024L // 4 MB base chunks

    internal fun calculateBatchSize(speedMBps: Double): Int {
        return when {
            speedMBps >= 30.0 -> 4 // 16 MB batched span
            speedMBps >= 15.0 -> 2 // 8 MB batched span
            else -> 1              // 4 MB standard chunk
        }
    }

    internal fun isVideoFile(fileName: String): Boolean = Companion.isVideoFile(fileName)
    internal fun isMp4File(fileName: String): Boolean = Companion.isMp4File(fileName)
    internal fun calculateContiguousPlayableBytes(chunks: List<DownloadChunk>): Long = Companion.calculateContiguousPlayableBytes(chunks)
    internal fun isDownloadPlayable(chunks: List<DownloadChunk>, totalBytes: Long, isMp4: Boolean): Boolean = Companion.isDownloadPlayable(chunks, totalBytes, isMp4)

    internal fun claimSequentialPendingChunks(
        pendingChunks: List<DownloadChunk>,
        maxBatchCount: Int,
        interfaceType: NetworkInterfaceType,
        isSequentialMode: Boolean,
        isMp4: Boolean = false
    ): List<DownloadChunk> = Companion.claimSequentialPendingChunks(pendingChunks, maxBatchCount, interfaceType, isSequentialMode, isMp4)

    internal fun claimContiguousPendingChunks(
        pendingChunks: List<DownloadChunk>,
        maxBatchCount: Int,
        interfaceType: NetworkInterfaceType
    ): List<DownloadChunk> = Companion.claimContiguousPendingChunks(pendingChunks, maxBatchCount, interfaceType)

    internal fun findStragglerCandidate(
        chunks: List<DownloadChunk>,
        currentInterface: NetworkInterfaceType,
        minUnreadBytes: Long = 512 * 1024L
    ): DownloadChunk? {
        return chunks
            .filter { it.status == ChunkStatus.DOWNLOADING && it.assignedNetwork != currentInterface }
            .filter { (it.totalBytes - it.downloadedBytes) >= minUnreadBytes }
            .maxByOrNull { it.totalBytes - it.downloadedBytes }
    }

    internal fun isDirWritable(dir: File): Boolean {
        return try {
            if (!dir.exists()) dir.mkdirs()
            val testFile = File(dir, ".dualboost_perm_${System.currentTimeMillis()}.tmp")
            if (testFile.createNewFile()) {
                testFile.delete()
                true
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    private var currentStorageDestination: StorageDestination = StorageDestination.PRESET_DEFAULT

    fun setStorageDestination(destination: StorageDestination) {
        currentStorageDestination = destination
    }

    fun getStorageDestination(): StorageDestination = currentStorageDestination

    private var chunkConfig: ChunkConfig = ChunkConfig()

    fun setChunkConfig(config: ChunkConfig) {
        this.chunkConfig = config
    }

    fun getChunkConfig(): ChunkConfig = this.chunkConfig

    private var userAgentConfig: UserAgentConfig = UserAgentConfig.DEFAULT

    fun setUserAgentConfig(config: UserAgentConfig) {
        this.userAgentConfig = config
    }

    fun getUserAgentConfig(): UserAgentConfig = this.userAgentConfig

    private var timeoutConfig: TimeoutConfig = TimeoutConfig.DEFAULT

    fun setTimeoutConfig(config: TimeoutConfig) {
        this.timeoutConfig = config
    }

    fun getTimeoutConfig(): TimeoutConfig = this.timeoutConfig

    internal fun resolveEffectiveUserAgent(
        canResume: Boolean,
        existingMeta: MetaInfo?,
        configOverride: UserAgentConfig? = null
    ): String {
        if (canResume && existingMeta != null && !existingMeta.userAgent.isNullOrBlank()) {
            return existingMeta.userAgent
        }
        val config = configOverride ?: this.userAgentConfig
        return config.resolveUserAgentString()
    }

    fun applyConfiguredUserAgentHeaders(
        builder: Request.Builder,
        isDesktop: Boolean = false,
        configOverride: UserAgentConfig? = null,
        explicitUserAgent: String? = null
    ) {
        val config = configOverride ?: this.userAgentConfig
        if (isDesktop || config.isDesktopFastTrack()) {
            val resolvedDesktopUa = if (!isDesktop && config.preset == UserAgentPreset.CUSTOM) {
                explicitUserAgent ?: config.resolveUserAgentString()
            } else {
                UserAgentConfig.DESKTOP_UA
            }
            builder
                .header("User-Agent", resolvedDesktopUa)
                .header("Sec-CH-UA", "\"Google Chrome\";v=\"131\", \"Chromium\";v=\"131\", \"Not_A Brand\";v=\"24\"")
                .header("Sec-CH-UA-Mobile", "?0")
                .header("Sec-CH-UA-Platform", "\"Windows\"")
                .header("Sec-CH-UA-Platform-Version", "\"15.0.0\"")
                .header("Sec-Fetch-Dest", "empty")
                .header("Sec-Fetch-Mode", "cors")
                .header("Sec-Fetch-Site", "same-origin")
                .header("Upgrade-Insecure-Requests", "1")
        } else {
            val ua = explicitUserAgent ?: config.resolveUserAgentString()
            builder.header("User-Agent", ua)
        }
    }

    internal fun resolveEffectiveChunkSize(
        contentLength: Long,
        canResume: Boolean,
        existingMeta: MetaInfo?,
        configOverride: ChunkConfig? = null
    ): Long {
        if (canResume && existingMeta != null) {
            return existingMeta.chunkSize
        }
        val config = configOverride ?: this.chunkConfig
        val isWifi7OrGigabit = networkManager.wifiDetails.value.generation == com.dualboost.downloader.network.WifiGeneration.WIFI_7 ||
                networkManager.wifiDetails.value.linkSpeedMbps >= 1000
        val isWeakOrSpotty = (networkManager.isWifiAvailable.value && networkManager.wifiSignalLevel.value <= 1) ||
                (networkManager.isCellularAvailable.value && networkManager.cellularSignalLevel.value <= 1)

        return config.resolveChunkSize(
            contentLength = contentLength,
            isWifi7OrGigabit = isWifi7OrGigabit,
            isWeakOrSpotty = isWeakOrSpotty
        )
    }

    fun getDefaultDownloadDir(): File {
        return currentStorageDestination.resolveDirectory(context)
    }

    internal fun resolveWritableOutputFile(targetDir: File, initialFileName: String, url: String): File {
        val safeDir = if (isDirWritable(targetDir)) {
            targetDir
        } else {
            val appDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
            if (!appDir.exists()) appDir.mkdirs()
            appDir
        }

        val safeBaseCanonical = safeDir.canonicalPath

        fun findAvailableFile(dir: File): File {
            var candidateName = initialFileName
            var file = File(dir, candidateName)
            val metaFile = getMetaFile(dir, candidateName)
            val existingMeta = readMetaInfo(metaFile)

            // If file exists and matches our own interrupted download for this URL, check if writable and reuse!
            if (file.exists() && existingMeta != null && existingMeta.url == url) {
                try {
                    RandomAccessFile(file, "rw").use { }
                    return file
                } catch (_: Throwable) {
                    // If existing file is locked, fall through to generate unique name
                }
            }

            // If file exists or cannot be opened in "rw" mode, generate non-conflicting unique name: "name (1).ext"
            if (file.exists()) {
                val baseName = initialFileName.substringBeforeLast('.')
                val extension = initialFileName.substringAfterLast('.', "")
                val extSuffix = if (extension.isNotEmpty() && extension != initialFileName) ".$extension" else ""
                // SEC-AUDIT H-5: Cap filename counter to prevent unbounded filesystem scan DoS
                var counter = 1
                while (file.exists() && counter <= 999) {
                    candidateName = "$baseName ($counter)$extSuffix"
                    file = File(dir, candidateName)
                    counter++
                }
                if (file.exists()) {
                    candidateName = "${baseName}_${System.currentTimeMillis()}$extSuffix"
                    file = File(dir, candidateName)
                }
            }
            return file
        }

        var candidate = findAvailableFile(safeDir)

        // Strict canonical path boundary check: prevent path traversal out of safeDir
        try {
            if (!candidate.canonicalPath.startsWith(safeBaseCanonical + File.separator)) {
                val safeFallbackName = "download_${System.currentTimeMillis()}.bin"
                candidate = File(safeDir, safeFallbackName)
            }
        } catch (_: Exception) {
            val safeFallbackName = "download_${System.currentTimeMillis()}.bin"
            candidate = File(safeDir, safeFallbackName)
        }

        // Verify write access to candidate file
        val canWrite = try {
            if (!candidate.exists()) {
                if (candidate.createNewFile()) {
                    candidate.delete()
                    true
                } else {
                    false
                }
            } else {
                RandomAccessFile(candidate, "rw").use { }
                true
            }
        } catch (_: Throwable) {
            false
        }

        if (!canWrite) {
            val fallbackDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
            if (!fallbackDir.exists()) fallbackDir.mkdirs()
            candidate = findAvailableFile(fallbackDir)
            try {
                if (!candidate.canonicalPath.startsWith(fallbackDir.canonicalPath + File.separator)) {
                    val safeFallbackName = "download_${System.currentTimeMillis()}.bin"
                    candidate = File(fallbackDir, safeFallbackName)
                }
            } catch (_: Exception) {
                val safeFallbackName = "download_${System.currentTimeMillis()}.bin"
                candidate = File(fallbackDir, safeFallbackName)
            }
        }

        return candidate
    }

    internal fun getInternalMetaDir(): File {
        val base = context.noBackupFilesDir ?: context.filesDir
        val dir = File(base, "dualboost_meta")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    internal fun getMetaFile(targetDir: File, fileName: String): File {
        val internalDir = getInternalMetaDir()
        val privateMeta = File(internalDir, "$fileName.dualboost_meta")
        val legacyMeta = File(targetDir, "$fileName.dualboost_meta")
        // SEC-AUDIT M-3: Migrate legacy shared meta once, then delete from shared storage
        if (!privateMeta.exists() && legacyMeta.exists()) {
            try {
                legacyMeta.copyTo(privateMeta, overwrite = true)
                legacyMeta.delete()
            } catch (_: Exception) {}
        }
        return privateMeta
    }

    data class MetaInfo(
        val url: String,
        val totalLength: Long,
        val completedChunks: Set<Int>,
        val etag: String? = null,
        val lastModified: String? = null,
        val isDesktopSpoofed: Boolean = false,
        val isCloudSlicerActive: Boolean = false,
        val chunkSize: Long = 4 * 1024 * 1024L,
        val userAgent: String? = null
    )

    internal fun readMetaInfo(metaFile: File): MetaInfo? {
        if (!metaFile.exists()) return null
        return try {
            val lines = metaFile.readLines()
            val metaMap = lines.mapNotNull { line ->
                val parts = line.split("=", limit = 2)
                if (parts.size == 2) parts[0].trim() to parts[1].trim() else null
            }.toMap()

            val savedUrl = metaMap["url"] ?: return null
            val savedTotal = metaMap["totalLength"]?.toLongOrNull() ?: return null
            val savedChunkSize = metaMap["chunkSize"]?.toLongOrNull() ?: (4 * 1024 * 1024L)
            if (savedChunkSize <= 0L) return null
            val chunksStr = metaMap["completedChunks"] ?: ""
            val completed = if (chunksStr.isNotBlank()) {
                chunksStr.split(",").mapNotNull { it.trim().toIntOrNull() }.filter { it >= 0 }.toSet()
            } else emptySet()

            val isDesktop = metaMap["isDesktopSpoofed"]?.toBoolean() ?: false
            val isSlicer = metaMap["isCloudSlicerActive"]?.toBoolean() ?: false
            val savedUserAgent = metaMap["userAgent"]

            MetaInfo(
                url = savedUrl,
                totalLength = savedTotal,
                completedChunks = completed,
                etag = metaMap["etag"],
                lastModified = metaMap["lastModified"],
                isDesktopSpoofed = isDesktop,
                isCloudSlicerActive = isSlicer,
                chunkSize = savedChunkSize,
                userAgent = savedUserAgent
            )
        } catch (_: Exception) {
            null
        }
    }

    internal fun readCompletedChunks(metaFile: File, url: String, totalBytes: Long): Set<Int> {
        val info = readMetaInfo(metaFile) ?: return emptySet()
        return if (info.url == url && info.totalLength == totalBytes) info.completedChunks else emptySet()
    }

    internal fun saveCompletedChunks(
        metaFile: File,
        url: String,
        totalBytes: Long,
        completedIndices: Set<Int>,
        etag: String? = null,
        lastModified: String? = null,
        isDesktopSpoofed: Boolean = false,
        isCloudSlicerActive: Boolean = false,
        chunkSize: Long = CHUNK_SIZE,
        userAgent: String? = null
    ) {
        try {
            val content = buildString {
                appendLine("url=$url")
                appendLine("totalLength=$totalBytes")
                appendLine("chunkSize=$chunkSize")
                if (!etag.isNullOrBlank()) appendLine("etag=$etag")
                if (!lastModified.isNullOrBlank()) appendLine("lastModified=$lastModified")
                appendLine("isDesktopSpoofed=$isDesktopSpoofed")
                appendLine("isCloudSlicerActive=$isCloudSlicerActive")
                if (!userAgent.isNullOrBlank()) appendLine("userAgent=$userAgent")
                appendLine("completedChunks=${completedIndices.sorted().joinToString(",")}")
                appendLine("updatedAt=${System.currentTimeMillis()}")
            }
            val parent = metaFile.parentFile ?: return
            val tempFile = File(parent, "${metaFile.name}.tmp")
            tempFile.writeText(content)
            val renamed = tempFile.renameTo(metaFile)
            if (!renamed) {
                if (metaFile.exists()) metaFile.delete()
                val retryRename = tempFile.renameTo(metaFile)
                if (!retryRename) {
                    tempFile.copyTo(metaFile, overwrite = true)
                    tempFile.delete()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist completed chunks metadata: ${e.message}")
        }
    }

    fun restoreIncompleteDownload(targetDir: File = getDefaultDownloadDir()): Boolean {
        try {
            val candidateDirs = mutableListOf<File>()
            val internalMetaDir = getInternalMetaDir()
            if (internalMetaDir.exists()) candidateDirs.add(internalMetaDir)
            if (targetDir.exists()) candidateDirs.add(targetDir)
            val appDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            if (appDir != null && appDir.exists() && appDir != targetDir) {
                candidateDirs.add(appDir)
            }
            val publicDir = try {
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            } catch (_: Throwable) {
                null
            }
            if (publicDir != null && publicDir.exists() && !candidateDirs.contains(publicDir)) {
                candidateDirs.add(publicDir)
            }
            if (candidateDirs.isEmpty()) return false

            val metaFiles = candidateDirs.flatMap { dir ->
                dir.listFiles { _, name -> name.endsWith(".dualboost_meta") }?.toList() ?: emptyList()
            }
            if (metaFiles.isEmpty()) return false
            val latestMeta = metaFiles.maxByOrNull { it.lastModified() } ?: return false
            val metaInfo = readMetaInfo(latestMeta) ?: return false

            val fileName = latestMeta.name.removeSuffix(".dualboost_meta")
            val appDownloadsDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            val targetFile = listOfNotNull(targetDir, appDownloadsDir, publicDir)
                .map { File(it, fileName) }
                .firstOrNull { it.exists() } ?: return false
            val totalBytes = metaInfo.totalLength
            val cSize = metaInfo.chunkSize
            if (cSize <= 0L) return false
            val chunkCount = if (totalBytes > 0L) ((totalBytes + cSize - 1) / cSize).toInt() else 0

            val completedBytes = metaInfo.completedChunks
                .filter { it >= 0 && (chunkCount == 0 || it < chunkCount) }
                .sumOf { chunkIndex ->
                    val start = chunkIndex.toLong() * cSize
                    val end = min(start + cSize - 1, totalBytes - 1)
                    max(0L, (end - start) + 1)
                }
            val progress = if (totalBytes > 0) (completedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f

            currentOutputFile = targetFile
            currentUrl = metaInfo.url

            val nativeUa = UserAgentConfig.buildNativeUserAgent(Build.MODEL ?: "Pixel 9", Build.VERSION.RELEASE ?: "15")
            transitionEnginePhase(EnginePhase.PAUSED, "restoreIncompleteDownload")
            setDownloadState(
                DownloadState.Paused(
                    fileName = fileName,
                    filePath = targetFile.absolutePath,
                    totalBytes = totalBytes,
                    downloadedBytes = completedBytes,
                    progressPercentage = progress,
                    url = metaInfo.url,
                    isDesktopSpoofed = metaInfo.isDesktopSpoofed,
                    isCloudSlicerActive = metaInfo.isCloudSlicerActive,
                    isCustomUserAgent = (!metaInfo.isDesktopSpoofed && !metaInfo.userAgent.isNullOrBlank() && metaInfo.userAgent != nativeUa),
                    timeoutBadge = timeoutConfig.getBadgeLabel()
                )
            )
            return true
        } catch (_: Exception) {
            return false
        }
    }

    internal fun checkAvailableStorage(targetDir: File, requiredBytes: Long, existingFile: File? = null) {
        if (requiredBytes <= 0) return
        val existingFileSize = if (existingFile != null && existingFile.exists()) existingFile.length() else 0L
        val neededAdditionalBytes = max(0L, requiredBytes - existingFileSize)
        if (neededAdditionalBytes <= 0) return

        val usableBytes = targetDir.usableSpace
        val safetyBuffer = 20 * 1024 * 1024L // 20 MB safety margin
        val isInsufficient = if (usableBytes <= 0) {
            neededAdditionalBytes > 2L * 1024 * 1024 * 1024 * 1024L // 2 TB sanity limit
        } else if (neededAdditionalBytes > Long.MAX_VALUE - safetyBuffer) {
            true // Overflow prevention: required exceeds maximum possible Long
        } else {
            usableBytes < (neededAdditionalBytes + safetyBuffer)
        }

        if (isInsufficient) {
            throw IOException(
                "Insufficient storage: requires ${formatBytes(neededAdditionalBytes)}, available ${formatBytes(usableBytes)}"
            )
        }
    }

    fun startDownload(
        url: String,
        targetDir: File = getDefaultDownloadDir(),
        forceSequentialMode: Boolean? = null,
        allowDangerousBypass: Boolean = false,
        concurrencyConfig: ConcurrencyConfig = ConcurrencyConfig.DEFAULT,
        chunkConfig: ChunkConfig? = null,
        userAgentConfig: UserAgentConfig? = null,
        timeoutConfig: TimeoutConfig? = null
    ) {
        val rawTrimmed = url.trim()
        val parsedHttpUrl = runCatching { rawTrimmed.toHttpUrlOrNull() }.getOrNull()
        val host = parsedHttpUrl?.host?.lowercase(Locale.ROOT)
        // Avoid blocking InetAddress.getByName DNS on the caller thread; only check literal loopback hosts synchronously.
        val isLoopbackOrLocal = host != null && (
            host == "localhost" ||
                host == "127.0.0.1" ||
                host == "::1" ||
                host.startsWith("127.") ||
                host.endsWith(".local")
            )
        val sanitizedUrl = if (host != null && rawTrimmed.startsWith("http://", ignoreCase = true) && !isLoopbackOrLocal) {
            rawTrimmed.replaceFirst("http://", "https://", ignoreCase = true)
        } else {
            rawTrimmed
        }

        val previousState = _downloadState.value
        if ((previousState is DownloadState.Downloading || previousState is DownloadState.Probing || previousState is DownloadState.AutoRecovering) &&
            currentUrl == sanitizedUrl &&
            _enginePhase.value == EnginePhase.EXECUTING
        ) return

        currentUrl = sanitizedUrl
        val myGeneration = sessionGeneration.incrementAndGet()
        val effectiveTimeout = timeoutConfig ?: this.timeoutConfig
        workerExecutionCounts.clear()
        if (_enginePhase.value == EnginePhase.EXECUTING) {
            transitionEnginePhase(EnginePhase.PAUSED, "preemptPreviousDownload")
        } else if (_enginePhase.value == EnginePhase.DISCARDING) {
            transitionEnginePhase(EnginePhase.IDLE, "resetAfterDiscard")
        }
        downloadJob?.cancel()
        activeCalls.forEach { try { it.cancel() } catch (_: Exception) {} }
        activeCalls.clear()
        _circuitBreakerSnapshot.value = CircuitBreakerSnapshot()

        transitionEnginePhase(EnginePhase.EXECUTING, "startDownload")
        downloadJob = scope.launch {
            try {
                networkManager.acquireCellularKeepAlive()
                thermalStatusProvider.startListening()
                executeDownload(myGeneration, sanitizedUrl, targetDir, forceSequentialMode, allowDangerousBypass, concurrencyConfig, chunkConfig, userAgentConfig, timeoutConfig)
            } catch (e: ThreatDetectedException) {
                if (sessionGeneration.get() != myGeneration) return@launch
                Log.w(TAG, "Threat detected during download: ${e.threat.description}")
                discardDownloadInternal(targetDir, e.fileName, incrementGeneration = false)
                setDownloadState(DownloadState.ThreatDetected(e.threat, e.url, e.fileName))
            } catch (e: CancellationException) {
                if (sessionGeneration.get() != myGeneration) return@launch
                if (_enginePhase.value != EnginePhase.DISCARDING) {
                    val lastState = _downloadState.value
                    if (lastState is DownloadState.Downloading) {
                        setDownloadState(DownloadState.Paused(
                            fileName = lastState.fileName,
                            filePath = currentOutputFile?.absolutePath ?: "",
                            totalBytes = lastState.totalBytes,
                            downloadedBytes = lastState.downloadedBytes,
                            progressPercentage = lastState.progressPercentage,
                            url = currentUrl ?: sanitizedUrl,
                            isDesktopSpoofed = lastState.isDesktopSpoofed,
                            isCloudSlicerActive = lastState.isCloudSlicerActive,
                            isCustomUserAgent = lastState.isCustomUserAgent,
                            timeoutBadge = effectiveTimeout.getBadgeLabel()
                        ))
                    } else if (lastState !is DownloadState.Paused && lastState !is DownloadState.Idle) {
                        setDownloadState(DownloadState.Paused(url = currentUrl ?: sanitizedUrl, timeoutBadge = effectiveTimeout.getBadgeLabel()))
                    }
                    transitionEnginePhase(EnginePhase.PAUSED, "downloadJobCancelled")
                    Log.d(TAG, "Download paused/cancelled")
                } else {
                    setDownloadState(DownloadState.Idle)
                    transitionEnginePhase(EnginePhase.IDLE, "downloadJobDiscarded")
                    Log.d(TAG, "Download discarded")
                }
            } catch (e: Exception) {
                if (sessionGeneration.get() != myGeneration) return@launch
                if (_enginePhase.value.isInterrupted || e.message?.contains("Canceled", ignoreCase = true) == true) {
                    Log.d(TAG, "Download paused/cancelled via socket abort")
                    return@launch
                }
                val sanitizedError = sanitizeLogMessage(e.message)
                Log.e(TAG, "Download failed: $sanitizedError")
                val errorMessage = if (e.message?.contains("CLEARTEXT", ignoreCase = true) == true) {
                    "Unencrypted HTTP communication is blocked by security policy. Target server must support HTTPS."
                } else {
                    e.localizedMessage ?: "Unknown error"
                }
                transitionEnginePhase(EnginePhase.IDLE, "downloadFailed")
                setDownloadState(DownloadState.Failed(errorMessage, currentUrl ?: sanitizedUrl))
            } finally {
                if (sessionGeneration.get() == myGeneration) {
                    thermalStatusProvider.stopListening()
                    networkManager.releaseCellularKeepAlive()
                    if (_enginePhase.value == EnginePhase.EXECUTING) {
                        transitionEnginePhase(EnginePhase.IDLE, "downloadCompletedFinally")
                    }
                }
            }
        }
    }

    fun pauseDownload() {
        val lastState = _downloadState.value
        if (_enginePhase.value != EnginePhase.EXECUTING && !lastState.isTransferInProgress) {
            return
        }
        transitionEnginePhase(EnginePhase.PAUSED, "pauseDownload")
        downloadJob?.cancel()
        activeCalls.forEach { call ->
            try {
                call.cancel()
            } catch (_: Exception) {}
        }
        activeCalls.clear()

        if (lastState is DownloadState.Downloading) {
            setDownloadState(DownloadState.Paused(
                fileName = lastState.fileName,
                filePath = currentOutputFile?.absolutePath ?: "",
                totalBytes = lastState.totalBytes,
                downloadedBytes = lastState.downloadedBytes,
                progressPercentage = lastState.progressPercentage,
                url = currentUrl ?: "",
                isDesktopSpoofed = lastState.isDesktopSpoofed,
                isCloudSlicerActive = lastState.isCloudSlicerActive,
                isCustomUserAgent = lastState.isCustomUserAgent,
                timeoutBadge = lastState.timeoutBadge
            ))
        } else if (lastState !is DownloadState.Paused && lastState !is DownloadState.Idle) {
            setDownloadState(DownloadState.Paused(url = currentUrl ?: "", timeoutBadge = timeoutConfig.getBadgeLabel()))
        }
    }

    internal fun isSafeDownloadFile(file: File, safeDir: File): Boolean {
        return try {
            val fileCanonical = file.canonicalPath
            val safeCanonical = safeDir.canonicalPath
            fileCanonical.startsWith(safeCanonical + File.separator)
        } catch (_: Exception) {
            false
        }
    }

    fun discardDownload(targetDir: File = getDefaultDownloadDir(), fileName: String? = null) {
        discardDownloadInternal(targetDir, fileName, incrementGeneration = true)
    }

    private fun getApprovedCleanupRoots(targetDir: File): List<File> {
        return listOfNotNull(
            targetDir,
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
            context.filesDir
        )
    }

    private fun deleteFileAndMetaIfSafe(file: File, safeRoots: List<File>, fallbackDir: File) {
        if (safeRoots.any { isSafeDownloadFile(file, it) }) {
            if (file.exists()) file.delete()
            val meta = getMetaFile(file.parentFile ?: fallbackDir, file.name)
            if (meta.exists()) meta.delete()
            val tmp = File(meta.parentFile ?: (file.parentFile ?: fallbackDir), "${meta.name}.tmp")
            if (tmp.exists()) tmp.delete()
            val internalMeta = File(getInternalMetaDir(), "${file.name}.dualboost_meta")
            if (internalMeta.exists()) internalMeta.delete()
            val internalTmp = File(getInternalMetaDir(), "${file.name}.dualboost_meta.tmp")
            if (internalTmp.exists()) internalTmp.delete()
        }
    }

    private fun discardDownloadInternal(targetDir: File, fileName: String?, incrementGeneration: Boolean) {
        if (incrementGeneration) {
            sessionGeneration.incrementAndGet()
        }
        transitionEnginePhase(EnginePhase.DISCARDING, "discardDownload")
        downloadJob?.cancel()
        activeCalls.forEach { call ->
            try { call.cancel() } catch (_: Exception) {}
        }
        activeCalls.clear()

        val safeRoots = getApprovedCleanupRoots(targetDir)
        val target = currentOutputFile ?: if (fileName != null) File(targetDir, fileName) else null
        try {
            target?.let { file ->
                deleteFileAndMetaIfSafe(file, safeRoots, targetDir)
            }
            if (fileName != null) {
                for (root in safeRoots) {
                    val orphan = File(root, fileName)
                    deleteFileAndMetaIfSafe(orphan, listOf(root), root)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error cleaning files during discardDownload: ${e.message}")
        }
        currentOutputFile = null
        currentUrl = null
        _circuitBreakerSnapshot.value = CircuitBreakerSnapshot()
        transitionEnginePhase(EnginePhase.IDLE, "discardCompleted")
        setDownloadState(DownloadState.Idle)
    }

    fun resetToIdle() {
        if (_downloadState.value.isTerminal) {
            transitionEnginePhase(EnginePhase.IDLE, "resetToIdle")
            setDownloadState(DownloadState.Idle)
        }
    }


    private fun executeProbeWithFallback(request: Request): Response {
        // Try default client first (normally Wi-Fi)
        return try {
            val client = networkManager.getDefaultClient()
            val call = client.newCall(request)
            if (!registerActiveCall(call)) throw CancellationException("Download paused")
            try {
                call.execute()
            } finally {
                activeCalls.remove(call)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "Default probe failed (${sanitizeLogMessage(e.message)}), attempting Cellular fallback...")
            val cellularClient = networkManager.getCellularClient()
            if (cellularClient != null) {
                val call = cellularClient.newCall(request)
                if (!registerActiveCall(call)) throw CancellationException("Download paused")
                try {
                    call.execute()
                } finally {
                    activeCalls.remove(call)
                }
            } else {
                throw e
            }
        }
    }

    private fun inspectProbeResponseHeaders(
        targetUrl: String,
        originalUrl: String,
        response: Response,
        fileName: String
    ) {
        val probeHeaders = mutableMapOf<String, String>()
        for (i in 0 until response.headers.size) {
            probeHeaders[response.headers.name(i)] = response.headers.value(i)
        }
        response.header("Content-Type")?.let { probeHeaders["Content-Type"] = it }
        response.header("Content-Disposition")?.let { probeHeaders["Content-Disposition"] = it }
        val headerAssessment = threatEngine.inspectUrlAndHeaders(targetUrl, probeHeaders, userReportedName = fileName)
        if (headerAssessment.isThreat) {
            throw ThreatDetectedException(headerAssessment, originalUrl, fileName)
        }
    }

    internal fun executeProbeSequence(
        url: String,
        initialFileName: String,
        targetDir: File,
        activeUserAgentConfig: UserAgentConfig,
        shouldInspectThreats: Boolean,
        generation: Long? = null
    ): ProbeResult {
        var currentStage = ProbeStage.INITIAL_HEAD
        setProbingState(currentStage, generation = generation)

        var contentLength: Long = -1L
        var supportsRanges = false
        var etag: String? = null
        var lastModified: String? = null
        var isDesktopSpoofed = false
        var isCloudSlicerActive = false
        var effectiveUrl = url
        var effectiveUserAgent = activeUserAgentConfig.resolveUserAgentString()
        var fileName = initialFileName

        // Check if existing sidecar metadata indicates previous desktop spoofing or cloud slicer
        val initialMetaFile = getMetaFile(targetDir, fileName)
        var existingInitialMeta = readMetaInfo(initialMetaFile)
        if (existingInitialMeta == null) {
            val appDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            if (appDir != null && appDir.exists()) {
                existingInitialMeta = readMetaInfo(getMetaFile(appDir, fileName))
            }
        }
        val forceDesktop = existingInitialMeta?.isDesktopSpoofed == true || activeUserAgentConfig.isDesktopFastTrack()
        if (forceDesktop) {
            isDesktopSpoofed = true
            effectiveUserAgent = UserAgentConfig.DESKTOP_UA
        }
        val forceCloudSlicer = existingInitialMeta?.isCloudSlicerActive == true
        val configuredSlicerUrl = SlicerPreferences.getSlicerUrl(context)
        val configuredSlicerSecret = SlicerPreferences.getSlicerSecret(context)
        if (forceCloudSlicer && configuredSlicerUrl.isNotBlank()) {
            effectiveUrl = SlicerPreferences.buildSlicedUrl(configuredSlicerUrl, url, configuredSlicerSecret)
            isCloudSlicerActive = true
        }

        fun advanceStage(next: ProbeStage): ProbeStage {
            if (!currentStage.canTransitionTo(next)) {
                Log.w(TAG, "Unexpected probe stage jump: $currentStage -> $next")
            }
            currentStage = next
            if (!next.isTerminal) {
                setProbingState(next, generation = generation)
            }
            return next
        }

        // --- STAGE 1a: Standard HEAD Probe ---
        if (_enginePhase.value != EnginePhase.EXECUTING) {
            return ProbeResult(ProbeStage.ABORTED, supportsRanges, contentLength, etag, lastModified, fileName, isDesktopSpoofed, isCloudSlicerActive, effectiveUrl, effectiveUserAgent)
        }
        try {
            val headRequest = if (isCloudSlicerActive) {
                Request.Builder().url(effectiveUrl).head().apply {
                    if (configuredSlicerSecret.isNotBlank()) header("X-Slicer-Key", configuredSlicerSecret)
                }.build()
            } else {
                buildRequest(effectiveUrl, isDesktop = isDesktopSpoofed).head().build()
            }

            executeProbeWithFallback(headRequest).use { response ->
                if (response.isSuccessful) {
                    contentLength = response.header("Content-Length")?.toLongOrNull() ?: -1L
                    val acceptRanges = response.header("Accept-Ranges")
                    supportsRanges = acceptRanges != null && acceptRanges.contains("bytes", ignoreCase = true)
                    response.header("ETag")?.let { etag = it.trim() }
                    response.header("Last-Modified")?.let { lastModified = it.trim() }
                    response.header("Content-Disposition")?.let { disposition ->
                        extractFileNameFromDisposition(disposition)?.let { fileName = it }
                    }

                    if (shouldInspectThreats) {
                        inspectProbeResponseHeaders(effectiveUrl, url, response, fileName)
                    }
                }
            }
        } catch (e: ThreatDetectedException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "HEAD probe failed (${sanitizeLogMessage(e.message)}), falling back to GET range probe")
        }

        val afterHead = ProbeStateMachine.nextAfterHead(
            supportsRanges = supportsRanges,
            contentLength = contentLength,
            forceDesktop = forceDesktop,
            isCloudSlicerActive = isCloudSlicerActive,
            hasSlicerConfigured = configuredSlicerUrl.isNotBlank(),
            isExecuting = _enginePhase.value == EnginePhase.EXECUTING
        )
        if (afterHead.isTerminal) {
            return ProbeResult(advanceStage(afterHead), supportsRanges, contentLength, etag, lastModified, fileName, isDesktopSpoofed, isCloudSlicerActive, effectiveUrl, effectiveUserAgent)
        }

        // --- STAGE 1b: GET Range 0-0 Probe ---
        if (afterHead == ProbeStage.INITIAL_GET_RANGE) {
            advanceStage(ProbeStage.INITIAL_GET_RANGE)
            val rangeProbeRequest = if (isCloudSlicerActive) {
                Request.Builder().url(effectiveUrl).header("Range", "bytes=0-0").apply {
                    if (configuredSlicerSecret.isNotBlank()) header("X-Slicer-Key", configuredSlicerSecret)
                }.build()
            } else {
                buildRequest(effectiveUrl, isDesktop = isDesktopSpoofed)
                    .addHeader("Range", "bytes=0-0")
                    .build()
            }

            try {
                executeProbeWithFallback(rangeProbeRequest).use { response ->
                    if (response.code == 206) {
                        supportsRanges = true
                        val contentRange = response.header("Content-Range")
                        contentRange?.substringAfterLast('/')?.toLongOrNull()?.let {
                            contentLength = it
                        }
                        if (etag == null) response.header("ETag")?.let { etag = it.trim() }
                        if (lastModified == null) response.header("Last-Modified")?.let { lastModified = it.trim() }
                        response.header("Content-Disposition")?.let { disposition ->
                            extractFileNameFromDisposition(disposition)?.let { fileName = it }
                        }
                    } else if (response.code == 200 && contentLength <= 0) {
                        contentLength = response.header("Content-Length")?.toLongOrNull() ?: -1L
                        if (etag == null) response.header("ETag")?.let { etag = it.trim() }
                        if (lastModified == null) response.header("Last-Modified")?.let { lastModified = it.trim() }
                        response.header("Content-Disposition")?.let { disposition ->
                            extractFileNameFromDisposition(disposition)?.let { fileName = it }
                        }
                    }

                    if (shouldInspectThreats && (response.code == 200 || response.code == 206)) {
                        inspectProbeResponseHeaders(effectiveUrl, url, response, fileName)
                    }
                }
            } catch (e: ThreatDetectedException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Initial range probe failed: ${sanitizeLogMessage(e.message)}")
            }
        }

        val afterGetRange = ProbeStateMachine.nextAfterGetRange(
            supportsRanges = supportsRanges,
            contentLength = contentLength,
            forceDesktop = forceDesktop,
            isCloudSlicerActive = isCloudSlicerActive,
            hasSlicerConfigured = configuredSlicerUrl.isNotBlank(),
            isExecuting = _enginePhase.value == EnginePhase.EXECUTING
        )
        if (afterGetRange.isTerminal) {
            return ProbeResult(advanceStage(afterGetRange), supportsRanges, contentLength, etag, lastModified, fileName, isDesktopSpoofed, isCloudSlicerActive, effectiveUrl, effectiveUserAgent)
        }

        // --- STAGE 2: Adaptive Desktop Probe ---
        if (afterGetRange == ProbeStage.DESKTOP_SPOOF) {
            advanceStage(ProbeStage.DESKTOP_SPOOF)
            Log.i(TAG, "Server rejected byte ranges on mobile headers. Triggering Stage 2 probe with Windows 11 Desktop spoofing...")

            var desktopRanges = false
            var desktopLength = contentLength

            try {
                val desktopRangeReq = buildRequest(url, isDesktop = true)
                    .addHeader("Range", "bytes=0-0")
                    .build()

                executeProbeWithFallback(desktopRangeReq).use { response ->
                    if (response.code == 206) {
                        desktopRanges = true
                        val contentRange = response.header("Content-Range")
                        contentRange?.substringAfterLast('/')?.toLongOrNull()?.let {
                            desktopLength = it
                        }
                        if (etag == null) response.header("ETag")?.let { etag = it.trim() }
                        if (lastModified == null) response.header("Last-Modified")?.let { lastModified = it.trim() }
                        response.header("Content-Disposition")?.let { disposition ->
                            extractFileNameFromDisposition(disposition)?.let { fileName = it }
                        }
                    } else if (response.code == 200 && desktopLength <= 0) {
                        desktopLength = response.header("Content-Length")?.toLongOrNull() ?: -1L
                    }
                    if (shouldInspectThreats && (response.code == 200 || response.code == 206)) {
                        inspectProbeResponseHeaders(url, url, response, fileName)
                    }
                }
            } catch (e: ThreatDetectedException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Stage 2 desktop range probe failed: ${sanitizeLogMessage(e.message)}")
            }

            if (!desktopRanges && _enginePhase.value == EnginePhase.EXECUTING) {
                try {
                    val desktopHeadReq = buildRequest(url, isDesktop = true).head().build()
                    executeProbeWithFallback(desktopHeadReq).use { response ->
                        if (response.isSuccessful) {
                            val acceptRanges = response.header("Accept-Ranges")
                            val len = response.header("Content-Length")?.toLongOrNull() ?: -1L
                            if (len > 0) desktopLength = len
                            if (acceptRanges != null && acceptRanges.contains("bytes", ignoreCase = true)) {
                                desktopRanges = true
                            }
                            response.header("ETag")?.let { etag = it.trim() }
                            response.header("Last-Modified")?.let { lastModified = it.trim() }
                            response.header("Content-Disposition")?.let { disposition ->
                                extractFileNameFromDisposition(disposition)?.let { fileName = it }
                            }
                            if (shouldInspectThreats) {
                                inspectProbeResponseHeaders(url, url, response, fileName)
                            }
                        }
                    }
                } catch (e: ThreatDetectedException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Stage 2 desktop HEAD probe failed: ${sanitizeLogMessage(e.message)}")
                }
            }

            if (desktopRanges && desktopLength > 0) {
                Log.i(TAG, "Desktop Browser Spoofing successfully unlocked HTTP 206 byte ranges! ($desktopLength bytes)")
                supportsRanges = true
                contentLength = desktopLength
                isDesktopSpoofed = true
                isCloudSlicerActive = false
                effectiveUrl = url
                effectiveUserAgent = UserAgentConfig.DESKTOP_UA
            } else if (contentLength <= 0 && desktopLength > 0) {
                contentLength = desktopLength
            }
        }

        val afterDesktop = ProbeStateMachine.nextAfterDesktopSpoof(
            supportsRanges = supportsRanges,
            contentLength = contentLength,
            isCloudSlicerActive = isCloudSlicerActive,
            hasSlicerConfigured = configuredSlicerUrl.isNotBlank(),
            isExecuting = _enginePhase.value == EnginePhase.EXECUTING
        )
        if (afterDesktop.isTerminal) {
            return ProbeResult(advanceStage(afterDesktop), supportsRanges, contentLength, etag, lastModified, fileName, isDesktopSpoofed, isCloudSlicerActive, effectiveUrl, effectiveUserAgent)
        }

        // --- STAGE 3: Personal Cloud Slicer Probe ---
        if (afterDesktop == ProbeStage.CLOUD_SLICER && configuredSlicerUrl.isNotBlank()) {
            advanceStage(ProbeStage.CLOUD_SLICER)
            val targetSlicedUrl = SlicerPreferences.buildSlicedUrl(configuredSlicerUrl, url, configuredSlicerSecret)
            Log.i(TAG, "Server rejected direct byte ranges. Triggering Stage 3 probe via Personal Cloud Slicer: ${sanitizeUrlForLog(configuredSlicerUrl)}")

            var slicerRanges = false
            var slicerLength = contentLength

            try {
                val slicerProbeReq = Request.Builder()
                    .url(targetSlicedUrl)
                    .header("Range", "bytes=0-0")
                    .apply {
                        if (configuredSlicerSecret.isNotBlank()) {
                            header("X-Slicer-Key", configuredSlicerSecret)
                        }
                    }
                    .build()

                executeProbeWithFallback(slicerProbeReq).use { response ->
                    if (response.code == 206) {
                        slicerRanges = true
                        val contentRange = response.header("Content-Range")
                        contentRange?.substringAfterLast('/')?.toLongOrNull()?.let {
                            if (it > 0) slicerLength = it
                        }
                        if (slicerLength <= 0) {
                            response.header("Content-Length")?.toLongOrNull()?.let {
                                if (it > 0) slicerLength = it
                            }
                        }
                        if (etag == null) response.header("ETag")?.let { etag = it.trim() }
                        if (lastModified == null) response.header("Last-Modified")?.let { lastModified = it.trim() }
                        response.header("Content-Disposition")?.let { disposition ->
                            extractFileNameFromDisposition(disposition)?.let { fileName = it }
                        }
                        if (shouldInspectThreats) {
                            inspectProbeResponseHeaders(targetSlicedUrl, url, response, fileName)
                        }
                    }
                }
            } catch (e: ThreatDetectedException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Stage 3 Cloud Slicer probe failed: ${sanitizeLogMessage(e.message)}")
            }

            if (slicerRanges && slicerLength > 0) {
                Log.i(TAG, "Personal Cloud Slicer successfully unlocked HTTP 206 byte ranges! ($slicerLength bytes)")
                supportsRanges = true
                contentLength = slicerLength
                isCloudSlicerActive = true
                effectiveUrl = targetSlicedUrl
            }
        }

        val finalStage = ProbeStateMachine.nextAfterCloudSlicer(
            supportsRanges = supportsRanges,
            contentLength = contentLength,
            isExecuting = _enginePhase.value == EnginePhase.EXECUTING
        )
        advanceStage(finalStage)

        return ProbeResult(
            stage = finalStage,
            supportsRanges = supportsRanges,
            contentLength = contentLength,
            etag = etag,
            lastModified = lastModified,
            fileName = fileName,
            isDesktopSpoofed = isDesktopSpoofed,
            isCloudSlicerActive = isCloudSlicerActive,
            effectiveUrl = effectiveUrl,
            effectiveUserAgent = effectiveUserAgent
        )
    }

    private suspend fun executeDownload(
        generation: Long,
        url: String,
        targetDir: File,
        forceSequentialMode: Boolean? = null,
        allowDangerousBypass: Boolean = false,
        concurrencyConfig: ConcurrencyConfig = ConcurrencyConfig.DEFAULT,
        chunkConfigOverride: ChunkConfig? = null,
        userAgentConfigOverride: UserAgentConfig? = null,
        timeoutConfigOverride: TimeoutConfig? = null
    ) {
        val activeTimeoutConfig = timeoutConfigOverride ?: this.timeoutConfig
        val activeUserAgentConfig = userAgentConfigOverride ?: this.userAgentConfig
        val timeoutBadge = activeTimeoutConfig.getBadgeLabel()
        var effectiveUserAgent = activeUserAgentConfig.resolveUserAgentString()
        var fileName = extractFileName(url)
        val shouldInspectThreats = !allowDangerousBypass && SecurityPreferences.isThreatGuardEnabled(context)

        // Pre-flight Threat Assessment
        if (shouldInspectThreats) {
            val preFlightAssessment = threatEngine.inspectUrlAndHeaders(url, emptyMap(), userReportedName = fileName)
            if (preFlightAssessment.isThreat) {
                if (sessionGeneration.get() == generation) {
                    setDownloadState(DownloadState.ThreatDetected(preFlightAssessment, url, fileName))
                }
                return
            }
            if (cloudScanner != null) {
                val cloudAssessment = cloudScanner.checkUrlReputation(url)
                if (sessionGeneration.get() != generation) return
                if (cloudAssessment.isThreat) {
                    setDownloadState(DownloadState.ThreatDetected(cloudAssessment, url, fileName))
                    return
                }
            }
        }

        val probeResult = executeProbeSequence(
            url = url,
            initialFileName = fileName,
            targetDir = targetDir,
            activeUserAgentConfig = activeUserAgentConfig,
            shouldInspectThreats = shouldInspectThreats,
            generation = generation
        )

        if (_enginePhase.value != EnginePhase.EXECUTING || sessionGeneration.get() != generation) return

        val contentLength = probeResult.contentLength
        val supportsRanges = probeResult.supportsRanges
        val etag = probeResult.etag
        val lastModified = probeResult.lastModified
        fileName = probeResult.fileName
        val isDesktopSpoofed = probeResult.isDesktopSpoofed
        val isCloudSlicerActive = probeResult.isCloudSlicerActive
        val effectiveUrl = probeResult.effectiveUrl
        effectiveUserAgent = probeResult.effectiveUserAgent

        val outputFile = resolveWritableOutputFile(targetDir, fileName, url)
        val actualTargetDir = outputFile.parentFile ?: targetDir
        fileName = outputFile.name
        currentOutputFile = outputFile
        currentUrl = url

        val isSequential = forceSequentialMode ?: isVideoFile(fileName)
        val isMp4 = isMp4File(fileName)
        if (isSequential) {
            Log.i(TAG, "Sequential video streaming mode active for: $fileName (isMp4=$isMp4)")
        }

        val metaFile = getMetaFile(actualTargetDir, fileName)
        val startTime = System.currentTimeMillis()
        val cachedSlicerSecret = if (isCloudSlicerActive) SlicerPreferences.getSlicerSecret(context) else ""

        if (!supportsRanges || contentLength <= 0) {
            Log.w(TAG, "Server lacks range support or length is unknown. Falling back to single-stream download.")
            // Direct single-stream fallback hits raw origin url, never the slicer: clear slicer flag & key
            executeSingleStreamDownload(generation, url, outputFile, contentLength, isDesktopSpoofed, isCloudSlicerActive = false, shouldInspectThreats, activeUserAgentConfig, effectiveUserAgent, activeTimeoutConfig, "")
            return
        }

        Log.i(TAG, "Starting dual-network segmented download: size = $contentLength bytes ($fileName)")

        // Pre-flight disk space validation
        checkAvailableStorage(actualTargetDir, contentLength, outputFile)

        // SEC-AUDIT H-2c: Inspect physical file on disk before RandomAccessFile creates/pads it
        val physicalFileExisted = outputFile.exists()
        val physicalFileLength = if (physicalFileExisted) outputFile.length() else 0L

        // Load previously completed chunks via explicit ResumeDecision state machine
        val completedIndices = ConcurrentHashMap.newKeySet<Int>()
        val existingMeta = readMetaInfo(metaFile)
        val resumeDecision = ResumeDecision.evaluate(
            url = url,
            contentLength = contentLength,
            etag = etag,
            lastModified = lastModified,
            physicalFileExisted = physicalFileExisted,
            physicalFileLength = physicalFileLength,
            existingMeta = existingMeta
        )

        if (resumeDecision is ResumeDecision.Invalidated) {
            Log.w(TAG, "Invalidated stale resume metadata (${resumeDecision.reason.description}). Restarting clean.")
            if (resumeDecision.shouldCleanArtifacts) {
                try {
                    if (outputFile.exists()) outputFile.delete()
                    if (metaFile.exists()) metaFile.delete()
                } catch (e: Exception) {
                    Log.w(TAG, "Error cleaning stale non-resumable download: ${e.message}")
                }
            }
        }

        // Pre-allocate or verify file size with RandomAccessFile
        RandomAccessFile(outputFile, "rw").use { raf ->
            if (raf.length() != contentLength) {
                raf.setLength(contentLength)
            }
        }

        val canResume = resumeDecision.canResume
        if (resumeDecision is ResumeDecision.Resumable) {
            completedIndices.addAll(resumeDecision.meta.completedChunks)
            effectiveUserAgent = resolveEffectiveUserAgent(canResume = true, resumeDecision.meta, activeUserAgentConfig)
        }

        val effectiveChunkSize = resolveEffectiveChunkSize(contentLength, canResume, existingMeta, chunkConfigOverride)

        // Divide file into chunks
        val maxSupportedChunks = 1_000_000 // 2 TB at 2MB chunks - prevents OOM from corrupted Content-Length
        val estimatedChunks = (contentLength + effectiveChunkSize - 1) / effectiveChunkSize
        if (estimatedChunks > maxSupportedChunks) {
            throw IOException("Content-Length exceeds maximum supported download limit (2 TB).")
        }

        val chunks = mutableListOf<DownloadChunk>()
        var offset = 0L
        var index = 0
        while (offset < contentLength) {
            val end = min(offset + effectiveChunkSize - 1, contentLength - 1)
            chunks.add(DownloadChunk(index++, offset, end))
            offset = end + 1
        }

        var initialCompletedBytes = 0L
        for (chunk in chunks) {
            if (completedIndices.contains(chunk.index)) {
                chunk.status = ChunkStatus.COMPLETED
                chunk.downloadedBytes = chunk.totalBytes
                initialCompletedBytes += chunk.totalBytes
            }
        }

        val pendingChunks = chunks.toMutableList()
        val queueMutex = Mutex()
        val fileWriteMutex = Mutex()

        val resumedBytes = initialCompletedBytes
        val totalDownloadedBytes = AtomicLong(resumedBytes)
        val wifiDownloadedBytes = AtomicLong(0L)
        val cellularDownloadedBytes = AtomicLong(0L)

        // Immediate initial Downloading state transition
        val initialContiguous = if (isSequential) calculateContiguousPlayableBytes(chunks) else 0L
        val initialPlayable = if (isSequential) isDownloadPlayable(chunks, contentLength, isMp4) else false

        setDownloadingStateIfActive(
            generation,
            DownloadState.Downloading(
                fileName = fileName,
                totalBytes = contentLength,
                downloadedBytes = resumedBytes,
                wifiDownloadedBytes = 0L,
                cellularDownloadedBytes = 0L,
                wifiSpeedMBps = 0.0,
                cellularSpeedMBps = 0.0,
                totalSpeedMBps = 0.0,
                progressPercentage = if (contentLength > 0) (resumedBytes.toFloat() / contentLength.toFloat()).coerceIn(0f, 1f) else 0f,
                supportsRanges = true,
                isDesktopSpoofed = isDesktopSpoofed,
                isCloudSlicerActive = isCloudSlicerActive,
                chunkSnapshots = chunks.map { c ->
                    ChunkSnapshot(
                        index = c.index,
                        progress = (c.downloadedBytes.toFloat() / c.totalBytes.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f),
                        networkType = c.assignedNetwork,
                        status = c.status
                    )
                },
                estimatedSecondsRemaining = null,
                resumedBytes = resumedBytes,
                isSequentialMode = isSequential,
                contiguousPlayableBytes = initialContiguous,
                isPlayable = initialPlayable,
                filePath = outputFile.absolutePath,
                contentUriString = null,
                chunkSize = effectiveChunkSize,
                isCustomUserAgent = (activeUserAgentConfig.preset != UserAgentPreset.NATIVE && !isDesktopSpoofed),
                timeoutBadge = timeoutBadge
            )
        )


        // Interface Circuit-Breaker explicit state coordinator
        val circuitBreaker = DualInterfaceCircuitBreaker()
        _circuitBreakerSnapshot.value = circuitBreaker.snapshot.value

        // Speed calculation meters (atomic refs for safe cross-thread visibility between monitorJob and workers)
        var lastWifiBytes = 0L
        var lastCellularBytes = 0L
        var lastSampleTime = System.currentTimeMillis()
        val wifiSpeedMBpsRef = java.util.concurrent.atomic.AtomicReference(0.0)
        val cellularSpeedMBpsRef = java.util.concurrent.atomic.AtomicReference(0.0)

        // Use coroutineScope so all workers & monitor are direct children of downloadJob
        coroutineScope {
            // Real-time telemetry monitor
            val monitorJob = launch {
                while (isActive) {
                    delay(500)
                    val now = System.currentTimeMillis()
                    val deltaSec = max((now - lastSampleTime) / 1000.0, 0.001)

                    val currentWifi = wifiDownloadedBytes.get()
                    val currentCell = cellularDownloadedBytes.get()

                    val wifiSpd = (currentWifi - lastWifiBytes).toDouble() / (deltaSec * (1024.0 * 1024.0))
                    val cellSpd = (currentCell - lastCellularBytes).toDouble() / (deltaSec * (1024.0 * 1024.0))
                    wifiSpeedMBpsRef.set(wifiSpd)
                    cellularSpeedMBpsRef.set(cellSpd)

                    lastWifiBytes = currentWifi
                    lastCellularBytes = currentCell
                    lastSampleTime = now

                    val downloaded = totalDownloadedBytes.get()
                    val progress = if (contentLength > 0) (downloaded.toFloat() / contentLength.toFloat()).coerceIn(0f, 1f) else 0f
                    val totalSpeed = max(0.0, wifiSpd + cellSpd)
                    val etaSeconds = if (contentLength > 0 && totalSpeed > 0.05) {
                        val remainingBytes = max(0L, contentLength - downloaded)
                        (remainingBytes / (totalSpeed * 1024.0 * 1024.0)).toLong()
                    } else {
                        null
                    }

                    val snapshots = chunks.map { c: DownloadChunk ->
                        val cTotal = c.totalBytes.coerceAtLeast(1L)
                        ChunkSnapshot(
                            index = c.index,
                            progress = (c.downloadedBytes.toFloat() / cTotal.toFloat()).coerceIn(0f, 1f),
                            networkType = c.assignedNetwork,
                            status = c.status
                        )
                    }

                    val contiguous = if (isSequential) calculateContiguousPlayableBytes(chunks) else 0L
                    val playable = if (isSequential) isDownloadPlayable(chunks, contentLength, isMp4) else false

                    setDownloadingStateIfActive(
                        generation,
                        DownloadState.Downloading(
                            fileName = fileName,
                            totalBytes = contentLength,
                            downloadedBytes = downloaded,
                            wifiDownloadedBytes = currentWifi,
                            cellularDownloadedBytes = currentCell,
                            wifiSpeedMBps = max(0.0, wifiSpd),
                            cellularSpeedMBps = max(0.0, cellSpd),
                            totalSpeedMBps = totalSpeed,
                            progressPercentage = progress,
                            supportsRanges = true,
                            isDesktopSpoofed = isDesktopSpoofed,
                            isCloudSlicerActive = isCloudSlicerActive,
                            chunkSnapshots = snapshots,
                            estimatedSecondsRemaining = etaSeconds,
                            resumedBytes = resumedBytes,
                            isSequentialMode = isSequential,
                            contiguousPlayableBytes = contiguous,
                            isPlayable = playable,
                            filePath = outputFile.absolutePath,
                            contentUriString = null,
                            chunkSize = effectiveChunkSize,
                            isCustomUserAgent = (activeUserAgentConfig.preset != UserAgentPreset.NATIVE && !isDesktopSpoofed),
                            timeoutBadge = timeoutBadge
                        )
                    )
                }
            }

            // Speculative Straggler Tail Hedging function (Slice 3)
            suspend fun hedgeStragglerTail(
                straggler: DownloadChunk,
                interfaceType: NetworkInterfaceType,
                client: OkHttpClient,
                sharedRandomAccessFile: RandomAccessFile
            ) {
                val currentDownloaded = straggler.downloadedBytes
                val tailStart = straggler.startByte + currentDownloaded
                val tailEnd = straggler.endByte
                val expectedTailBytes = (tailEnd - tailStart) + 1
                if (expectedTailBytes <= 0 || straggler.status != ChunkStatus.DOWNLOADING) return

                try {
                    val request = if (isCloudSlicerActive) {
                        Request.Builder()
                            .url(effectiveUrl)
                            .header("Range", "bytes=$tailStart-$tailEnd")
                            .apply {
                                if (cachedSlicerSecret.isNotBlank()) {
                                    header("X-Slicer-Key", cachedSlicerSecret)
                                }
                            }
                            .build()
                    } else {
                        buildRequest(url, isDesktop = isDesktopSpoofed, explicitUserAgent = if (!isDesktopSpoofed) effectiveUserAgent else null)
                            .addHeader("Range", "bytes=$tailStart-$tailEnd")
                            .build()
                    }

                    val call = client.newCall(request)
                    if (!registerActiveCall(call)) return

                    try {
                        call.execute().use { response ->
                            if (response.code == 206 || (response.code == 200 && tailStart == 0L)) {
                                if (response.code == 206) {
                                    val cr = response.header("Content-Range")
                                    if (cr == null || !cr.startsWith("bytes $tailStart-")) return
                                }
                                val body = response.body ?: return
                                val inputStream = body.byteStream()
                                val buffer = ByteArray(64 * 1024)
                                val magicProbe = ByteArray(4)
                                var magicProbeLen = 0
                                var magicChecked = false
                                var bytesRead: Int
                                var streamOffset = tailStart
                                var tailBytesReceived = 0L

                                while (tailBytesReceived < expectedTailBytes && straggler.status == ChunkStatus.DOWNLOADING) {
                                    if (!isActive) break
                                    val remaining = expectedTailBytes - tailBytesReceived
                                    val toRead = min(buffer.size.toLong(), remaining).toInt()
                                    bytesRead = inputStream.read(buffer, 0, toRead)
                                    if (bytesRead == -1) break

                                    if (tailStart == 0L && !magicChecked && shouldInspectThreats) {
                                        val needed = 4 - magicProbeLen
                                        val toCopy = min(needed, bytesRead)
                                        System.arraycopy(buffer, 0, magicProbe, magicProbeLen, toCopy)
                                        magicProbeLen += toCopy
                                        if (magicProbeLen == 4) {
                                            magicChecked = true
                                            val ext = fileName.substringAfterLast('.', "")
                                            val magicAssessment = threatEngine.inspectMagicBytes(magicProbe, ext)
                                            if (magicAssessment.isThreat) {
                                                throw ThreatDetectedException(magicAssessment, url, fileName)
                                            }
                                        }
                                    }

                                    fileWriteMutex.withLock {
                                        if (straggler.status == ChunkStatus.DOWNLOADING) {
                                            sharedRandomAccessFile.seek(streamOffset)
                                            sharedRandomAccessFile.write(buffer, 0, bytesRead)
                                        }
                                    }
                                    val prevHighWater = straggler.startByte + straggler.downloadedBytes
                                    streamOffset += bytesRead
                                    tailBytesReceived += bytesRead
                                    // Avoid double-counting bytes already recorded by the primary worker
                                    val newContribution = (streamOffset - prevHighWater).coerceAtLeast(0L)
                                    if (newContribution > 0L) {
                                        totalDownloadedBytes.addAndGet(newContribution)
                                        if (interfaceType == NetworkInterfaceType.WIFI) {
                                            wifiDownloadedBytes.addAndGet(newContribution)
                                        } else {
                                            cellularDownloadedBytes.addAndGet(newContribution)
                                        }
                                    }
                                }

                                if (tailBytesReceived == expectedTailBytes) {
                                    queueMutex.withLock {
                                        if (straggler.status != ChunkStatus.COMPLETED) {
                                            straggler.transitionTo(ChunkStatus.COMPLETED)
                                            straggler.downloadedBytes = straggler.totalBytes
                                            completedIndices.add(straggler.index)
                                            saveCompletedChunks(metaFile, url, contentLength, completedIndices, etag, lastModified, isDesktopSpoofed, isCloudSlicerActive, effectiveChunkSize, userAgent = effectiveUserAgent)
                                        }
                                    }
                                    Log.d(TAG, "Straggler chunk ${straggler.index} rescued via speculative tail hedging on $interfaceType")
                                }
                            }
                        }
                    } finally {
                        activeCalls.remove(call)
                    }
                } catch (e: ThreatDetectedException) {
                    throw e
                } catch (_: Exception) {}
            }

            // Resilient Worker coroutine function
            suspend fun runWorker(
                interfaceType: NetworkInterfaceType,
                workerIndex: Int,
                clientProvider: () -> OkHttpClient?,
                sharedRandomAccessFile: RandomAccessFile
            ) {
                while (isActive) {
                    // 1. Check if the entire file is already completed or paused due to failure exhaustion
                    if (circuitBreaker.isExhausted()) break
                    val allCompleted = queueMutex.withLock {
                        pendingChunks.all { it.status == ChunkStatus.COMPLETED }
                    }
                    if (allCompleted) break

                    // 2. Check interface circuit-breaker
                    val wifiAvail = networkManager.isWifiAvailable.value
                    val cellAvail = networkManager.isCellularAvailable.value
                    val otherHealthy = if (interfaceType == NetworkInterfaceType.WIFI) {
                        circuitBreaker.isInterfaceCapable(NetworkInterfaceType.CELLULAR) && cellAvail
                    } else {
                        circuitBreaker.isInterfaceCapable(NetworkInterfaceType.WIFI) && wifiAvail
                    }

                    val circuitState = circuitBreaker.evaluateState(interfaceType, otherHealthy)
                    _circuitBreakerSnapshot.value = circuitBreaker.refreshSnapshot(wifiAvail, cellAvail)
                    when (circuitState) {
                        CircuitBreakerState.HEALTHY -> { /* proceed */ }
                        CircuitBreakerState.HALF_OPEN -> {
                            // Only allow primary worker 0 to attempt a single trial probe chunk; secondary workers pause
                            if (workerIndex > 0) {
                                delay(1000)
                                continue
                            }
                        }
                        CircuitBreakerState.TRIPPED -> {
                            delay(1500)
                            continue
                        }
                        CircuitBreakerState.RECOVERING -> {
                            var shouldBreak = false
                            var startedRecovery = false
                            queueMutex.withLock {
                                if (!circuitBreaker.isExhausted()) {
                                    val cycle = circuitBreaker.attemptCoordinatedRecoveryIfStillTripped(wifiAvail, cellAvail)
                                    if (cycle != null) {
                                        startedRecovery = true
                                        if (sessionGeneration.get() == generation && _enginePhase.value == EnginePhase.EXECUTING) {
                                            setDownloadState(DownloadState.AutoRecovering(
                                                message = "Waiting for a steady connection...",
                                                retryAttempt = cycle
                                            ))
                                        }
                                    } else if (circuitBreaker.isExhausted()) {
                                        shouldBreak = true
                                    }
                                } else {
                                    shouldBreak = true
                                }
                            }
                            _circuitBreakerSnapshot.value = circuitBreaker.refreshSnapshot(wifiAvail, cellAvail)
                            if (shouldBreak) break
                            if (startedRecovery) {
                                delay(circuitBreaker.calculateRecoveryBackoffMs())
                            } else {
                                delay(100)
                            }
                            continue
                        }
                        CircuitBreakerState.EXHAUSTED -> break
                    }

                    // Dynamic Thermal Backoff Policy (explicit state machine)
                    val thermalPolicy = ThermalThrottlePolicy.resolve(
                        level = thermalStatusProvider.currentLevel,
                        isWifiAvailable = wifiAvail
                    )
                    if (interfaceType == NetworkInterfaceType.CELLULAR && !thermalPolicy.allowsCellularWorker(workerIndex)) {
                        delay(500)
                        continue
                    }

                    // Auto-Scale Dynamic Expansion (ADR-042): bonus workers beyond base count activate under high throughput & cool thermals
                    val isAutoScaleWorker = if (interfaceType == NetworkInterfaceType.WIFI) {
                        workerIndex >= concurrencyConfig.wifiWorkers
                    } else {
                        workerIndex >= concurrencyConfig.cellularWorkers
                    }

                    if (isAutoScaleWorker) {
                        val aggregateSpeed = wifiSpeedMBpsRef.get() + cellularSpeedMBpsRef.get()
                        if (!concurrencyConfig.isAutoScaleEnabled || aggregateSpeed < 25.0 || !thermalPolicy.allowsAutoScale) {
                            val allDone = queueMutex.withLock { pendingChunks.all { it.status == ChunkStatus.COMPLETED } }
                            if (allDone) break
                            delay(500)
                            continue
                        }
                    }

                    // 3. Dynamic Contiguous Chunk Batching (Slice 2)
                    val currentSpeed = if (interfaceType == NetworkInterfaceType.WIFI) wifiSpeedMBpsRef.get() else cellularSpeedMBpsRef.get()
                    val speed = if (currentSpeed > 0.0) currentSpeed else initialSpeedMBps
                    val batchCount = if (circuitState == CircuitBreakerState.HALF_OPEN) 1 else calculateBatchSize(speed)

                    val chunkBatch: List<DownloadChunk> = queueMutex.withLock {
                        claimSequentialPendingChunks(pendingChunks, batchCount, interfaceType, isSequential, isMp4)
                    }

                    if (chunkBatch.isEmpty()) {
                        val allDone = queueMutex.withLock { pendingChunks.all { it.status == ChunkStatus.COMPLETED } }
                        if (allDone) break

                        // Speculative Straggler Tail Hedging (Slice 3)
                        val straggler: DownloadChunk? = queueMutex.withLock {
                            findStragglerCandidate(pendingChunks, interfaceType)
                        }

                        if (straggler != null) {
                            val client = clientProvider()
                            if (client != null) {
                                hedgeStragglerTail(straggler, interfaceType, client, sharedRandomAccessFile)
                            }
                        } else {
                            delay(200)
                        }
                        continue
                    }

                    val firstChunk = chunkBatch.first()
                    val lastChunk = chunkBatch.last()
                    val batchStart = firstChunk.startByte
                    val batchEnd = lastChunk.endByte
                    val expectedBatchBytes = (batchEnd - batchStart) + 1

                    // 4. Resolve client for this interface (strict interface isolation: no fallback to defaultClient for cellular)
                    val client = clientProvider()
                    if (client == null) {
                        queueMutex.withLock {
                            for (c in chunkBatch) {
                                c.transitionTo(ChunkStatus.PENDING, NetworkInterfaceType.DEFAULT)
                            }
                        }
                        delay(1000)
                        continue
                    }

                    var success = false

                    try {
                        val request = if (isCloudSlicerActive) {
                            Request.Builder()
                                .url(effectiveUrl)
                                .header("Range", "bytes=$batchStart-$batchEnd")
                                .apply {
                                    if (cachedSlicerSecret.isNotBlank()) {
                                        header("X-Slicer-Key", cachedSlicerSecret)
                                    }
                                }
                                .build()
                        } else {
                            buildRequest(url, isDesktop = isDesktopSpoofed, explicitUserAgent = if (!isDesktopSpoofed) effectiveUserAgent else null)
                                .addHeader("Range", "bytes=$batchStart-$batchEnd")
                                .build()
                        }

                        val call = client.newCall(request)
                        if (!registerActiveCall(call)) throw CancellationException("Worker paused")

                        try {
                            call.execute().use { response ->
                                if (response.code == 200 && batchStart > 0L) {
                                    throw IOException("HTTP 200 OK received for non-zero batch ${firstChunk.index}-${lastChunk.index} (offset $batchStart). Origin does not respect Range requests.")
                                }
                                if (response.code == 206 || (response.code == 200 && batchStart == 0L)) {
                                    val body = response.body ?: throw IOException("Empty body for batch ${firstChunk.index}-${lastChunk.index}")
                                    val inputStream = body.byteStream()
                                    val buffer = ByteArray(64 * 1024)
                                    val magicProbe = ByteArray(4)
                                    var magicProbeLen = 0
                                    var magicChecked = false
                                    var bytesRead: Int
                                    var streamOffset = batchStart
                                    var batchBytesReceived = 0L

                                    while (batchBytesReceived < expectedBatchBytes) {
                                        if (!isActive) throw CancellationException("Worker cancelled")
                                        val remaining = expectedBatchBytes - batchBytesReceived
                                        val toRead = min(buffer.size.toLong(), remaining).toInt()
                                        bytesRead = inputStream.read(buffer, 0, toRead)
                                        if (bytesRead == -1) break

                                        if (batchStart == 0L && !magicChecked && shouldInspectThreats) {
                                            val needed = 4 - magicProbeLen
                                            val toCopy = min(needed, bytesRead)
                                            System.arraycopy(buffer, 0, magicProbe, magicProbeLen, toCopy)
                                            magicProbeLen += toCopy
                                            if (magicProbeLen == 4) {
                                                magicChecked = true
                                                val ext = fileName.substringAfterLast('.', "")
                                                val magicAssessment = threatEngine.inspectMagicBytes(magicProbe, ext)
                                                if (magicAssessment.isThreat) {
                                                    throw ThreatDetectedException(magicAssessment, url, fileName)
                                                }
                                            }
                                        }

                                        fileWriteMutex.withLock {
                                            sharedRandomAccessFile.seek(streamOffset)
                                            sharedRandomAccessFile.write(buffer, 0, bytesRead)
                                        }
                                        streamOffset += bytesRead
                                        batchBytesReceived += bytesRead
                                        totalDownloadedBytes.addAndGet(bytesRead.toLong())

                                        for (c in chunkBatch) {
                                            if (streamOffset > c.startByte) {
                                                val chunkProgress = min(c.totalBytes, streamOffset - c.startByte)
                                                c.downloadedBytes = chunkProgress
                                            }
                                        }

                                        if (interfaceType == NetworkInterfaceType.WIFI) {
                                            wifiDownloadedBytes.addAndGet(bytesRead.toLong())
                                        } else {
                                            cellularDownloadedBytes.addAndGet(bytesRead.toLong())
                                        }
                                    }

                                    if (batchBytesReceived == expectedBatchBytes) {
                                        success = true
                                        // Reset circuit breaker on success
                                        circuitBreaker.recordSuccess(interfaceType)
                                    } else {
                                        // Truncated batch! Roll back byte counters
                                        totalDownloadedBytes.addAndGet(-batchBytesReceived)
                                        if (interfaceType == NetworkInterfaceType.WIFI) {
                                            wifiDownloadedBytes.addAndGet(-batchBytesReceived)
                                        } else {
                                            cellularDownloadedBytes.addAndGet(-batchBytesReceived)
                                        }
                                        throw IOException("Batch ${firstChunk.index}-${lastChunk.index} truncated: expected $expectedBatchBytes bytes, got $batchBytesReceived")
                                    }
                                } else {
                                    throw IOException("HTTP ${response.code} on batch ${firstChunk.index}-${lastChunk.index}")
                                }
                            }
                        } finally {
                            activeCalls.remove(call)
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        if (e is ThreatDetectedException) throw e
                        Log.w(TAG, "Batch ${firstChunk.index}-${lastChunk.index} failed on $interfaceType: ${sanitizeLogMessage(e.message)}")
                        circuitBreaker.recordFailure(interfaceType)
                        for (c in chunkBatch) {
                            if (circuitBreaker.recordChunkFailure(c.index, activeTimeoutConfig.effectiveMaxChunkRetries)) {
                                Log.w(TAG, "Chunk ${c.index} exceeded retry limit (${activeTimeoutConfig.effectiveMaxChunkRetries}). Escalating to auto-pause.")
                            }
                        }
                    }

                    queueMutex.withLock {
                        if (success) {
                            workerExecutionCounts.computeIfAbsent("${interfaceType.name}_$workerIndex") { AtomicInteger(0) }.incrementAndGet()
                            for (c in chunkBatch) {
                                c.transitionTo(ChunkStatus.COMPLETED)
                                c.downloadedBytes = c.totalBytes
                                completedIndices.add(c.index)
                            }
                            saveCompletedChunks(metaFile, url, contentLength, completedIndices, etag, lastModified, isDesktopSpoofed, isCloudSlicerActive, effectiveChunkSize, userAgent = effectiveUserAgent)
                        } else {
                            // Return unfinished chunks in the batch to pending queue; never roll back chunks completed by a hedge
                            for (c in chunkBatch) {
                                if (c.status != ChunkStatus.COMPLETED && !completedIndices.contains(c.index)) {
                                    c.transitionTo(ChunkStatus.PENDING, NetworkInterfaceType.DEFAULT)
                                    c.downloadedBytes = 0L
                                }
                            }
                        }
                    }

                    if (!success) {
                        delay(activeTimeoutConfig.effectiveRetryBackoffMs)
                    }
                }
            }

            // Launch parallel coroutine workers as children of this coroutineScope using a single shared RAF
            val sharedRaf = RandomAccessFile(outputFile, "rw")
            try {
                val maxWifiWorkers = if (concurrencyConfig.isAutoScaleEnabled) {
                    (concurrencyConfig.wifiWorkers + 2).coerceAtMost(8)
                } else {
                    concurrencyConfig.wifiWorkers
                }

                val maxCellularWorkers = if (concurrencyConfig.isAutoScaleEnabled) {
                    (concurrencyConfig.cellularWorkers + 2).coerceAtMost(8)
                } else {
                    concurrencyConfig.cellularWorkers
                }

                val workers = mutableListOf<Job>()
                for (i in 0 until maxWifiWorkers) {
                    workers.add(launch { runWorker(NetworkInterfaceType.WIFI, i, { networkManager.getWifiClient() }, sharedRaf) })
                }
                for (i in 0 until maxCellularWorkers) {
                    workers.add(launch { runWorker(NetworkInterfaceType.CELLULAR, i, { networkManager.getCellularClient() }, sharedRaf) })
                }

                workers.joinAll()
            } finally {
                try {
                    sharedRaf.close()
                } catch (_: Exception) {}
            }
            monitorJob.cancel()

            if (circuitBreaker.isExhausted()) {
                _circuitBreakerSnapshot.value = circuitBreaker.refreshSnapshot(
                    networkManager.isWifiAvailable.value,
                    networkManager.isCellularAvailable.value
                )
                saveCompletedChunks(metaFile, url, contentLength, completedIndices, etag, lastModified, isDesktopSpoofed, isCloudSlicerActive, effectiveChunkSize, userAgent = effectiveUserAgent)
                val chunkCount = if (contentLength > 0 && effectiveChunkSize > 0) ((contentLength + effectiveChunkSize - 1) / effectiveChunkSize).toInt() else 0
                val completedBytes = completedIndices
                    .filter { it >= 0 && (chunkCount == 0 || it < chunkCount) }
                    .sumOf { chunkIndex ->
                        val start = chunkIndex.toLong() * effectiveChunkSize
                        val end = min(start + effectiveChunkSize - 1, contentLength - 1)
                        max(0L, (end - start) + 1)
                    }
                val progress = if (contentLength > 0) (completedBytes.toFloat() / contentLength.toFloat()).coerceIn(0f, 1f) else 0f
                transitionEnginePhase(EnginePhase.PAUSED, "circuitBreakerExhausted")
                setDownloadState(DownloadState.Paused(
                    fileName = fileName,
                    filePath = outputFile.absolutePath,
                    totalBytes = contentLength,
                    downloadedBytes = completedBytes,
                    progressPercentage = progress,
                    url = url,
                    isDesktopSpoofed = isDesktopSpoofed,
                    isCloudSlicerActive = isCloudSlicerActive,
                    isCustomUserAgent = (activeUserAgentConfig.preset != UserAgentPreset.NATIVE && !isDesktopSpoofed),
                    timeoutBadge = timeoutBadge
                ))
                return@coroutineScope
            }

            // Verify file integrity
            val allFinished = queueMutex.withLock { pendingChunks.all { it.status == ChunkStatus.COMPLETED } }
            if (!allFinished) {
                throw IOException("Download incomplete: some segments could not be transferred.")
            }
            if (outputFile.length() != contentLength) {
                throw IOException("File length mismatch: expected $contentLength bytes, found ${outputFile.length()} bytes on disk.")
            }
        }

        if (circuitBreaker.isExhausted()) return

        try {
            if (metaFile.exists()) metaFile.delete()
            val tmp = File(metaFile.parentFile ?: actualTargetDir, "${metaFile.name}.tmp")
            if (tmp.exists()) tmp.delete()
            val internalMeta = File(getInternalMetaDir(), "$fileName.dualboost_meta")
            if (internalMeta.exists()) internalMeta.delete()
            val internalTmp = File(getInternalMetaDir(), "$fileName.dualboost_meta.tmp")
            if (internalTmp.exists()) internalTmp.delete()
            val legacyMeta = File(actualTargetDir, "$fileName.dualboost_meta")
            if (legacyMeta.exists()) legacyMeta.delete()
        } catch (e: Exception) {
            Log.w(TAG, "Failed cleaning metadata after download completion: ${e.message}")
        }

        val sha256: String? = null
        val contentUri = exportToMediaStore(outputFile, fileName)
        val elapsedSeconds = max(1L, (System.currentTimeMillis() - startTime) / 1000L)
        val sessionTransferredBytes = max(0L, contentLength - resumedBytes)
        val avgSpeed = if (elapsedSeconds > 0) (sessionTransferredBytes.toDouble() / (1024.0 * 1024.0)) / elapsedSeconds else 0.0
        val isDual = cellularDownloadedBytes.get() > 0 && wifiDownloadedBytes.get() > 0

        val completedState = DownloadState.Completed(
            fileName = fileName,
            filePath = outputFile.absolutePath,
            totalBytes = contentLength,
            durationSeconds = elapsedSeconds,
            contentUriString = contentUri?.toString(),
            sha256Checksum = sha256,
            averageSpeedMBps = avgSpeed,
            isDualChannel = isDual,
            cellularDownloadedBytes = cellularDownloadedBytes.get().coerceAtLeast(0L)
        )
        if (sessionGeneration.get() == generation) {
            setDownloadState(completedState)
        }

        try {
            historyRepository.recordDownload(
                com.dualboost.downloader.data.DownloadHistoryItem(
                    fileName = fileName,
                    filePath = outputFile.absolutePath,
                    contentUriString = contentUri?.toString(),
                    fileSize = contentLength,
                    sha256Checksum = sha256,
                    durationSeconds = elapsedSeconds,
                    averageSpeedMBps = avgSpeed,
                    isDualChannel = isDual
                )
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to record download in history: ${e.message}")
        }
    }

    private suspend fun executeSingleStreamDownload(
        generation: Long,
        url: String,
        outputFile: File,
        totalLength: Long,
        isDesktopSpoofed: Boolean = false,
        isCloudSlicerActive: Boolean = false,
        shouldInspectThreats: Boolean = true,
        userAgentConfigOverride: UserAgentConfig? = null,
        effectiveUserAgent: String? = null,
        timeoutConfigOverride: TimeoutConfig? = null,
        cachedSlicerSecret: String = ""
    ) {
        val activeUserAgentConfig = userAgentConfigOverride ?: this.userAgentConfig
        val activeTimeoutConfig = timeoutConfigOverride ?: this.timeoutConfig
        val resolvedUa = effectiveUserAgent ?: if (!isDesktopSpoofed) activeUserAgentConfig.resolveUserAgentString() else null

        if (totalLength > 0) {
            checkAvailableStorage(outputFile.parentFile ?: getDefaultDownloadDir(), totalLength, outputFile)
        }

        val client = networkManager.getDefaultClient()
        val configuredSlicerHttpUrl = if (isCloudSlicerActive) {
            runCatching { SlicerPreferences.getSlicerUrl(context).toHttpUrlOrNull() }.getOrNull()
        } else null
        val targetHttpUrl = runCatching { url.toHttpUrlOrNull() }.getOrNull()
        val isTargetingSlicer = isCloudSlicerActive &&
            configuredSlicerHttpUrl != null &&
            targetHttpUrl != null &&
            targetHttpUrl.scheme == configuredSlicerHttpUrl.scheme &&
            targetHttpUrl.host.equals(configuredSlicerHttpUrl.host, ignoreCase = true) &&
            targetHttpUrl.port == configuredSlicerHttpUrl.port
        val request = if (isTargetingSlicer) {
            val slicerSecret = cachedSlicerSecret.ifBlank { SlicerPreferences.getSlicerSecret(context) }
            Request.Builder()
                .url(url)
                .apply {
                    if (slicerSecret.isNotBlank()) {
                        header("X-Slicer-Key", slicerSecret)
                    }
                }
                .build()
        } else {
            buildRequest(url, isDesktop = isDesktopSpoofed, explicitUserAgent = resolvedUa).build()
        }
        val call = client.newCall(request)
        if (!registerActiveCall(call)) throw CancellationException("Download paused")

        try {
            call.execute().use { response ->
                if (!response.isSuccessful) throw IOException("Server returned code ${response.code}")
                val body = response.body ?: throw IOException("Empty response body")

                val startTime = System.currentTimeMillis()
                var lastEmitTime = startTime
                var lastBytes = 0L
                var currentSpeedMBps = 0.0

                var totalRead = 0L

                outputFile.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    val magicProbe = ByteArray(4)
                    var magicProbeLen = 0
                    var magicChecked = false
                    var bytesRead: Int

                    val inputStream = body.byteStream()
                    while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                        if (!currentCoroutineContext().isActive) throw CancellationException("Download cancelled")

                        if (!magicChecked && shouldInspectThreats) {
                            val needed = 4 - magicProbeLen
                            val toCopy = min(needed, bytesRead)
                            System.arraycopy(buffer, 0, magicProbe, magicProbeLen, toCopy)
                            magicProbeLen += toCopy
                            if (magicProbeLen == 4) {
                                magicChecked = true
                                val ext = outputFile.name.substringAfterLast('.', "")
                                val magicAssessment = threatEngine.inspectMagicBytes(magicProbe, ext)
                                if (magicAssessment.isThreat) {
                                    throw ThreatDetectedException(magicAssessment, url, outputFile.name)
                                }
                            }
                        }

                        output.write(buffer, 0, bytesRead)
                        totalRead += bytesRead

                        val now = System.currentTimeMillis()
                        val isComplete = (totalLength > 0 && totalRead >= totalLength)
                        if (now - lastEmitTime >= 300 || isComplete) {
                            val deltaSec = max((now - lastEmitTime) / 1000.0, 0.001)
                            currentSpeedMBps = max(0.0, (totalRead - lastBytes).toDouble() / (deltaSec * (1024.0 * 1024.0)))
                            lastEmitTime = now
                            lastBytes = totalRead

                            val isWifi = networkManager.isWifiAvailable.value
                            val progress = if (totalLength > 0) totalRead.toFloat() / totalLength.toFloat() else 0f
                            val eta = if (totalLength > 0 && currentSpeedMBps > 0.05) {
                                val rem = max(0L, totalLength - totalRead)
                                (rem / (currentSpeedMBps * 1024.0 * 1024.0)).toLong()
                            } else {
                                null
                            }

                            val singleSequential = isVideoFile(outputFile.name)
                            val singleThreshold = minOf(PLAYABLE_BUFFER_THRESHOLD_BYTES, maxOf(1024 * 1024L, (totalLength * 0.02).toLong()))
                            val singlePlayable = singleSequential && totalRead >= singleThreshold

                            setDownloadingStateIfActive(
                                generation,
                                DownloadState.Downloading(
                                    fileName = outputFile.name,
                                    totalBytes = totalLength,
                                    downloadedBytes = totalRead,
                                    wifiDownloadedBytes = if (isWifi) totalRead else 0L,
                                    cellularDownloadedBytes = if (isWifi) 0L else totalRead,
                                    wifiSpeedMBps = if (isWifi) currentSpeedMBps else 0.0,
                                    cellularSpeedMBps = if (isWifi) 0.0 else currentSpeedMBps,
                                    totalSpeedMBps = currentSpeedMBps,
                                    progressPercentage = progress,
                                    supportsRanges = false,
                                    isDesktopSpoofed = isDesktopSpoofed,
                                    isCloudSlicerActive = isCloudSlicerActive,
                                    chunkSnapshots = emptyList(),
                                    estimatedSecondsRemaining = eta,
                                    isSequentialMode = singleSequential,
                                    contiguousPlayableBytes = totalRead,
                                    isPlayable = singlePlayable,
                                    filePath = outputFile.absolutePath,
                                    contentUriString = null,
                                    isCustomUserAgent = (activeUserAgentConfig.preset != UserAgentPreset.NATIVE && !isDesktopSpoofed),
                                    timeoutBadge = activeTimeoutConfig.getBadgeLabel()
                                )
                            )
                        }
                    }
                }

                // SEC-AUDIT H-2b: Enforce total stream length verification before completion
                if (totalLength > 0 && totalRead != totalLength) {
                    throw IOException("Single-stream download truncated: expected $totalLength bytes, received $totalRead bytes.")
                }
                if (totalLength > 0 && outputFile.length() != totalLength) {
                    throw IOException("File length mismatch on disk: expected $totalLength bytes, found ${outputFile.length()} bytes.")
                }

                val resolvedTotalBytes = if (totalLength > 0) totalLength else totalRead
                // Ensure Downloading state is emitted even for fast/unknown-length transfers (<300ms)
                // so DownloadStateValidator allows transitioning cleanly to Completed.
                if (sessionGeneration.get() == generation && _downloadState.value !is DownloadState.Downloading) {
                    val isWifi = networkManager.isWifiAvailable.value
                    setDownloadingStateIfActive(
                        generation,
                        DownloadState.Downloading(
                            fileName = outputFile.name,
                            totalBytes = resolvedTotalBytes,
                            downloadedBytes = totalRead,
                            wifiDownloadedBytes = if (isWifi) totalRead else 0L,
                            cellularDownloadedBytes = if (isWifi) 0L else totalRead,
                            wifiSpeedMBps = 0.0,
                            cellularSpeedMBps = 0.0,
                            totalSpeedMBps = 0.0,
                            progressPercentage = if (resolvedTotalBytes > 0) 1f else 0f,
                            supportsRanges = false,
                            isDesktopSpoofed = isDesktopSpoofed,
                            isCloudSlicerActive = isCloudSlicerActive,
                            chunkSnapshots = emptyList(),
                            estimatedSecondsRemaining = null,
                            isSequentialMode = isVideoFile(outputFile.name),
                            contiguousPlayableBytes = totalRead,
                            isPlayable = false,
                            filePath = outputFile.absolutePath,
                            contentUriString = null,
                            isCustomUserAgent = (activeUserAgentConfig.preset != UserAgentPreset.NATIVE && !isDesktopSpoofed),
                            timeoutBadge = activeTimeoutConfig.getBadgeLabel()
                        )
                    )
                }

                val sha256: String? = null
                val contentUri = exportToMediaStore(outputFile, outputFile.name)
                val elapsedSeconds = max(1L, (System.currentTimeMillis() - startTime) / 1000L)
                val avgSpeed = if (elapsedSeconds > 0 && resolvedTotalBytes > 0) (resolvedTotalBytes.toDouble() / (1024.0 * 1024.0)) / elapsedSeconds else 0.0

                val isWifiFinal = networkManager.isWifiAvailable.value
                val completedState = DownloadState.Completed(
                    fileName = outputFile.name,
                    filePath = outputFile.absolutePath,
                    totalBytes = resolvedTotalBytes,
                    durationSeconds = elapsedSeconds,
                    contentUriString = contentUri?.toString(),
                    sha256Checksum = sha256,
                    averageSpeedMBps = avgSpeed,
                    isDualChannel = false,
                    cellularDownloadedBytes = if (isWifiFinal) 0L else totalRead.coerceAtLeast(0L)
                )
                if (sessionGeneration.get() == generation) {
                    setDownloadState(completedState)
                }

                try {
                    historyRepository.recordDownload(
                        com.dualboost.downloader.data.DownloadHistoryItem(
                            fileName = outputFile.name,
                            filePath = outputFile.absolutePath,
                            contentUriString = contentUri?.toString(),
                            fileSize = resolvedTotalBytes,
                            sha256Checksum = sha256,
                            durationSeconds = elapsedSeconds,
                            averageSpeedMBps = avgSpeed,
                            isDualChannel = false
                        )
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to record single-stream download in history: ${e.message}")
                }
            }
        } finally {
            activeCalls.remove(call)
        }
    }

    internal fun computeSha256(file: File): String? {
        if (!file.exists() || file.length() <= 0) return null
        return try {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                var bytesRead: Int
                while (input.read(buffer).also { bytesRead = it } != -1) {
                    digest.update(buffer, 0, bytesRead)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            null
        }
    }

    internal fun buildRequest(url: String, isDesktop: Boolean = false, explicitUserAgent: String? = null): Request.Builder {
        val builder = Request.Builder()
            .url(url)

        applyConfiguredUserAgentHeaders(builder, isDesktop = isDesktop, explicitUserAgent = explicitUserAgent)

        builder
            .header("Accept", "*/*")
            .header("Accept-Encoding", "identity")

        try {
            val parsedUrl = java.net.URL(url)
            val host = parsedUrl.host
            if (!host.isNullOrBlank()) {
                val protocol = parsedUrl.protocol ?: "https"
                builder.header("Referer", "$protocol://$host/")
                builder.header("Origin", "$protocol://$host")
            }
        } catch (_: Exception) {
            // Fallback for non-standard URIs
        }

        return builder
    }

    internal fun extractFileName(url: String): String {
        return try {
            val path = java.net.URL(url).path
            val rawName = path.substringAfterLast('/')
            val decodedName = try {
                java.net.URLDecoder.decode(rawName, "UTF-8")
            } catch (_: Exception) {
                rawName
            }
            val baseName = File(decodedName).name.substringAfterLast('/').substringAfterLast('\\')
            val humanized = baseName.replace("_20", " ")
            val clean = humanized.replace(Regex("[^a-zA-Z0-9._\\-\\s()]"), "_").trim()
            if (clean.isBlank() || clean == "." || clean == ".." || clean == "__down") {
                "speedtest_${System.currentTimeMillis()}.bin"
            } else if (!clean.contains('.')) {
                "$clean.bin"
            } else {
                clean
            }
        } catch (_: Exception) {
            "download_${System.currentTimeMillis()}.bin"
        }
    }

    internal fun extractFileNameFromDisposition(disposition: String): String? {
        // Prefer RFC 5987 filename*=charset'lang'encoded-value
        val extRegex = Regex("filename\\*\\s*=\\s*([^;]+)", RegexOption.IGNORE_CASE)
        val extRaw = extRegex.find(disposition)?.groupValues?.get(1)?.trim()
        val candidateRaw: String? = if (!extRaw.isNullOrBlank()) {
            val cleanedExt = extRaw.removeSurrounding("\"")
            val parts = cleanedExt.split("'", limit = 3)
            if (parts.size == 3) parts[2] else cleanedExt
        } else {
            val filenameTag = "filename="
            val index = disposition.indexOf(filenameTag, ignoreCase = true)
            if (index != -1) {
                var raw = disposition.substring(index + filenameTag.length).trim()
                if (raw.startsWith("\"")) {
                    val endQuote = raw.indexOf('"', 1)
                    raw = if (endQuote != -1) raw.substring(1, endQuote) else raw.substring(1)
                } else {
                    val semi = raw.indexOf(';')
                    if (semi != -1) {
                        raw = raw.substring(0, semi).trim()
                    }
                }
                raw
            } else {
                null
            }
        }

        if (candidateRaw != null) {
            val decoded = try {
                // Preserve literal '+' signs (URLDecoder turns '+' into space)
                java.net.URLDecoder.decode(candidateRaw.replace("+", "%2B"), "UTF-8")
            } catch (_: Exception) {
                candidateRaw
            }
            // Strip any directory traversal components (both / and \)
            val baseName = File(decoded).name.substringAfterLast('/').substringAfterLast('\\')
            val humanized = baseName.replace("_20", " ")
            // Sanitize illegal filename characters (preserve '+')
            val clean = humanized.replace(Regex("[^a-zA-Z0-9._\\-+\\s()]"), "_").trim()
            return if (clean.isNotBlank() && clean != "." && clean != "..") clean else null
        }
        return null
    }

    internal fun sanitizeUrlForLog(url: String): String {
        return try {
            val qIndex = url.indexOf('?')
            if (qIndex != -1) url.substring(0, qIndex) else url
        } catch (_: Exception) {
            "[redacted-url]"
        }
    }

    internal fun sanitizeLogMessage(message: String?): String {
        if (message == null) return ""
        return message.replace(Regex("(https?://[^\\s?]+)\\?[^\\s]*"), "$1?[query-redacted]")
    }

    internal fun formatBytes(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1000) {
            String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0)
        } else {
            String.format(java.util.Locale.US, "%.1f MB", mb)
        }
    }


    internal fun exportToMediaStore(sourceFile: File, fileName: String): Uri? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return try {
                val publicDownloads = try {
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                } catch (_: Throwable) { null }

                val isInPublicDownloads = publicDownloads != null &&
                    try {
                        val pubCanon = publicDownloads.canonicalPath
                        val srcCanon = sourceFile.canonicalPath
                        srcCanon == pubCanon || srcCanon.startsWith(pubCanon + File.separator)
                    } catch (_: Exception) { false }

                if (isInPublicDownloads) {
                    val completableFuture = CompletableFuture<Uri?>()
                    MediaScannerConnection.scanFile(
                        context,
                        arrayOf(sourceFile.absolutePath),
                        arrayOf(getMimeType(fileName))
                    ) { _, uri ->
                        completableFuture.complete(uri)
                    }
                    return try {
                        completableFuture.get(3, TimeUnit.SECONDS)
                    } catch (_: Exception) {
                        null
                    }
                }

                // If in app-specific directory, check if there's enough storage to copy to MediaStore
                val fileSize = sourceFile.length()
                val freeSpace = (publicDownloads ?: context.filesDir).usableSpace
                if (fileSize > 0 && freeSpace < fileSize + 50 * 1024 * 1024L) {
                    Log.w(TAG, "Not enough free space ($freeSpace bytes) to duplicate $fileSize bytes into MediaStore. Retaining in app storage.")
                    return null
                }

                val resolver = context.contentResolver ?: return null
                val contentValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, getMimeType(fileName))
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues) ?: return null
                try {
                    val out = resolver.openOutputStream(uri)
                        ?: throw IOException("ContentResolver returned null OutputStream")
                    out.use { outputStream ->
                        sourceFile.inputStream().use { inputStream ->
                            inputStream.copyTo(outputStream)
                        }
                    }
                    contentValues.clear()
                    contentValues.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    resolver.update(uri, contentValues, null, null)
                } catch (e: Exception) {
                    // Clean up orphaned IS_PENDING MediaStore entry on failure
                    runCatching { resolver.delete(uri, null, null) }
                    throw e
                }

                try {
                    sourceFile.delete()
                } catch (_: Exception) {}

                uri
            } catch (e: Exception) {
                Log.w(TAG, "MediaStore export skipped or failed: ${sanitizeLogMessage(e.message)}")
                null
            }
        }
        return null
    }

    internal fun getMimeType(fileName: String): String {
        val extension = fileName.substringAfterLast('.', "")
        return if (extension.isNotEmpty()) {
            try {
                MimeTypeMap.getSingleton()?.getMimeTypeFromExtension(extension.lowercase()) ?: "application/octet-stream"
            } catch (_: Exception) {
                "application/octet-stream"
            }
        } else {
            "application/octet-stream"
        }
    }

    companion object {
        private const val TAG = "DualDownloaderEngine"
        const val MOBILE_USER_AGENT = "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.6723.107 Mobile Safari/537.36"
        const val DESKTOP_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        val VIDEO_EXTENSIONS = setOf(
            "mp4", "mkv", "webm", "mov", "avi", "ts", "m4v", "flv", "3gp", "wmv"
        )
        const val PLAYABLE_BUFFER_THRESHOLD_BYTES = 24 * 1024 * 1024L // 24 MB lead buffer

        fun isVideoFile(fileName: String): Boolean {
            val cleanName = fileName.substringBefore("?").trim()
            val ext = cleanName.substringAfterLast('.', "").lowercase()
            return ext in VIDEO_EXTENSIONS
        }

        fun isMp4File(fileName: String): Boolean {
            val cleanName = fileName.substringBefore("?").trim().lowercase()
            return cleanName.endsWith(".mp4") || cleanName.endsWith(".mov") || cleanName.endsWith(".m4v")
        }

        fun calculateContiguousPlayableBytes(chunks: List<DownloadChunk>): Long {
            var contiguousBytes = 0L
            for (chunk in chunks.sortedBy { it.index }) {
                if (chunk.status == ChunkStatus.COMPLETED) {
                    contiguousBytes += chunk.totalBytes
                } else {
                    break
                }
            }
            return contiguousBytes
        }

        fun isDownloadPlayable(chunks: List<DownloadChunk>, totalBytes: Long, isMp4: Boolean): Boolean {
            if (chunks.isEmpty() || totalBytes <= 0) return false
            val contiguousBytes = calculateContiguousPlayableBytes(chunks)
            val threshold = if (totalBytes > PLAYABLE_BUFFER_THRESHOLD_BYTES) {
                PLAYABLE_BUFFER_THRESHOLD_BYTES
            } else {
                maxOf(1024 * 1024L, (totalBytes * 0.5).toLong())
            }
            if (contiguousBytes < threshold) return false
            if (isMp4 && chunks.size > 1 && chunks.last().status != ChunkStatus.COMPLETED) {
                return false
            }
            return true
        }

        fun claimSequentialPendingChunks(
            pendingChunks: List<DownloadChunk>,
            maxBatchCount: Int,
            interfaceType: NetworkInterfaceType,
            isSequentialMode: Boolean,
            isMp4: Boolean = false
        ): List<DownloadChunk> {
            if (!isSequentialMode) {
                return claimContiguousPendingChunks(pendingChunks, maxBatchCount, interfaceType)
            }

            // 1. Trailer moov atom priority for MP4 / MOV containers:
            if (isMp4 && pendingChunks.size > 1 && pendingChunks[0].status != ChunkStatus.PENDING) {
                val lastChunk = pendingChunks.last()
                if (lastChunk.status == ChunkStatus.PENDING) {
                    lastChunk.status = ChunkStatus.DOWNLOADING
                    lastChunk.assignedNetwork = interfaceType
                    return listOf(lastChunk)
                }
            }

            // 2. Sequential head progression:
            return claimContiguousPendingChunks(pendingChunks, maxBatchCount, interfaceType)
        }

        fun claimContiguousPendingChunks(
            pendingChunks: List<DownloadChunk>,
            maxBatchCount: Int,
            interfaceType: NetworkInterfaceType
        ): List<DownloadChunk> {
            val firstPendingIndex = pendingChunks.indexOfFirst { it.status == ChunkStatus.PENDING }
            if (firstPendingIndex == -1) return emptyList()

            val batch = mutableListOf<DownloadChunk>()
            var currentIndex = firstPendingIndex
            while (currentIndex < pendingChunks.size && batch.size < maxBatchCount) {
                val chunk = pendingChunks[currentIndex]
                if (chunk.status == ChunkStatus.PENDING) {
                    chunk.status = ChunkStatus.DOWNLOADING
                    chunk.assignedNetwork = interfaceType
                    batch.add(chunk)
                    currentIndex++
                } else {
                    break
                }
            }
            return batch
        }
    }
}
