package com.dualboost.downloader.data

import java.util.UUID

/**
 * Immutable data representation of a completed download record in DualBoost Downloader history.
 * Includes a pure-Kotlin JSON serializer and parser to ensure 100% JVM testability
 * and zero Android framework stub dependencies.
 */
data class DownloadHistoryItem(
    val id: String = UUID.randomUUID().toString(),
    val fileName: String,
    val filePath: String,
    val contentUriString: String? = null,
    val fileSize: Long,
    val timestamp: Long = System.currentTimeMillis(),
    val sha256Checksum: String? = null,
    val durationSeconds: Long = 0L,
    val averageSpeedMBps: Double = 0.0,
    val isDualChannel: Boolean = true
) {
    /**
     * Serializes this item into a clean, formatted JSON object string.
     */
    fun toJsonString(): String {
        val sb = StringBuilder()
        sb.append("{\n")
        sb.append("  \"id\": \"").append(escape(id)).append("\",\n")
        sb.append("  \"fileName\": \"").append(escape(fileName)).append("\",\n")
        sb.append("  \"filePath\": \"").append(escape(filePath)).append("\",\n")
        if (contentUriString != null) {
            sb.append("  \"contentUriString\": \"").append(escape(contentUriString)).append("\",\n")
        } else {
            sb.append("  \"contentUriString\": null,\n")
        }
        sb.append("  \"fileSize\": ").append(fileSize).append(",\n")
        sb.append("  \"timestamp\": ").append(timestamp).append(",\n")
        if (sha256Checksum != null) {
            sb.append("  \"sha256Checksum\": \"").append(escape(sha256Checksum)).append("\",\n")
        } else {
            sb.append("  \"sha256Checksum\": null,\n")
        }
        sb.append("  \"durationSeconds\": ").append(durationSeconds).append(",\n")
        val safeSpeed = if (averageSpeedMBps.isFinite()) averageSpeedMBps else 0.0
        sb.append("  \"averageSpeedMBps\": ").append(safeSpeed).append(",\n")
        sb.append("  \"isDualChannel\": ").append(isDualChannel).append("\n")
        sb.append("}")
        return sb.toString()
    }

    companion object {
        fun escape(s: String): String {
            return buildString(s.length + 8) {
                for (ch in s) {
                    when (ch) {
                        '\\' -> append("\\\\")
                        '"' -> append("\\\"")
                        '\b' -> append("\\b")
                        '\u000C' -> append("\\f")
                        '\n' -> append("\\n")
                        '\r' -> append("\\r")
                        '\t' -> append("\\t")
                        else -> if (ch.code < 0x20) {
                            append(String.format(java.util.Locale.US, "\\u%04x", ch.code))
                        } else {
                            append(ch)
                        }
                    }
                }
            }
        }

        fun unescape(s: String): String {
            return buildString(s.length) {
                var i = 0
                while (i < s.length) {
                    val c = s[i]
                    if (c == '\\' && i + 1 < s.length) {
                        when (val next = s[i + 1]) {
                            '\\' -> append('\\')
                            '"' -> append('"')
                            '/' -> append('/')
                            'b' -> append('\b')
                            'f' -> append('\u000C')
                            'n' -> append('\n')
                            'r' -> append('\r')
                            't' -> append('\t')
                            'u' -> if (i + 5 < s.length) {
                                val hex = s.substring(i + 2, i + 6)
                                val code = hex.toIntOrNull(16)
                                if (code != null) {
                                    append(code.toChar())
                                    i += 4
                                } else {
                                    append("\\u")
                                }
                            } else {
                                append("\\u")
                            }
                            else -> append(next)
                        }
                        i += 2
                    } else {
                        append(c)
                        i++
                    }
                }
            }
        }

        /**
         * Parses a JSON object string into a DownloadHistoryItem.
         */
        fun fromJsonString(jsonStr: String): DownloadHistoryItem? {
            val map = parseJsonObject(jsonStr) ?: return null
            val fileName = map["fileName"] ?: return null
            val filePath = map["filePath"] ?: return null
            val speed = map["averageSpeedMBps"]?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
            return DownloadHistoryItem(
                id = map["id"] ?: UUID.randomUUID().toString(),
                fileName = fileName,
                filePath = filePath,
                contentUriString = map["contentUriString"]?.takeIf { it.isNotBlank() },
                fileSize = map["fileSize"]?.toLongOrNull() ?: 0L,
                timestamp = map["timestamp"]?.toLongOrNull() ?: System.currentTimeMillis(),
                sha256Checksum = map["sha256Checksum"],
                durationSeconds = map["durationSeconds"]?.toLongOrNull() ?: 0L,
                averageSpeedMBps = speed,
                isDualChannel = map["isDualChannel"]?.toBooleanStrictOrNull() ?: true
            )
        }

        /**
         * Serializes a list of items into a JSON array string.
         */
        fun serializeList(items: List<DownloadHistoryItem>): String {
            if (items.isEmpty()) return "[]"
            return items.joinToString(
                prefix = "[\n",
                postfix = "\n]",
                separator = ",\n"
            ) { item ->
                item.toJsonString().prependIndent("  ")
            }
        }

        /**
         * Parses a JSON array string into a list of DownloadHistoryItems.
         */
        fun parseList(jsonContent: String): List<DownloadHistoryItem> {
            val trimmed = jsonContent.trim()
            if (!trimmed.startsWith("[") || !trimmed.endsWith("]")) return emptyList()
            val items = mutableListOf<DownloadHistoryItem>()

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
                            val objStr = trimmed.substring(objStart, i + 1)
                            fromJsonString(objStr)?.let { items.add(it) }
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
