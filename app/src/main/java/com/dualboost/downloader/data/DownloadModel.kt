package com.dualboost.downloader.data

import com.dualboost.downloader.engine.ProbeStage

enum class NetworkInterfaceType {
    WIFI,
    CELLULAR,
    DEFAULT
}

/**
 * Explicit transport channel mode for active downloads.
 * Replaces UI-side inference from `supportsRanges` and byte counters.
 */
enum class DownloadChannelMode(val displayLabel: String) {
    DUAL_CHANNEL("Combined speed"),
    SINGLE_STREAM_WIFI("Wi-Fi only • Single connection"),
    SINGLE_STREAM_CELLULAR("Mobile data only • Single connection");

    val isDualChannel: Boolean get() = this == DUAL_CHANNEL

    companion object {
        fun resolve(
            supportsRanges: Boolean,
            wifiDownloadedBytes: Long,
            cellularDownloadedBytes: Long,
            isWifiAvailable: Boolean = true
        ): DownloadChannelMode {
            if (supportsRanges) return DUAL_CHANNEL
            if (cellularDownloadedBytes > 0L && wifiDownloadedBytes == 0L) {
                return SINGLE_STREAM_CELLULAR
            }
            if (!isWifiAvailable && wifiDownloadedBytes == 0L) {
                return SINGLE_STREAM_CELLULAR
            }
            return SINGLE_STREAM_WIFI
        }
    }
}

/**
 * Explicit sequential playback readiness state for video transfers.
 */
enum class StreamReadiness {
    DISABLED,
    BUFFERING,
    READY;

    companion object {
        fun resolve(isSequentialMode: Boolean, isPlayable: Boolean): StreamReadiness {
            return when {
                !isSequentialMode -> DISABLED
                isPlayable -> READY
                else -> BUFFERING
            }
        }
    }
}

enum class ChunkStatus {
    PENDING,
    DOWNLOADING,
    COMPLETED,
    FAILED;

    fun canTransitionTo(next: ChunkStatus): Boolean {
        if (this == next) return true
        return when (this) {
            PENDING -> next == DOWNLOADING
            DOWNLOADING -> next == COMPLETED || next == PENDING || next == FAILED
            COMPLETED -> next == PENDING // Controlled batch rollback on connection drop
            FAILED -> next == PENDING || next == DOWNLOADING
        }
    }
}

data class DownloadChunk(
    val index: Int,
    val startByte: Long,
    val endByte: Long,
    @Volatile var status: ChunkStatus = ChunkStatus.PENDING,
    @Volatile var assignedNetwork: NetworkInterfaceType = NetworkInterfaceType.DEFAULT
) {
    val downloadedBytesAtomic = java.util.concurrent.atomic.AtomicLong(0L)

    var downloadedBytes: Long
        get() = downloadedBytesAtomic.get()
        set(value) { downloadedBytesAtomic.set(value) }

    constructor(
        index: Int,
        startByte: Long,
        endByte: Long,
        downloadedBytes: Long,
        status: ChunkStatus = ChunkStatus.PENDING,
        assignedNetwork: NetworkInterfaceType = NetworkInterfaceType.DEFAULT
    ) : this(index, startByte, endByte, status, assignedNetwork) {
        this.downloadedBytes = downloadedBytes
    }

    val totalBytes: Long get() = if (endByte >= startByte) (endByte - startByte) + 1 else 0L

    /**
     * Atomically guards and executes valid state transitions for this chunk.
     */
    @Synchronized
    fun transitionTo(newStatus: ChunkStatus, network: NetworkInterfaceType? = null): Boolean {
        if (status == newStatus && status == ChunkStatus.DOWNLOADING) {
            // Prevent two workers from simultaneously claiming the same chunk into DOWNLOADING
            return false
        }
        if (!status.canTransitionTo(newStatus)) {
            return false
        }
        status = newStatus
        if (network != null) {
            assignedNetwork = network
        }
        return true
    }
}

data class ChunkSnapshot(
    val index: Int,
    val progress: Float, // 0.0f .. 1.0f
    val networkType: NetworkInterfaceType,
    val status: ChunkStatus
)

sealed class DownloadState {
    object Idle : DownloadState()
    data class Probing(
        val message: String,
        val stage: ProbeStage = ProbeStage.INITIAL_HEAD
    ) : DownloadState()
    data class Downloading(
        val fileName: String,
        val totalBytes: Long,
        val downloadedBytes: Long,
        val wifiDownloadedBytes: Long,
        val cellularDownloadedBytes: Long,
        val wifiSpeedMBps: Double,
        val cellularSpeedMBps: Double,
        val totalSpeedMBps: Double,
        val progressPercentage: Float,
        val supportsRanges: Boolean,
        val isDesktopSpoofed: Boolean = false,
        val isCloudSlicerActive: Boolean = false,
        val chunkSnapshots: List<ChunkSnapshot> = emptyList(),
        val estimatedSecondsRemaining: Long? = null,
        val resumedBytes: Long = 0L,
        val isSequentialMode: Boolean = false,
        val contiguousPlayableBytes: Long = 0L,
        val isPlayable: Boolean = false,
        val filePath: String = "",
        val contentUriString: String? = null,
        val chunkSize: Long = 4 * 1024 * 1024L,
        val isCustomUserAgent: Boolean = false,
        val timeoutBadge: String = ""
    ) : DownloadState() {
        val wifiSpeedMbps: Double get() = wifiSpeedMBps
        val cellularSpeedMbps: Double get() = cellularSpeedMBps
        val totalSpeedMbps: Double get() = totalSpeedMBps
        val channelMode: DownloadChannelMode
            get() = DownloadChannelMode.resolve(supportsRanges, wifiDownloadedBytes, cellularDownloadedBytes)
        val streamReadiness: StreamReadiness
            get() = StreamReadiness.resolve(isSequentialMode, isPlayable)
    }
    data class Completed(
        val fileName: String,
        val filePath: String,
        val totalBytes: Long,
        val durationSeconds: Long,
        val contentUriString: String? = null,
        val sha256Checksum: String? = null,
        val averageSpeedMBps: Double = 0.0,
        val isDualChannel: Boolean = true,
        val cellularDownloadedBytes: Long = 0L
    ) : DownloadState()
    data class AutoRecovering(val message: String, val retryAttempt: Int) : DownloadState()
    data class Failed(val error: String, val url: String = "") : DownloadState()
    data class ThreatDetected(
        val threat: com.dualboost.downloader.security.ThreatAssessment,
        val url: String,
        val suggestedFilename: String
    ) : DownloadState()
    data class Paused(
        val fileName: String = "",
        val filePath: String = "",
        val totalBytes: Long = 0L,
        val downloadedBytes: Long = 0L,
        val progressPercentage: Float = 0f,
        val url: String = "",
        val isDesktopSpoofed: Boolean = false,
        val isCloudSlicerActive: Boolean = false,
        val isCustomUserAgent: Boolean = false,
        val timeoutBadge: String = ""
    ) : DownloadState()

    val isTransferInProgress: Boolean
        get() = this is Probing || this is Downloading || this is AutoRecovering

    val blocksConcurrentStart: Boolean
        get() = this is Probing || this is Downloading

    val isTerminal: Boolean
        get() = this is Completed || this is Failed || this is ThreatDetected
}

/**
 * Validates explicit state transitions between [DownloadState] instances.
 * Prevents race condition clobbering across asynchronous coroutines.
 */
object DownloadStateValidator {
    fun isValidTransition(from: DownloadState, to: DownloadState): Boolean {
        if (from::class == to::class) return true
        return when (from) {
            is DownloadState.Idle -> to is DownloadState.Probing || to is DownloadState.Paused || to is DownloadState.Failed || to is DownloadState.ThreatDetected
            is DownloadState.Probing -> to is DownloadState.Downloading || to is DownloadState.ThreatDetected || to is DownloadState.Failed || to is DownloadState.Paused || to is DownloadState.Idle
            is DownloadState.Downloading -> to is DownloadState.Completed || to is DownloadState.Paused || to is DownloadState.Failed || to is DownloadState.AutoRecovering || to is DownloadState.ThreatDetected || to is DownloadState.Idle
            is DownloadState.AutoRecovering -> to is DownloadState.Downloading || to is DownloadState.Paused || to is DownloadState.Failed || to is DownloadState.ThreatDetected || to is DownloadState.Idle
            is DownloadState.Paused -> to is DownloadState.Probing || to is DownloadState.Downloading || to is DownloadState.Idle || to is DownloadState.Failed || to is DownloadState.ThreatDetected
            is DownloadState.Completed -> to is DownloadState.Idle || to is DownloadState.Probing
            is DownloadState.Failed -> to is DownloadState.Idle || to is DownloadState.Probing
            is DownloadState.ThreatDetected -> to is DownloadState.Idle || to is DownloadState.Probing
        }
    }
}

/**
 * Formats a speed given in Megabytes per second (MB/s).
 * Adapts to KB/s for speeds below 1.0 MB/s, and defaults to 0.0 MB/s when idle.
 */
fun formatSpeed(speedMBps: Double): String {
    if (!speedMBps.isFinite() || speedMBps <= 0.0) return "0.0 MB/s"
    if (speedMBps < 1.0) {
        val kbps = Math.round(speedMBps * 1024.0)
        if (kbps >= 1024L) return "1.0 MB/s"
        return "$kbps KB/s"
    }
    return String.format(java.util.Locale.US, "%.1f MB/s", speedMBps)
}

/**
 * Returns a pair of (numericValueString, unitString) for speedometer hero displays.
 */
fun formatSpeedComponents(speedMBps: Float): Pair<String, String> {
    if (!speedMBps.isFinite() || speedMBps <= 0f) return Pair("0.0", "MB/s")
    if (speedMBps < 1f) {
        val kbps = Math.round(speedMBps * 1024f)
        if (kbps >= 1024) return Pair("1.0", "MB/s")
        return Pair("$kbps", "KB/s")
    }
    return Pair(String.format(java.util.Locale.US, "%.1f", speedMBps), "MB/s")
}

/**
 * Formats seconds remaining into a clean human-readable countdown string (e.g. "45s", "1m 20s", "1h 5m").
 */
fun formatEta(seconds: Long): String {
    return when {
        seconds <= 0L -> "< 1s"
        seconds < 60L -> "${seconds}s"
        seconds < 3600L -> {
            val minutes = seconds / 60
            val remainingSecs = seconds % 60
            if (remainingSecs == 0L) "${minutes}m" else "${minutes}m ${remainingSecs}s"
        }
        else -> {
            val hours = seconds / 3600
            val minutes = (seconds % 3600) / 60
            "${hours}h ${minutes}m"
        }
    }
}

/**
 * Formats mobile (cellular) bytes used during a transfer for plain-English user awareness.
 * Returns null when no cellular data was consumed.
 */
fun formatMobileDataUsage(bytes: Long): String? {
    if (bytes <= 0L) return null
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024.0) {
        String.format(java.util.Locale.US, "Used %.2f GB of mobile data", mb / 1024.0)
    } else {
        String.format(java.util.Locale.US, "Used %.1f MB of mobile data", mb)
    }
}


