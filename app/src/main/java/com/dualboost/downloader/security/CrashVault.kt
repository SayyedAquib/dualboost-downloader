package com.dualboost.downloader.security

import android.content.Context
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CrashVault(
    private val context: Context,
    private val defaultHandler: Thread.UncaughtExceptionHandler? = Thread.getDefaultUncaughtExceptionHandler()
) : Thread.UncaughtExceptionHandler {

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        try {
            recordCrash(thread, throwable)
        } catch (e: Exception) {
            Log.e(TAG, "Failed recording crash in vault: ${e.message}", e)
        } finally {
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }

    fun recordCrash(thread: Thread, throwable: Throwable): File {
        val crashDir = context.noBackupFilesDir ?: context.filesDir
        val crashFile = File(crashDir, CRASH_LOG_FILE)

        val sw = StringWriter()
        val pw = PrintWriter(sw)
        throwable.printStackTrace(pw)
        val stackTrace = sanitizeCrashLog(sw.toString())
        val sanitizedMessage = sanitizeCrashLog(throwable.message ?: "")

        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        val threadIdValue = if (android.os.Build.VERSION.SDK_INT >= 36) {
            thread.threadId()
        } else {
            @Suppress("DEPRECATION")
            thread.id
        }
        val crashDump = """
            =================== CRASH VAULT DUMP ===================
            Timestamp: $timestamp
            Thread: ${thread.name} (id=$threadIdValue)
            Exception: ${throwable.javaClass.name}: $sanitizedMessage
            Stack Trace:
            $stackTrace
            ========================================================
            
        """.trimIndent()

        synchronized(FILE_LOCK) {
            crashFile.appendText(crashDump)
            if (crashFile.length() > MAX_CRASH_LOG_BYTES) {
                val bytes = crashFile.readBytes()
                val keepStart = (bytes.size - MAX_CRASH_LOG_BYTES.toInt()).coerceAtLeast(0)
                crashFile.writeBytes(bytes.copyOfRange(keepStart, bytes.size))
            }
        }
        Log.e(TAG, "Crash logged to vault at ${crashFile.absolutePath}")
        return crashFile
    }

    fun getCrashLogs(): String? {
        val crashDir = context.noBackupFilesDir ?: context.filesDir
        val crashFile = File(crashDir, CRASH_LOG_FILE)
        return if (crashFile.exists()) crashFile.readText() else null
    }

    fun clearCrashLogs(): Boolean {
        val crashDir = context.noBackupFilesDir ?: context.filesDir
        val crashFile = File(crashDir, CRASH_LOG_FILE)
        return if (crashFile.exists()) crashFile.delete() else true
    }

    companion object {
        private const val TAG = "CrashVault"
        const val CRASH_LOG_FILE = "crash_vault.log"
        const val MAX_CRASH_LOG_BYTES = 256 * 1024L
        private val FILE_LOCK = Any()

        fun install(context: Context): CrashVault {
            val vault = CrashVault(context.applicationContext)
            Thread.setDefaultUncaughtExceptionHandler(vault)
            return vault
        }

        fun sanitizeCrashLog(raw: String): String {
            var sanitized = raw
            // Redact sensitive headers
            sanitized = sanitized.replace(
                Regex("""(?i)\b(X-Slicer-Key|Authorization)\s*[:=]\s*(?:Bearer\s+)?[^\s,;]+"""),
                "$1: [REDACTED]"
            )
            // Redact URLs across http/https/ftp/ftps/ws/wss, stripping userinfo, path, query, and fragment
            val urlRegex = Regex("""(?:https?|ftps?|wss?)://[^\s"'<>]+""", RegexOption.IGNORE_CASE)
            sanitized = urlRegex.replace(sanitized) { match ->
                val fullUrl = match.value
                val schemeEnd = fullUrl.indexOf("://")
                if (schemeEnd != -1) {
                    val scheme = fullUrl.substring(0, schemeEnd)
                    val rest = fullUrl.substring(schemeEnd + 3)
                    val delimIdx = rest.indexOfAny(charArrayOf('/', '?', '#'))
                    val authority = if (delimIdx != -1) rest.substring(0, delimIdx) else rest
                    val hostOnly = authority.substringAfterLast('@')
                    "$scheme://$hostOnly/[REDACTED]"
                } else {
                    "[REDACTED_URL]"
                }
            }
            return sanitized
        }
    }
}

