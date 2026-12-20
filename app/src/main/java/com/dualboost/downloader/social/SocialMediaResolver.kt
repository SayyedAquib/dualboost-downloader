package com.dualboost.downloader.social

import android.util.Log
import com.dualboost.downloader.data.DownloadHistoryItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * High-performance, zero-bloat resolver for social media links.
 * Queries specialized resolvers (Invidious API for YouTube, direct HTML scraper for Instagram)
 * and generic multi-instance Cobalt failover pools for other platforms.
 */
open class SocialMediaResolver(
    private val client: OkHttpClient = defaultClient(),
    private val instances: List<String> = DEFAULT_INSTANCES,
    private val youtubeInstances: List<String> = DEFAULT_YOUTUBE_INSTANCES
) {

    companion object {
        private const val TAG = "SocialMediaResolver"

        val DEFAULT_YOUTUBE_INSTANCES = listOf(
            "https://yt.chocolatemoo53.com",
            "https://inv.nadeko.net",
            "https://invidious.nerdvpn.de",
            "https://invidious.tiekoetter.com"
        )

        val DEFAULT_INSTANCES = listOf(
            "https://api.cobalt.tools/",
            "https://cobalt-backend.canine.tools/",
            "https://nuko-c.meowing.de/",
            "https://cobalt-api.clxxped.lol/"
        )

        private const val BROWSER_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

        private val YOUTUBE_ID_PATTERNS = listOf(
            Pattern.compile("youtu\\.be/([a-zA-Z0-9_-]{11})"),
            Pattern.compile("[?&]v=([a-zA-Z0-9_-]{11})"),
            Pattern.compile("/shorts/([a-zA-Z0-9_-]{11})"),
            Pattern.compile("/embed/([a-zA-Z0-9_-]{11})")
        )

        private fun defaultClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
        }

        private val OG_VIDEO_PATTERN_1 = Pattern.compile("<meta\\s+[^>]*?(?:property|name)=[\"']og:video(?::secure_url)?[\"'][^>]*?content=[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE)
        private val OG_VIDEO_PATTERN_2 = Pattern.compile("<meta\\s+[^>]*?content=[\"']([^\"']+)[\"'][^>]*?(?:property|name)=[\"']og:video(?::secure_url)?[\"']", Pattern.CASE_INSENSITIVE)
        private val OG_TITLE_PATTERN = Pattern.compile("<meta\\s+[^>]*?(?:property|name)=[\"']og:title[\"'][^>]*?content=[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE)
        private const val MAX_DYNAMIC_YOUTUBE_INSTANCES = 6

        fun extractYouTubeVideoId(url: String): String? {
            for (pattern in YOUTUBE_ID_PATTERNS) {
                val matcher = pattern.matcher(url)
                if (matcher.find()) {
                    return matcher.group(1)
                }
            }
            return null
        }
    }

    private suspend fun executeCancellable(request: Request): Response {
        val call = client.newCall(request)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { runCatching { call.cancel() } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) cont.resume(response) else response.close()
                }
            })
        }
    }

    /**
     * Resolves a social media share URL into a direct CDN media asset.
     */
    open suspend fun resolve(
        url: String,
        quality: MediaQuality = MediaQuality.MAX
    ): Result<SocialMediaAsset> = withContext(Dispatchers.IO) {
        val platform = SocialMediaDetector.detectPlatform(url)
            ?: return@withContext Result.failure(IllegalArgumentException("This link isn't from a supported site yet."))

        val cleanedUrl = SocialMediaDetector.cleanUrl(url)

        // 1. YouTube direct high-reliability Invidious resolver
        if (platform == SocialPlatform.YOUTUBE && youtubeInstances.isNotEmpty()) {
            val ytResult = resolveYouTubeDirectly(cleanedUrl, quality)
            if (ytResult.isSuccess) {
                return@withContext ytResult
            }
            Log.w(TAG, "Direct YouTube resolver failed: ${ytResult.exceptionOrNull()?.message}")
        }

        // 2. Try generic resolver instances (Cobalt, etc.) with failover
        for (instanceUrl in instances) {
            if (!currentCoroutineContext().isActive) throw CancellationException("Resolve cancelled")
            try {
                val asset = queryResolverInstance(instanceUrl, cleanedUrl, platform, quality)
                if (asset != null) {
                    return@withContext Result.success(asset)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Resolver instance $instanceUrl failed: ${e.message}")
            }
        }

        // 3. Direct on-device HTML fallback scraper for Instagram
        if (platform == SocialPlatform.INSTAGRAM) {
            val directScrapeResult = scrapeInstagramDirectly(cleanedUrl)
            if (directScrapeResult.isSuccess) {
                return@withContext directScrapeResult
            }
        }

        Result.failure(IOException("We couldn't load this video right now. Please try again in a moment."))
    }

    /**
     * Resolves YouTube video directly via Invidious API instances.
     */
    suspend fun resolveYouTubeDirectly(
        cleanedUrl: String,
        quality: MediaQuality
    ): Result<SocialMediaAsset> = withContext(Dispatchers.IO) {
        val videoId = extractYouTubeVideoId(cleanedUrl)
            ?: return@withContext Result.failure(IllegalArgumentException("That YouTube link looks incomplete. Copy the full link and try again."))

        // Try configured candidate instances
        for (instanceUrl in youtubeInstances) {
            if (!currentCoroutineContext().isActive) throw CancellationException("Resolve cancelled")
            try {
                val asset = queryInvidiousInstance(instanceUrl, videoId, cleanedUrl, quality)
                if (asset != null) {
                    return@withContext Result.success(asset)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "YouTube instance $instanceUrl failed for video $videoId: ${e.message}")
            }
        }

        // Optional dynamic fallback to active public Invidious directory if using defaults
        if (youtubeInstances == DEFAULT_YOUTUBE_INSTANCES) {
            val dynamicInstances = fetchHealthyYouTubeInstances()
            for (instanceUrl in dynamicInstances) {
                if (!currentCoroutineContext().isActive) throw CancellationException("Resolve cancelled")
                if (youtubeInstances.contains(instanceUrl)) continue
                try {
                    val asset = queryInvidiousInstance(instanceUrl, videoId, cleanedUrl, quality)
                    if (asset != null) {
                        return@withContext Result.success(asset)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Dynamic YouTube instance $instanceUrl failed for video $videoId: ${e.message}")
                }
            }
        }

        Result.failure(IOException("Couldn't load this YouTube video right now. Please try again in a moment."))
    }

    private suspend fun queryInvidiousInstance(
        instanceUrl: String,
        videoId: String,
        originalUrl: String,
        quality: MediaQuality
    ): SocialMediaAsset? {
        val baseUrl = if (instanceUrl.endsWith("/")) instanceUrl.dropLast(1) else instanceUrl
        val requestUrl = "$baseUrl/api/v1/videos/$videoId"

        val request = Request.Builder()
            .url(requestUrl)
            .addHeader("Accept", "application/json")
            .addHeader("User-Agent", BROWSER_USER_AGENT)
            .get()
            .build()

        executeCancellable(request).use { response ->
            if (!response.isSuccessful) {
                Log.w(TAG, "Invidious instance $instanceUrl returned HTTP ${response.code}")
                return null
            }

            val body = response.body?.string() ?: return null
            return parseInvidiousResponse(body, videoId, originalUrl, quality)
        }
    }

    data class InvidiousFormat(
        val url: String,
        val type: String,
        val qualityLabel: String,
        val bitrate: Long,
        val container: String
    )

    internal fun parseInvidiousResponse(
        json: String,
        videoId: String,
        originalUrl: String,
        quality: MediaQuality
    ): SocialMediaAsset? {
        // Extract title
        var title = "youtube_$videoId"
        val titleMatch = Pattern.compile("\"title\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])+)\"").matcher(json)
        if (titleMatch.find()) {
            titleMatch.group(1)?.let { title = unescapeJson(it) }
        }

        // Extract duration
        var durationSeconds: Long? = null
        val durationMatch = Pattern.compile("\"lengthSeconds\"\\s*:\\s*(\\d+)").matcher(json)
        if (durationMatch.find()) {
            durationMatch.group(1)?.toLongOrNull()?.let { durationSeconds = it }
        }

        // Extract thumbnail
        var thumbnailUrl: String? = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
        val thumbMatch = Pattern.compile("\"videoThumbnails\"\\s*:\\s*\\[[^\\]]*\"url\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])+)\"").matcher(json)
        if (thumbMatch.find()) {
            thumbMatch.group(1)?.let { thumbnailUrl = unescapeJson(it) }
        }

        // Parse format blocks (muxed formatStreams first so video downloads include audio!)
        val muxedFormats = parseInvidiousFormatArray(json, "formatStreams")
        val adaptiveFormats = parseInvidiousFormatArray(json, "adaptiveFormats")
        val formats = muxedFormats + adaptiveFormats
        if (formats.isEmpty()) return null

        val isAudioOnly = quality == MediaQuality.AUDIO_ONLY
        val safeTitle = title
            .replace(Regex("[\\u0000-\\u001F\\u007F\\\\/*?:\"<>|]"), "_")
            .trim()
            .trimStart('.')
            .take(180)
            .ifBlank { "youtube_$videoId" }

        val videoPool = if (muxedFormats.any { it.type.startsWith("video/") }) muxedFormats else adaptiveFormats
        val chosenStream = if (isAudioOnly) {
            val audioCandidates = formats.filter { it.type.startsWith("audio/mp4") || it.type.contains("mp4a") }
                .ifEmpty { formats.filter { it.type.startsWith("audio/") } }
            audioCandidates.maxByOrNull { it.bitrate } ?: formats.firstOrNull { it.type.startsWith("audio/") }
        } else if (quality == MediaQuality.HD_720) {
            videoPool.firstOrNull { it.qualityLabel == "720p" && it.type.contains("mp4") }
                ?: videoPool.firstOrNull { it.qualityLabel == "720p" }
                ?: videoPool.filter { it.type.startsWith("video/") && it.type.contains("mp4") }
                    .maxByOrNull { parseResolutionHeight(it.qualityLabel) }
                ?: videoPool.firstOrNull { it.type.startsWith("video/") }
        } else {
            // MAX quality (prefer muxed video+audio streams; fallback to adaptive if muxed absent)
            videoPool.filter { it.type.startsWith("video/") && it.type.contains("mp4") }
                .maxByOrNull { parseResolutionHeight(it.qualityLabel) }
                ?: videoPool.filter { it.type.startsWith("video/") }
                    .maxByOrNull { parseResolutionHeight(it.qualityLabel) }
        }

        if (chosenStream == null || chosenStream.url.isBlank()) return null

        val streamUrl = chosenStream.url
        val sanitizedContainer = chosenStream.container.replace(Regex("[^a-zA-Z0-9]"), "").lowercase()
        val ext = if (isAudioOnly) {
            if (chosenStream.type.contains("mp4") || sanitizedContainer == "m4a") "m4a" else "webm"
        } else {
            if (sanitizedContainer.isNotBlank()) sanitizedContainer else "mp4"
        }

        val qualitySuffix = if (!isAudioOnly && chosenStream.qualityLabel.isNotBlank()) {
            "_${chosenStream.qualityLabel}"
        } else ""

        val suggestedFilename = "${safeTitle}${qualitySuffix}.${ext}"

        return SocialMediaAsset(
            originalUrl = originalUrl,
            platform = SocialPlatform.YOUTUBE,
            title = title,
            streamUrl = streamUrl,
            thumbnailUrl = thumbnailUrl,
            durationSeconds = durationSeconds,
            isAudioOnly = isAudioOnly,
            suggestedFilename = suggestedFilename
        )
    }

    private fun extractArrayContent(json: String, key: String): String? {
        val keyRegex = Regex("\"${Regex.escape(key)}\"\\s*:\\s*\\[")
        val match = keyRegex.find(json) ?: return null
        val bracketStart = match.range.last

        var depth = 0
        var inString = false
        var escapeNext = false
        var bracketEnd = -1
        for (i in bracketStart until json.length) {
            val c = json[i]
            if (escapeNext) {
                escapeNext = false
                continue
            }
            if (c == '\\' && inString) {
                escapeNext = true
                continue
            }
            if (c == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                if (c == '[') {
                    depth++
                } else if (c == ']') {
                    depth--
                    if (depth == 0) {
                        bracketEnd = i
                        break
                    }
                }
            }
        }

        return if (bracketEnd != -1) {
            json.substring(bracketStart + 1, bracketEnd)
        } else null
    }

    internal fun parseInvidiousFormats(json: String): List<InvidiousFormat> {
        return parseInvidiousFormatArray(json, "formatStreams") +
            parseInvidiousFormatArray(json, "adaptiveFormats")
    }

    private fun parseInvidiousFormatArray(json: String, key: String): List<InvidiousFormat> {
        val result = mutableListOf<InvidiousFormat>()
        val arrayContent = extractArrayContent(json, key) ?: return result

        var depth = 0
        var inString = false
        var escapeNext = false
        var objStart = -1
        for (i in arrayContent.indices) {
            val c = arrayContent[i]
            if (escapeNext) {
                escapeNext = false
                continue
            }
            if (c == '\\' && inString) {
                escapeNext = true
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
                        val obj = arrayContent.substring(objStart + 1, i)
                        objStart = -1

                        var url: String? = null
                        val urlM = Pattern.compile("\"url\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])+)\"").matcher(obj)
                        if (urlM.find()) {
                            url = unescapeJson(urlM.group(1) ?: "")
                        }

                        if (!url.isNullOrBlank() && (url.startsWith("https://", true) || url.startsWith("http://", true))) {
                            var type = ""
                            val typeM = Pattern.compile("\"type\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])+)\"").matcher(obj)
                            if (typeM.find()) {
                                type = unescapeJson(typeM.group(1) ?: "")
                            }

                            var qualityLabel = ""
                            val qlM = Pattern.compile("\"qualityLabel\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])+)\"").matcher(obj)
                            if (qlM.find()) {
                                qualityLabel = unescapeJson(qlM.group(1) ?: "")
                            }

                            var bitrate: Long = 0
                            val brM = Pattern.compile("\"bitrate\"\\s*:\\s*\"?(\\d+)\"?").matcher(obj)
                            if (brM.find()) {
                                bitrate = brM.group(1)?.toLongOrNull() ?: 0L
                            }

                            var container = ""
                            val ctM = Pattern.compile("\"container\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])+)\"").matcher(obj)
                            if (ctM.find()) {
                                container = unescapeJson(ctM.group(1) ?: "")
                            }

                            result.add(InvidiousFormat(url, type, qualityLabel, bitrate, container))
                        }
                    }
                }
            }
        }
        return result
    }

    private fun parseResolutionHeight(qualityLabel: String): Int {
        val m = Pattern.compile("(\\d+)p").matcher(qualityLabel)
        return if (m.find()) m.group(1)?.toIntOrNull() ?: 0 else 0
    }

    private suspend fun fetchHealthyYouTubeInstances(): List<String> {
        val req = Request.Builder()
            .url("https://api.invidious.io/instances.json?sort_by=health")
            .addHeader("User-Agent", BROWSER_USER_AGENT)
            .get()
            .build()

        return try {
            executeCancellable(req).use { response ->
                if (!response.isSuccessful) return emptyList()
                val body = response.body?.string() ?: return emptyList()
                parseInvidiousDirectory(body)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }

    internal fun parseInvidiousDirectory(json: String): List<String> {
        val instances = mutableListOf<String>()
        val uriRegex = Regex("\"uri\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])+)\"")
        for (match in uriRegex.findAll(json)) {
            val uri = unescapeJson(match.groupValues[1])
            if (uri.startsWith("https://")) {
                instances.add(uri)
                if (instances.size >= MAX_DYNAMIC_YOUTUBE_INSTANCES) break
            }
        }
        return instances
    }

    private suspend fun queryResolverInstance(
        instanceUrl: String,
        targetUrl: String,
        platform: SocialPlatform,
        quality: MediaQuality
    ): SocialMediaAsset? {
        val baseUrl = if (instanceUrl.endsWith("/")) instanceUrl else "$instanceUrl/"
        val requestUrl = baseUrl // Cobalt accepts POST /

        val isAudioOnly = quality == MediaQuality.AUDIO_ONLY
        val downloadMode = if (isAudioOnly) "audio" else "auto"

        val jsonPayload = """
            {
              "url": "${escapeJson(targetUrl)}",
              "videoQuality": "${quality.apiValue}",
              "audioFormat": "mp3",
              "downloadMode": "$downloadMode"
            }
        """.trimIndent()

        val body = jsonPayload.toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url(requestUrl)
            .addHeader("Accept", "application/json")
            .addHeader("Content-Type", "application/json")
            .addHeader("User-Agent", "DualBoost-Downloader/1.0 (Android)")
            .post(body)
            .build()

        executeCancellable(request).use { response ->
            if (!response.isSuccessful) {
                Log.w(TAG, "Instance returned HTTP ${response.code}")
                return null
            }

            val responseBody = response.body?.string() ?: return null
            return parseCobaltResponse(responseBody, targetUrl, platform, isAudioOnly)
        }
    }

    /**
     * Pure Kotlin JSON parser to maintain 100% JVM unit test compatibility
     * without Android JSONObject stubs.
     */
    internal fun parseCobaltResponse(
        json: String,
        originalUrl: String,
        platform: SocialPlatform,
        isAudioOnly: Boolean
    ): SocialMediaAsset? {
        val status = Regex("\"status\"\\s*:\\s*\"([^\"]+)\"").find(json)?.groupValues?.getOrNull(1)?.lowercase()
        if (status == "error" || status == "local-processing") {
            return null
        }

        var streamUrl: String? = null
        val urlMatch = Pattern.compile("\"url\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])+)\"").matcher(json)
        if (urlMatch.find()) {
            streamUrl = urlMatch.group(1)?.let { unescapeJson(it) }
        }

        if (streamUrl == null) {
            val pickerContent = extractArrayContent(json, "picker")
            if (pickerContent != null) {
                val pickerUrlMatch = Pattern.compile("\"url\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])+)\"").matcher(pickerContent)
                if (pickerUrlMatch.find()) {
                    streamUrl = pickerUrlMatch.group(1)?.let { unescapeJson(it) }
                }
            }
        }

        if (streamUrl.isNullOrBlank() || (!streamUrl.startsWith("https://", true) && !streamUrl.startsWith("http://", true))) {
            return null
        }

        var filename: String? = null
        val filenameMatch = Pattern.compile("\"filename\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])+)\"").matcher(json)
        if (filenameMatch.find()) {
            filename = filenameMatch.group(1)?.let { unescapeJson(it) }
        }

        val ext = if (isAudioOnly) "mp3" else "mp4"
        val fallbackName = "${platform.name.lowercase()}_${System.currentTimeMillis()}.$ext"
        val suggestedFilename = filename?.takeIf { it.isNotBlank() } ?: fallbackName
        val title = suggestedFilename.substringBeforeLast('.')

        return SocialMediaAsset(
            originalUrl = originalUrl,
            platform = platform,
            title = title,
            streamUrl = streamUrl,
            isAudioOnly = isAudioOnly,
            suggestedFilename = suggestedFilename
        )
    }

    /**
     * Scrapes public Instagram HTML for og:video / og:title tags directly on-device.
     */
    fun scrapeInstagramDirectly(url: String): Result<SocialMediaAsset> {
        val request = Request.Builder()
            .url(url)
            .addHeader("User-Agent", BROWSER_USER_AGENT)
            .addHeader("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return Result.failure(IOException("Couldn't open this Instagram post. Make sure it's public and try again."))
                }

                val html = response.body?.string() ?: return Result.failure(IOException("Instagram didn't send back the video. Please try again."))

                var videoUrl: String? = null
                val m1 = OG_VIDEO_PATTERN_1.matcher(html)
                if (m1.find()) {
                    videoUrl = m1.group(1)
                } else {
                    val m2 = OG_VIDEO_PATTERN_2.matcher(html)
                    if (m2.find()) {
                        videoUrl = m2.group(1)
                    }
                }

                if (videoUrl.isNullOrBlank()) {
                    return Result.failure(IOException("Couldn't find a video in this Instagram post. Make sure it's public."))
                }

                val cleanStreamUrl = unescapeHtml(videoUrl)

                var title = "Instagram Reel"
                val titleMatcher = OG_TITLE_PATTERN.matcher(html)
                if (titleMatcher.find()) {
                    titleMatcher.group(1)?.let { title = unescapeHtml(it) }
                }

                val filename = "instagram_reel_${System.currentTimeMillis()}.mp4"

                Result.success(
                    SocialMediaAsset(
                        originalUrl = url,
                        platform = SocialPlatform.INSTAGRAM,
                        title = title,
                        streamUrl = cleanStreamUrl,
                        isAudioOnly = false,
                        suggestedFilename = filename
                    )
                )
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun escapeJson(s: String): String = DownloadHistoryItem.escape(s)

    private fun unescapeJson(s: String): String = DownloadHistoryItem.unescape(s)

    private fun unescapeHtml(s: String): String {
        return s.replace("&amp;", "&")
            .replace("&#x26;", "&", ignoreCase = true)
            .replace("&#038;", "&")
            .replace("&#38;", "&")
            .replace("&#x2F;", "/", ignoreCase = true)
            .replace("&#47;", "/")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&#x27;", "'", ignoreCase = true)
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
    }
}
