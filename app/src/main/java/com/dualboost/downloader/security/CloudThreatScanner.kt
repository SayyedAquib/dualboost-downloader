package com.dualboost.downloader.security

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Cloud threat intelligence client. Queries Google Safe Browsing / Web Risk
 * or threat intelligence endpoints with graceful zero-latency fallback.
 */
class CloudThreatScanner(
    private val okHttpClient: OkHttpClient,
    private val apiKeyProvider: () -> String?,
    private val apiEndpointOverride: String? = null
) {
    companion object {
        private const val DEFAULT_SAFE_BROWSING_ENDPOINT =
            "https://safebrowsing.googleapis.com/v4/threatMatches:find"
    }

    private val shortTimeoutClient: OkHttpClient = okHttpClient.newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .callTimeout(4, TimeUnit.SECONDS)
        .build()

    suspend fun checkUrlReputation(url: String): ThreatAssessment = withContext(Dispatchers.IO) {
        val apiKey = apiKeyProvider()?.trim()
        if (apiKey.isNullOrEmpty()) {
            return@withContext ThreatAssessment.clean()
        }

        try {
            val encodedKey = URLEncoder.encode(apiKey, StandardCharsets.UTF_8.name())
            val endpoint = apiEndpointOverride ?: "$DEFAULT_SAFE_BROWSING_ENDPOINT?key=$encodedKey"
            val requestBodyJson = buildRequestBody(url)
            val request = Request.Builder()
                .url(endpoint)
                .post(requestBodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            val call = shortTimeoutClient.newCall(request)
            val response = suspendCancellableCoroutine<Response> { cont ->
                cont.invokeOnCancellation { runCatching { call.cancel() } }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (cont.isActive) cont.resumeWithException(e)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        if (cont.isActive) {
                            cont.resume(response)
                        } else {
                            response.close()
                        }
                    }
                })
            }

            response.use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext ThreatAssessment.clean()
                }
                val bodyStr = resp.body?.string() ?: return@withContext ThreatAssessment.clean()
                return@withContext parseThreatResponse(bodyStr, url)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Graceful fallback: Never block downloads due to network timeouts or cloud downtime
            ThreatAssessment.clean()
        }
    }

    private fun parseThreatResponse(bodyStr: String, targetUrl: String): ThreatAssessment {
        if (bodyStr.contains("\"matches\"") && bodyStr.contains("\"threatType\"")) {
            val threatType = Regex(""""threatType"\s*:\s*"([^"]+)"""").find(bodyStr)?.groupValues?.getOrNull(1) ?: "MALWARE"
            val platform = Regex(""""platformType"\s*:\s*"([^"]+)"""").find(bodyStr)?.groupValues?.getOrNull(1) ?: "ANY_PLATFORM"
            return ThreatAssessment(
                isThreat = true,
                threatType = ThreatType.CLOUD_FLAGGED_MALWARE,
                severity = ThreatSeverity.CRITICAL,
                description = "URL flagged by Cloud Threat Intelligence ($threatType on $platform).",
                originalTarget = targetUrl,
                disguisedTarget = null
            )
        }
        return ThreatAssessment.clean()
    }

    private fun buildRequestBody(targetUrl: String): String {
        val safeUrl = buildString(targetUrl.length + 16) {
            for (ch in targetUrl) {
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
        return """
            {
              "client": {
                "clientId": "dualboost-downloader",
                "clientVersion": "1.0.0"
              },
              "threatInfo": {
                "threatTypes": ["MALWARE", "SOCIAL_ENGINEERING", "UNWANTED_SOFTWARE", "POTENTIALLY_HARMFUL_APPLICATION"],
                "platformTypes": ["ANDROID", "ANY_PLATFORM"],
                "threatEntryTypes": ["URL"],
                "threatEntries": [
                  {"url": "$safeUrl"}
                ]
              }
            }
        """.trimIndent()
    }
}
