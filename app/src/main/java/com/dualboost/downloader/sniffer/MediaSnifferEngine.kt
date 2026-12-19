package com.dualboost.downloader.sniffer

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Explicit reason why an intercepted browser request was ignored by [MediaSnifferEngine].
 */
enum class SniffIgnoreReason {
    AD_OR_TRACKER,
    STATIC_ASSET,
    UNSUPPORTED_FORMAT,
    DUPLICATE
}

/**
 * Explicit outcome of inspecting a WebView network request.
 */
sealed class SniffOutcome {
    data class Detected(val item: DetectedMediaItem) : SniffOutcome()
    data class Ignored(val reason: SniffIgnoreReason) : SniffOutcome()
}

/**
 * Thread-safe network request analyzer for the In-App Sniffer Browser.
 * Inspects outgoing and incoming WebView network traffic, blocks adware tracking,
 * and intercepts media streams (.mp4, .mkv, .m3u8, etc.) for 1-tap downloading.
 */
class MediaSnifferEngine {

    private val lock = Any()
    private val _detectedMedia = MutableStateFlow<List<DetectedMediaItem>>(emptyList())
    val detectedMedia: StateFlow<List<DetectedMediaItem>> = _detectedMedia.asStateFlow()

    fun inspectRequestWithOutcome(
        url: String,
        headers: Map<String, String> = emptyMap(),
        mimeType: String? = null
    ): SniffOutcome {
        val trimmedUrl = url.trim()
        if (!trimmedUrl.startsWith("https://", ignoreCase = true) && !trimmedUrl.startsWith("http://", ignoreCase = true)) {
            return SniffOutcome.Ignored(SniffIgnoreReason.UNSUPPORTED_FORMAT)
        }
        if (isAdwareOrTracking(trimmedUrl)) return SniffOutcome.Ignored(SniffIgnoreReason.AD_OR_TRACKER)

        val effectiveMimeHeader = mimeType?.takeIf { it.isNotBlank() }
            ?: findHeaderIgnoreCase(headers, "Content-Type")
        val hasMediaMimeHeader = effectiveMimeHeader?.lowercase()?.let {
            it.startsWith("video/") || it.startsWith("audio/") ||
                it.contains("mpegurl")
        } == true
        if (!hasMediaMimeHeader && isStaticAsset(trimmedUrl)) {
            return SniffOutcome.Ignored(SniffIgnoreReason.STATIC_ASSET)
        }

        val ext = extractExtension(trimmedUrl, headers, effectiveMimeHeader)
            ?: return SniffOutcome.Ignored(SniffIgnoreReason.UNSUPPORTED_FORMAT)
        val fileName = extractFileName(trimmedUrl, headers, ext)
        val contentLength = findHeaderIgnoreCase(headers, "Content-Length")?.toLongOrNull()?.takeIf { it > 0L }

        synchronized(lock) {
            val current = _detectedMedia.value
            if (current.any { it.url == trimmedUrl }) {
                return SniffOutcome.Ignored(SniffIgnoreReason.DUPLICATE)
            }

            val item = DetectedMediaItem(
                url = trimmedUrl,
                fileName = fileName,
                extension = ext,
                mimeType = effectiveMimeHeader,
                contentLength = contentLength
            )
            val updated = (current + item).let { list ->
                if (list.size > MAX_DETECTED_ITEMS) list.takeLast(MAX_DETECTED_ITEMS) else list
            }
            _detectedMedia.value = updated
            return SniffOutcome.Detected(item)
        }
    }

    fun inspectRequest(
        url: String,
        headers: Map<String, String> = emptyMap(),
        mimeType: String? = null
    ): DetectedMediaItem? {
        return (inspectRequestWithOutcome(url, headers, mimeType) as? SniffOutcome.Detected)?.item
    }

    fun clear() {
        synchronized(lock) {
            _detectedMedia.value = emptyList()
        }
    }

    private fun isAdwareOrTracking(url: String): Boolean {
        val lower = url.lowercase()
        return EXCLUDED_AD_KEYWORDS.any { lower.contains(it) }
    }

    private fun isStaticAsset(url: String): Boolean {
        val cleanPath = url.substringBefore('?').substringBefore('#').lowercase()
        val ext = cleanPath.substringAfterLast('.', "")
        return STATIC_ASSET_EXTENSIONS.contains(ext)
    }

    private fun findHeaderIgnoreCase(headers: Map<String, String>, name: String): String? {
        return headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    }

    private fun extractExtension(url: String, headers: Map<String, String>, mimeType: String?): String? {
        // 1. Check URL path extension
        val cleanPath = url.substringBefore('?').substringBefore('#').lowercase()
        val pathExt = cleanPath.substringAfterLast('.', "")
        if (pathExt in SUPPORTED_EXTENSIONS) {
            return pathExt
        }

        // 2. Check Content-Disposition header
        val disposition = findHeaderIgnoreCase(headers, "Content-Disposition")
        if (disposition != null) {
            val name = extractDispositionFilename(disposition)
            if (name != null) {
                val dispExt = name.substringAfterLast('.', "").lowercase()
                if (dispExt in SUPPORTED_EXTENSIONS) {
                    return dispExt
                }
            }
        }

        // 3. Check Content-Type / MIME type
        val effectiveMime = mimeType?.takeIf { it.isNotBlank() } ?: findHeaderIgnoreCase(headers, "Content-Type")
        if (effectiveMime != null) {
            val lowerMime = effectiveMime.lowercase()
            return when {
                lowerMime.contains("video/mp4") -> "mp4"
                lowerMime.contains("video/webm") -> "webm"
                lowerMime.contains("video/x-matroska") || lowerMime.contains("video/mkv") -> "mkv"
                lowerMime.contains("video/quicktime") -> "mov"
                lowerMime.contains("video/x-msvideo") -> "avi"
                lowerMime.contains("application/x-mpegurl") || lowerMime.contains("application/vnd.apple.mpegurl") -> "m3u8"
                lowerMime.contains("audio/mp4") || lowerMime.contains("audio/aac") -> "m4a"
                lowerMime.contains("audio/flac") -> "flac"
                lowerMime.contains("audio/wav") || lowerMime.contains("audio/x-wav") -> "wav"
                lowerMime.startsWith("video/") -> "mp4"
                lowerMime.startsWith("audio/") -> "mp3"
                else -> null
            }
        }

        return null
    }

    private fun extractDispositionFilename(disposition: String): String? {
        val extMatch = Regex("filename\\*\\s*=\\s*([^']+)''([^;\\s]+)", RegexOption.IGNORE_CASE).find(disposition)
        if (extMatch != null) {
            return sanitizeTitle(extMatch.groupValues[2].trim().removeSurrounding("\""))
        }
        val match = FILENAME_REGEX.find(disposition)
        val rawName = match?.groupValues?.getOrNull(1)?.trim()
        return if (!rawName.isNullOrBlank()) sanitizeTitle(rawName) else null
    }

    private fun extractFileName(url: String, headers: Map<String, String>, extension: String): String {
        // 1. Check Content-Disposition header
        val disposition = findHeaderIgnoreCase(headers, "Content-Disposition")
        if (disposition != null) {
            extractDispositionFilename(disposition)?.takeIf { it.isNotBlank() }?.let { return it }
        }

        // 2. Extract from URL path
        val cleanPath = url.substringBefore('?').substringBefore('#')
        val rawBasename = cleanPath.substringAfterLast('/')
        if (rawBasename.isNotBlank()) {
            val decoded = sanitizeTitle(rawBasename)
            if (decoded.isNotBlank()) {
                return if (decoded.contains('.')) decoded else "$decoded.$extension"
            }
        }

        return "media_${System.currentTimeMillis()}.$extension"
    }

    private fun decodeUrl(s: String): String {
        return try {
            // Preserve literal '+' signs (URLDecoder converts '+' to space)
            URLDecoder.decode(s.replace("+", "%2B"), StandardCharsets.UTF_8.name())
        } catch (_: Exception) {
            s
        }
    }

    private fun sanitizeTitle(name: String): String {
        val decoded = decodeUrl(name.replace("\"", "").replace("'", ""))
        val base = decoded.substringAfterLast('/').substringAfterLast('\\')
            .replace("..", "_")
            .trim()
        return base.ifBlank { "media_${System.currentTimeMillis()}" }
    }

    companion object {
        private const val MAX_DETECTED_ITEMS = 200

        val SUPPORTED_EXTENSIONS = setOf(
            "mp4", "mkv", "webm", "mov", "avi", "ts", "m4v", "flv", "3gp", "wmv", "m3u8",
            "mp3", "aac", "wav", "m4a", "flac"
        )

        val STATIC_ASSET_EXTENSIONS = setOf(
            "css", "js", "jpg", "jpeg", "png", "gif", "svg", "ico", "woff", "woff2",
            "ttf", "otf", "json", "html", "htm", "xml", "map"
        )

        val EXCLUDED_AD_KEYWORDS = setOf(
            "googleads", "doubleclick", "adservice", "popads", "adsterra",
            "propellerads", "1xbet", "bet365", "/adclick", "facebook.com/tr",
            "google-analytics"
        )

        private val FILENAME_REGEX = """filename\s*=\s*"?([^";]+)"?""".toRegex(RegexOption.IGNORE_CASE)
    }
}
