package com.dualboost.downloader.data

import java.util.UUID

enum class QueueItemStatus {
    QUEUED,
    DOWNLOADING,
    COMPLETED,
    PAUSED,
    FAILED,
    THREAT_DETECTED;

    val isTerminal: Boolean
        get() = this == COMPLETED || this == FAILED || this == THREAT_DETECTED

    val isDispatchable: Boolean
        get() = this == QUEUED || this == PAUSED

    fun canTransitionTo(next: QueueItemStatus): Boolean {
        if (this == next) return true
        return when (this) {
            QUEUED -> next == DOWNLOADING || next == COMPLETED || next == PAUSED || next == FAILED || next == THREAT_DETECTED
            DOWNLOADING -> next == COMPLETED || next == PAUSED || next == FAILED || next == THREAT_DETECTED || next == QUEUED
            PAUSED -> next == DOWNLOADING || next == QUEUED || next == FAILED || next == COMPLETED || next == THREAT_DETECTED
            COMPLETED, FAILED, THREAT_DETECTED -> next == QUEUED
        }
    }
}

/**
 * Explicit operational state for the multi-download queue coordinator.
 */
sealed class QueuePhase {
    /** Queue is idle and not actively dispatching items. */
    object Idle : QueuePhase()

    /** Queue is actively running and managing sequential item progression. */
    data class Running(val activeItemId: String? = null) : QueuePhase()

    /** Queue has been paused by the user or an error condition. */
    object Paused : QueuePhase()

    val isRunning: Boolean
        get() = this is Running

    val currentActiveItemId: String?
        get() = (this as? Running)?.activeItemId

    fun canTransitionTo(next: QueuePhase): Boolean {
        if (this::class == next::class) return true
        return when (this) {
            is Idle -> next is Running
            is Running -> next is Idle || next is Paused
            is Paused -> next is Running || next is Idle
        }
    }
}

data class QueueItem(
    val id: String = UUID.randomUUID().toString(),
    val url: String,
    val fileName: String,
    val status: QueueItemStatus = QueueItemStatus.QUEUED,
    val totalBytes: Long = 0L,
    val downloadedBytes: Long = 0L,
    val progressPercentage: Float = 0f,
    val addedTimestamp: Long = System.currentTimeMillis(),
    val isSequentialMode: Boolean = true,
    val errorMessage: String? = null
) {
    fun toJsonString(): String {
        val sb = StringBuilder()
        sb.append("{\n")
        sb.append("  \"id\": \"").append(escape(id)).append("\",\n")
        sb.append("  \"url\": \"").append(escape(url)).append("\",\n")
        sb.append("  \"fileName\": \"").append(escape(fileName)).append("\",\n")
        sb.append("  \"status\": \"").append(status.name).append("\",\n")
        sb.append("  \"totalBytes\": ").append(totalBytes).append(",\n")
        sb.append("  \"downloadedBytes\": ").append(downloadedBytes).append(",\n")
        val safeProgress = if (progressPercentage.isFinite()) progressPercentage.coerceIn(0f, 1f) else 0f
        sb.append("  \"progressPercentage\": ").append(safeProgress).append(",\n")
        sb.append("  \"addedTimestamp\": ").append(addedTimestamp).append(",\n")
        sb.append("  \"isSequentialMode\": ").append(isSequentialMode).append(",\n")
        if (errorMessage != null) {
            sb.append("  \"errorMessage\": \"").append(escape(errorMessage)).append("\"\n")
        } else {
            sb.append("  \"errorMessage\": null\n")
        }
        sb.append("}")
        return sb.toString()
    }

    companion object {
        fun escape(s: String): String = DownloadHistoryItem.escape(s)

        fun unescape(s: String): String = DownloadHistoryItem.unescape(s)

        fun fromJsonString(jsonStr: String): QueueItem? {
            val map = parseJsonObject(jsonStr) ?: return null
            val url = map["url"]?.takeIf { it.isNotBlank() } ?: return null
            val progress = map["progressPercentage"]?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
            return QueueItem(
                id = map["id"] ?: UUID.randomUUID().toString(),
                url = url,
                fileName = map["fileName"] ?: "file",
                status = map["status"]?.let {
                    try {
                        QueueItemStatus.valueOf(it)
                    } catch (_: Exception) {
                        QueueItemStatus.QUEUED
                    }
                } ?: QueueItemStatus.QUEUED,
                totalBytes = map["totalBytes"]?.toLongOrNull() ?: 0L,
                downloadedBytes = map["downloadedBytes"]?.toLongOrNull() ?: 0L,
                progressPercentage = progress,
                addedTimestamp = map["addedTimestamp"]?.toLongOrNull() ?: System.currentTimeMillis(),
                isSequentialMode = map["isSequentialMode"]?.toBooleanStrictOrNull() ?: true,
                errorMessage = map["errorMessage"]
            )
        }

        fun serializeList(items: List<QueueItem>): String {
            if (items.isEmpty()) return "[]"
            return items.joinToString(
                prefix = "[\n",
                postfix = "\n]",
                separator = ",\n"
            ) { item ->
                item.toJsonString().prependIndent("  ")
            }
        }

        fun parseList(jsonContent: String): List<QueueItem> {
            val trimmed = jsonContent.trim()
            if (!trimmed.startsWith("[") || !trimmed.endsWith("]")) return emptyList()
            val items = mutableListOf<QueueItem>()

            var depth = 0
            var inString = false
            var escapeNext = false
            var objStart = -1

            for (i in trimmed.indices) {
                val c = trimmed[i]
                if (escapeNext) {
                    escapeNext = false
                    continue
                }
                if (c == '\\') {
                    if (inString) escapeNext = true
                    continue
                }
                if (c == '"') {
                    inString = !inString
                    continue
                }
                if (!inString) {
                    if (c == '{') {
                        if (depth == 0) objStart = i
                        depth++
                    } else if (c == '}') {
                        depth--
                        if (depth == 0 && objStart != -1) {
                            val jsonObj = trimmed.substring(objStart, i + 1)
                            fromJsonString(jsonObj)?.let { items.add(it) }
                            objStart = -1
                        }
                    }
                }
            }
            return items
        }

        private fun parseJsonObject(str: String): Map<String, String?>? {
            val trimmed = str.trim()
            if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
            val result = mutableMapOf<String, String?>()
            val regex = Regex(""""([^"\\]*(?:\\.[^"\\]*)*)"\s*:\s*(?:"([^"\\]*(?:\\.[^"\\]*)*)"|([^,\r\n}]+))""")
            for (match in regex.findAll(trimmed)) {
                val key = unescape(match.groupValues[1])
                val strGroup = match.groups[2]
                val rawVal = match.groups[3]?.value?.trim()
                val value: String? = if (strGroup != null) {
                    unescape(strGroup.value)
                } else if (rawVal == null || rawVal == "null") {
                    null
                } else {
                    rawVal
                }
                result[key] = value
            }
            return result
        }
    }
}
