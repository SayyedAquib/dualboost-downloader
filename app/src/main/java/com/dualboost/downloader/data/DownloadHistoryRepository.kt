package com.dualboost.downloader.data

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Thread-safe, lightweight repository managing completed download records.
 * Uses atomic JSON serialization in app-private sandbox (context.noBackupFilesDir)
 * with zero external dependencies.
 */
class DownloadHistoryRepository(
    private val context: Context,
    private val historyFileOverride: File? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val writeMutex = Mutex()
    private val stateLock = Any()

    internal val historyFile: File by lazy {
        historyFileOverride ?: File(context.noBackupFilesDir ?: context.filesDir, HISTORY_FILE_NAME)
    }

    private val _historyItems = MutableStateFlow<List<DownloadHistoryItem>>(emptyList())
    val historyItems: StateFlow<List<DownloadHistoryItem>> = _historyItems.asStateFlow()

    init {
        loadHistory()
    }

    /**
     * Loads saved history items from disk.
     */
    fun loadHistory() {
        try {
            if (!historyFile.exists()) {
                _historyItems.value = emptyList()
                return
            }
            val content = historyFile.readText()
            if (content.isBlank()) {
                _historyItems.value = emptyList()
                return
            }
            val items = DownloadHistoryItem.parseList(content)
            _historyItems.value = items.sortedByDescending { it.timestamp }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load download history: ${e.message}", e)
            _historyItems.value = emptyList()
        }
    }

    /**
     * Records a completed download. Updates in-memory StateFlow atomically under [stateLock],
     * sorted descending by timestamp, then commits snapshot to disk under [writeMutex].
     */
    fun recordDownload(item: DownloadHistoryItem) {
        synchronized(stateLock) {
            val currentList = _historyItems.value.toMutableList()
            // Remove duplicate entry if it matches same file path or ID
            currentList.removeAll { it.filePath == item.filePath || it.id == item.id }
            currentList.add(item)
            currentList.sortByDescending { it.timestamp }

            // Cap maximum history size to 200 entries to prevent boundless growth
            if (currentList.size > MAX_HISTORY_ITEMS) {
                currentList.subList(MAX_HISTORY_ITEMS, currentList.size).clear()
            }
            _historyItems.value = currentList
        }

        scope.launch {
            writeMutex.withLock {
                withContext(ioDispatcher) {
                    val snapshot = synchronized(stateLock) { _historyItems.value }
                    saveToDiskLocked(snapshot)
                }
            }
        }
    }

    /**
     * Synchronous variant for tests and shutdown paths.
     */
    suspend fun recordDownloadSync(item: DownloadHistoryItem) {
        writeMutex.withLock {
            withContext(ioDispatcher) {
                val updated = synchronized(stateLock) {
                    val currentList = _historyItems.value.toMutableList()
                    currentList.removeAll { it.filePath == item.filePath || it.id == item.id }
                    currentList.add(item)
                    currentList.sortByDescending { it.timestamp }
                    if (currentList.size > MAX_HISTORY_ITEMS) {
                        currentList.subList(MAX_HISTORY_ITEMS, currentList.size).clear()
                    }
                    _historyItems.value = currentList
                    currentList
                }
                saveToDiskLocked(updated)
            }
        }
    }

    /**
     * Deletes a history entry by ID.
     * @param itemId The unique ID of the download record.
     * @param deleteFileFromDisk If true, also permanently deletes the physical file from storage.
     */
    suspend fun deleteItem(itemId: String, deleteFileFromDisk: Boolean): Boolean {
        return writeMutex.withLock {
            withContext(ioDispatcher) {
                val (targetItem, updated) = synchronized(stateLock) {
                    val currentList = _historyItems.value.toMutableList()
                    val targetIndex = currentList.indexOfFirst { it.id == itemId }
                    if (targetIndex == -1) return@withContext false
                    val removed = currentList.removeAt(targetIndex)
                    removed to currentList
                }

                if (deleteFileFromDisk) {
                    deletePhysicalFile(targetItem)
                }

                saveToDiskLocked(updated)
                synchronized(stateLock) {
                    _historyItems.value = updated
                }
                true
            }
        }
    }

    /**
     * Clears all history entries.
     * @param deleteFilesFromDisk If true, permanently deletes all associated physical files.
     */
    suspend fun clearAll(deleteFilesFromDisk: Boolean) {
        writeMutex.withLock {
            withContext(ioDispatcher) {
                val currentList = synchronized(stateLock) { _historyItems.value }
                if (deleteFilesFromDisk) {
                    for (item in currentList) {
                        deletePhysicalFile(item)
                    }
                }
                saveToDiskLocked(emptyList())
                synchronized(stateLock) {
                    _historyItems.value = emptyList()
                }
            }
        }
    }

    /**
     * Calculates total storage bytes consumed by active files in history that currently exist on disk.
     */
    fun calculateTotalStorageBytes(): Long {
        return _historyItems.value.fold(0L) { acc, item ->
            val file = File(item.filePath)
            if (file.exists()) acc + file.length() else acc
        }
    }

    /**
     * Explicit storage availability state for a completed download history record.
     */
    sealed class HistoryFileStatus {
        data class LocalFile(val file: File) : HistoryFileStatus()
        data class MediaStoreContent(val uri: Uri) : HistoryFileStatus()
        object Missing : HistoryFileStatus()

        val isPresent: Boolean
            get() = this !is Missing
    }

    /**
     * Resolves whether the physical file exists locally, is reachable via MediaStore URI, or is missing.
     */
    fun resolveFileStatus(item: DownloadHistoryItem): HistoryFileStatus {
        val file = File(item.filePath)
        if (file.exists() && file.length() > 0) return HistoryFileStatus.LocalFile(file)
        if (!item.contentUriString.isNullOrBlank()) {
            return try {
                val uri = Uri.parse(item.contentUriString)
                val resolver = context.contentResolver ?: return HistoryFileStatus.Missing
                resolver.openFileDescriptor(uri, "r")?.use {
                    HistoryFileStatus.MediaStoreContent(uri)
                } ?: HistoryFileStatus.Missing
            } catch (_: Exception) {
                HistoryFileStatus.Missing
            }
        }
        return HistoryFileStatus.Missing
    }

    /**
     * Checks if the physical file for a given history item exists on disk,
     * or is accessible via its published MediaStore Content URI.
     */
    fun isFilePresent(item: DownloadHistoryItem): Boolean {
        return resolveFileStatus(item).isPresent
    }

    private fun isSafeHistoryDeletePath(file: File): Boolean {
        return try {
            val fileCanonical = file.canonicalPath
            // Explicitly deny private app state directories even if test contexts nest them under external dir
            val deniedRoots = listOfNotNull(
                context.noBackupFilesDir,
                context.cacheDir
            )
            if (deniedRoots.any { root ->
                    val rootCanonical = root.canonicalPath
                    fileCanonical == rootCanonical || fileCanonical.startsWith(rootCanonical + File.separator)
                }
            ) {
                return false
            }
            if (file.name == HISTORY_FILE_NAME || file.name == DownloadQueueRepository.QUEUE_FILE_NAME || file.name.endsWith(".dualboost_meta")) {
                return false
            }
            val allowedRoots = listOfNotNull(
                context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
                try { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) } catch (_: Throwable) { null }
            )
            allowedRoots.any { root ->
                val rootCanonical = root.canonicalPath
                fileCanonical.startsWith(rootCanonical + File.separator)
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun isSafeContentDeleteUri(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase(java.util.Locale.ROOT)
        val authority = uri.authority?.lowercase(java.util.Locale.ROOT) ?: return false
        return scheme == "content" && (
            authority == "media" ||
                authority == "${context.packageName}.fileprovider".lowercase(java.util.Locale.ROOT)
            )
    }

    private fun deletePhysicalFile(item: DownloadHistoryItem) {
        try {
            val file = File(item.filePath)
            // SEC-AUDIT M-5: Strict canonical containment check before deleting physical file
            if (isSafeHistoryDeletePath(file)) {
                if (file.exists()) {
                    val deleted = file.delete()
                    Log.d(TAG, "Deleted physical file ${file.name}: $deleted")
                    try {
                        MediaScannerConnection.scanFile(
                            context,
                            arrayOf(file.absolutePath),
                            null,
                            null
                        )
                    } catch (_: Exception) {}
                }
            } else {
                Log.w(TAG, "Refusing to delete physical file outside download directories: ${item.filePath}")
            }

            // Attempt to remove via MediaStore ContentResolver only for trusted content URIs
            item.contentUriString?.let { uriStr ->
                try {
                    val uri = Uri.parse(uriStr)
                    if (isSafeContentDeleteUri(uri)) {
                        context.contentResolver?.delete(uri, null, null)
                    } else {
                        Log.w(TAG, "Refusing to delete untrusted content URI")
                    }
                } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to delete physical file ${item.filePath}: ${e.message}")
        }
    }

    private fun saveToDiskLocked(items: List<DownloadHistoryItem>) {
        try {
            val jsonText = DownloadHistoryItem.serializeList(items)
            val parentDir = historyFile.parentFile
            if (parentDir != null && !parentDir.exists()) {
                parentDir.mkdirs()
            }

            // SEC-AUDIT M-2: Atomic file write using POSIX rename with unique temp name
            val tempFile = File(parentDir, "${historyFile.name}.${System.nanoTime()}.tmp")
            tempFile.writeText(jsonText)
            if (!tempFile.renameTo(historyFile)) {
                try {
                    tempFile.copyTo(historyFile, overwrite = true)
                } finally {
                    runCatching { tempFile.delete() }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to persist download history to disk: ${e.message}", e)
        }
    }

    companion object {
        private const val TAG = "DownloadHistoryRepo"
        const val HISTORY_FILE_NAME = "download_history.json"
        const val MAX_HISTORY_ITEMS = 200
    }
}
