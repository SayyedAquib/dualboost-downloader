package com.dualboost.downloader.security

import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/**
 * High-performance, on-device security engine that detects disguised APKs,
 * executables, fake MIME types, malicious domains, and magic byte mismatches.
 */
class ThreatDetectionEngine {

    companion object {
        private val EXECUTABLE_EXTENSIONS = setOf(
            "apk", "exe", "bat", "cmd", "vbs", "vbe", "js", "jse",
            "wsf", "wsh", "ps1", "sh", "dex", "scr", "pif", "dll", "jar", "msi"
        )

        private val MALICIOUS_MIME_TYPES = setOf(
            "application/vnd.android.package-archive",
            "application/x-msdownload",
            "application/x-msdos-program",
            "application/x-executable",
            "application/x-bat",
            "application/x-sh"
        )

        // Static fallback blocklist — intentionally minimal; primary threat intelligence
        // is provided by Google Safe Browsing (CloudThreatScanner) when an API key is configured.
        private val KNOWN_MALICIOUS_DOMAINS = setOf(
            "apk-serve.net",
            "track-install.apk-serve.net",
            "malicious-ads.com",
            "ad-redirector.net",
            "install-update.xyz",
            "virus-alert.org",
            "betting-install.com"
        )

        private val MEDIA_EXTENSIONS = setOf(
            "mp4", "mkv", "avi", "mov", "webm", "flv", "wmv", "m4v", "mp3", "aac", "wav", "flac"
        )

        private val EXECUTABLE_MAGIC_CHECK_EXTENSIONS = MEDIA_EXTENSIONS + setOf("bin", "")
    }

    /**
     * Inspects the URL, response headers, and file names prior to fetching chunk payloads.
     */
    fun inspectUrlAndHeaders(
        url: String,
        headers: Map<String, String> = emptyMap(),
        userReportedName: String? = null
    ): ThreatAssessment {
        val uri = runCatching { URI(url) }.getOrNull()
            ?: runCatching { URI(url.trim().replace(" ", "%20")) }.getOrNull()
        val host = uri?.host?.lowercase(Locale.ROOT)
            ?: url.substringAfter("://", "").substringBefore('/').substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)

        // 1. Check known malicious domains
        if (KNOWN_MALICIOUS_DOMAINS.any { host == it || host.endsWith(".$it") }) {
            return ThreatAssessment(
                isThreat = true,
                threatType = ThreatType.KNOWN_MALICIOUS_DOMAIN,
                severity = ThreatSeverity.HIGH,
                description = "Domain '$host' is identified on security threat intelligence lists.",
                originalTarget = userReportedName,
                disguisedTarget = url
            )
        }

        // 2. Parse candidate filenames from Content-Disposition, URL path, query params, or user-reported name
        val contentDisposition = findHeaderIgnoreCase(headers, "Content-Disposition")
        val candidates = collectCandidateFilenames(uri, contentDisposition, userReportedName)

        // 3. Check for double extension trap across candidates (e.g. .mkv.apk or .mp4.apk)
        for (candidate in candidates) {
            if (hasDoubleExtensionTrap(candidate)) {
                val extension = candidate.substringAfterLast('.')
                return ThreatAssessment(
                    isThreat = true,
                    threatType = ThreatType.DOUBLE_EXTENSION,
                    severity = ThreatSeverity.CRITICAL,
                    description = "File uses a deceptive double extension ending in '.$extension' disguised as media.",
                    originalTarget = userReportedName,
                    disguisedTarget = candidate
                )
            }
        }

        // 4. Check for disguised executable extensions across candidates
        for (candidate in candidates) {
            val fileExtension = candidate.substringAfterLast('.', "")
            if (EXECUTABLE_EXTENSIONS.contains(fileExtension)) {
                return ThreatAssessment(
                    isThreat = true,
                    threatType = ThreatType.DISGUISED_EXECUTABLE,
                    severity = ThreatSeverity.CRITICAL,
                    description = "The target file is an executable package ('.$fileExtension') which may execute malicious code.",
                    originalTarget = userReportedName,
                    disguisedTarget = candidate
                )
            }
        }

        // 5. Check Content-Type / MIME type for APK or executable payloads
        val contentType = findHeaderIgnoreCase(headers, "Content-Type")
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase(Locale.ROOT)

        if (contentType != null && MALICIOUS_MIME_TYPES.contains(contentType)) {
            return ThreatAssessment(
                isThreat = true,
                threatType = ThreatType.MALICIOUS_MIME,
                severity = ThreatSeverity.CRITICAL,
                description = "Server returned application installer MIME type '$contentType' instead of safe media.",
                originalTarget = userReportedName,
                disguisedTarget = candidates.firstOrNull() ?: userReportedName ?: url
            )
        }

        return ThreatAssessment.clean()
    }

    /**
     * Inspects raw magic bytes (first 4 to 16 bytes of payload) to detect executable payloads disguised as media.
     */
    fun inspectMagicBytes(
        bytes: ByteArray,
        reportedExtension: String
    ): ThreatAssessment {
        if (bytes.size < 4) return ThreatAssessment.clean()
        val ext = reportedExtension.lowercase(Locale.ROOT).removePrefix(".")

        // Check disguised executable signatures on media files and generic extensionless/.bin fallbacks
        if (EXECUTABLE_MAGIC_CHECK_EXTENSIONS.contains(ext)) {
            // Check for PK (ZIP / APK / JAR): local header 0x0304, empty archive 0x0506, spanned 0x0708
            val isPkZip = bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() && (
                (bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()) ||
                    (bytes[2] == 0x05.toByte() && bytes[3] == 0x06.toByte()) ||
                    (bytes[2] == 0x07.toByte() && bytes[3] == 0x08.toByte())
                )
            if (isPkZip) {
                return ThreatAssessment(
                    isThreat = true,
                    threatType = ThreatType.MAGIC_BYTE_MISMATCH,
                    severity = ThreatSeverity.CRITICAL,
                    description = "File is disguised as '.${ext.ifBlank { "bin" }}' but contains Android APK / ZIP package headers (PK..).",
                    originalTarget = ext,
                    disguisedTarget = "application/vnd.android.package-archive"
                )
            }

            // Check for MZ (DOS / Windows Executable): 0x4D, 0x5A
            if (bytes[0] == 0x4D.toByte() && bytes[1] == 0x5A.toByte()) {
                return ThreatAssessment(
                    isThreat = true,
                    threatType = ThreatType.MAGIC_BYTE_MISMATCH,
                    severity = ThreatSeverity.CRITICAL,
                    description = "File is disguised as '.${ext.ifBlank { "bin" }}' but contains Windows executable binary signatures (MZ..).",
                    originalTarget = ext,
                    disguisedTarget = "application/x-msdownload"
                )
            }

            // Check for ELF (Linux / Android native binary): 0x7F, 'E', 'L', 'F'
            if (bytes[0] == 0x7F.toByte() && bytes[1] == 'E'.code.toByte() &&
                bytes[2] == 'L'.code.toByte() && bytes[3] == 'F'.code.toByte()
            ) {
                return ThreatAssessment(
                    isThreat = true,
                    threatType = ThreatType.MAGIC_BYTE_MISMATCH,
                    severity = ThreatSeverity.CRITICAL,
                    description = "File is disguised as '.${ext.ifBlank { "bin" }}' but contains ELF native binary executable signatures.",
                    originalTarget = ext,
                    disguisedTarget = "application/x-executable"
                )
            }

            // Check for DEX (Dalvik Executable): "dex\n"
            if (bytes[0] == 0x64.toByte() && bytes[1] == 0x65.toByte() &&
                bytes[2] == 0x78.toByte() && bytes[3] == 0x0A.toByte()
            ) {
                return ThreatAssessment(
                    isThreat = true,
                    threatType = ThreatType.MAGIC_BYTE_MISMATCH,
                    severity = ThreatSeverity.CRITICAL,
                    description = "File is disguised as '.${ext.ifBlank { "bin" }}' but contains Android DEX bytecode signatures.",
                    originalTarget = ext,
                    disguisedTarget = "application/x-dex"
                )
            }

            // Check for shell/script shebang: "#!"
            if (bytes[0] == 0x23.toByte() && bytes[1] == 0x21.toByte()) {
                return ThreatAssessment(
                    isThreat = true,
                    threatType = ThreatType.MAGIC_BYTE_MISMATCH,
                    severity = ThreatSeverity.CRITICAL,
                    description = "File is disguised as '.${ext.ifBlank { "bin" }}' but contains an executable script shebang (#!).",
                    originalTarget = ext,
                    disguisedTarget = "application/x-sh"
                )
            }
        }

        return ThreatAssessment.clean()
    }

    /**
     * Computes SHA-256 fingerprint of a local file.
     */
    fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(8192)
            var bytesRead: Int
            while (stream.read(buffer).also { bytesRead = it } != -1) {
                digest.update(buffer, 0, bytesRead)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun hasDoubleExtensionTrap(filename: String): Boolean {
        val parts = filename.split('.')
        if (parts.size >= 3) {
            val lastExt = parts.last()
            val secondLastExt = parts[parts.size - 2]
            if (EXECUTABLE_EXTENSIONS.contains(lastExt) && MEDIA_EXTENSIONS.contains(secondLastExt)) {
                return true
            }
        }
        return false
    }

    private fun findHeaderIgnoreCase(headers: Map<String, String>, name: String): String? {
        return headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    }

    private fun extractAllFilenamesFromContentDisposition(cd: String?): List<String> {
        if (cd.isNullOrBlank()) return emptyList()
        val results = mutableListOf<String>()

        // RFC 5987 extended form: filename*=UTF-8''percent%20encoded%20name.apk
        Regex("""filename\*\s*=\s*([^']+)''([^;\s]+)""", RegexOption.IGNORE_CASE).findAll(cd).forEach { match ->
            val encoded = match.groupValues.getOrNull(2)?.trim()?.removeSurrounding("\"") ?: ""
            val decoded = runCatching {
                URLDecoder.decode(encoded.replace("+", "%2B"), StandardCharsets.UTF_8.name())
            }.getOrElse { encoded }
            if (decoded.isNotBlank()) results.add(decoded)
        }

        // Legacy quoted form: filename="name.apk"
        Regex("""(?<!\*)filename\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE).findAll(cd).forEach { match ->
            val value = match.groupValues.getOrNull(1)?.trim() ?: ""
            if (value.isNotBlank()) results.add(value)
        }

        // Legacy unquoted form: filename=name.apk
        Regex("""(?<!\*)filename\s*=\s*([^"';\s]+)""", RegexOption.IGNORE_CASE).findAll(cd).forEach { match ->
            val value = match.groupValues.getOrNull(1)?.trim() ?: ""
            if (value.isNotBlank()) results.add(value)
        }

        return results
    }

    private fun collectCandidateFilenames(
        uri: URI?,
        contentDisposition: String?,
        userReportedName: String?
    ): List<String> {
        val list = mutableListOf<String>()
        list.addAll(extractAllFilenamesFromContentDisposition(contentDisposition))
        userReportedName?.let { list.add(it) }

        val pathSegment = uri?.path?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        if (pathSegment != null) list.add(pathSegment)

        val query = uri?.rawQuery ?: uri?.query
        if (!query.isNullOrBlank()) {
            val queryParams = query.split('&')
            for (param in queryParams) {
                val pair = param.split('=', limit = 2)
                if (pair.size == 2 && (pair[0].equals("file", ignoreCase = true) || pair[0].equals("filename", ignoreCase = true))) {
                    val decoded = runCatching {
                        URLDecoder.decode(pair[1].replace("+", "%2B"), StandardCharsets.UTF_8.name())
                    }.getOrElse { pair[1] }
                    list.add(decoded)
                }
            }
        }
        return list.map { it.trim().trimEnd('.').lowercase(Locale.ROOT) }.filter { it.isNotBlank() }
    }
}
