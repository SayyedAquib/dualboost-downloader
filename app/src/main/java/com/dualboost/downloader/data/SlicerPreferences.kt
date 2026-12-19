package com.dualboost.downloader.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.dualboost.downloader.security.CredentialStorageMode
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.WeakHashMap

object SlicerPreferences {

    private const val TAG = "SlicerPreferences"
    private const val PREFS_NAME = "dualboost_settings_encrypted"
    private const val LEGACY_PREFS_NAME = "dualboost_settings"
    private const val KEY_SLICER_URL = "cloud_slicer_url"
    private const val KEY_SLICER_SECRET = "cloud_slicer_secret"

    private data class CachedPrefs(
        val prefs: SharedPreferences,
        val mode: CredentialStorageMode
    )

    private val prefsCache = WeakHashMap<Context, CachedPrefs>()

    @Volatile
    var lastStorageMode: CredentialStorageMode = CredentialStorageMode.UNINITIALIZED
        private set

    // SEC-AUDIT C-1: Android Keystore-backed AES-256 encrypted credential storage (cached per Context)
    @Synchronized
    private fun getPrefs(context: Context): SharedPreferences {
        val cacheKey = context.applicationContext ?: context
        prefsCache[cacheKey]?.let {
            lastStorageMode = it.mode
            return it.prefs
        }

        val resolved = try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            val encPrefs = EncryptedSharedPreferences.create(
                context,
                PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
            // One-time migration from legacy plaintext SharedPreferences
            migrateLegacyPrefs(context, encPrefs)
            CachedPrefs(encPrefs, CredentialStorageMode.KEYSTORE_ENCRYPTED)
        } catch (e: Exception) {
            // Fallback to standard SharedPreferences if Keystore is broken (rare)
            Log.e(TAG, "EncryptedSharedPreferences init failed, falling back: ${e.message}")
            CachedPrefs(
                context.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE),
                CredentialStorageMode.FALLBACK_PLAINTEXT
            )
        }
        prefsCache[cacheKey] = resolved
        lastStorageMode = resolved.mode
        return resolved.prefs
    }

    private fun migrateLegacyPrefs(context: Context, encPrefs: SharedPreferences) {
        val legacy = context.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
        val legacyUrl = legacy.getString(KEY_SLICER_URL, null)
        val legacySecret = legacy.getString(KEY_SLICER_SECRET, null)
        if (legacyUrl != null || legacySecret != null) {
            val migrated = encPrefs.edit().apply {
                if (legacyUrl != null && encPrefs.getString(KEY_SLICER_URL, null) == null) {
                    putString(KEY_SLICER_URL, legacyUrl)
                }
                if (legacySecret != null && encPrefs.getString(KEY_SLICER_SECRET, null) == null) {
                    putString(KEY_SLICER_SECRET, legacySecret)
                }
            }.commit()
            // Wipe legacy plaintext credentials only after encrypted commit succeeds
            if (migrated) {
                legacy.edit().clear().commit()
            }
        }
    }

    val DEFAULT_SLICER_URL: String
        get() = try {
            com.dualboost.downloader.BuildConfig.DEFAULT_SLICER_URL.trim()
        } catch (_: Throwable) {
            ""
        }

    val DEFAULT_SLICER_SECRET: String
        get() = try {
            com.dualboost.downloader.BuildConfig.DEFAULT_SLICER_SECRET.trim()
        } catch (_: Throwable) {
            ""
        }

    fun getSlicerUrl(context: Context): String {
        val stored = getPrefs(context).getString(KEY_SLICER_URL, null)
        if (!stored.isNullOrBlank()) return stored.trim()
        return DEFAULT_SLICER_URL
    }

    fun setSlicerUrl(context: Context, url: String) {
        getPrefs(context).edit().putString(KEY_SLICER_URL, url.trim()).apply()
    }

    fun getSlicerSecret(context: Context): String {
        val stored = getPrefs(context).getString(KEY_SLICER_SECRET, null)
        if (!stored.isNullOrBlank()) return stored.trim()
        return DEFAULT_SLICER_SECRET
    }

    fun setSlicerSecret(context: Context, secret: String) {
        getPrefs(context).edit().putString(KEY_SLICER_SECRET, secret.trim()).apply()
    }

    fun buildSlicedUrl(slicerBaseUrl: String, targetUrl: String, @Suppress("UNUSED_PARAMETER") secretKey: String? = null): String {
        val cleanBase = slicerBaseUrl.trim().trimEnd('/')
        val encodedUrl = URLEncoder.encode(targetUrl.trim(), StandardCharsets.UTF_8.name())
        val endpoint = if (cleanBase.endsWith("/slice")) cleanBase else "$cleanBase/slice"
        return "$endpoint?url=$encodedUrl"
    }

    const val WORKER_SCRIPT_SOURCE = """/**
 * DualBoost Cloud Slicer - Cloudflare Worker (Hardened Production Build)
 * Accelerates HTTP Range-capable streams across dual-network (Wi-Fi + 5G) clients
 * and returns HTTP 501 (instead of amplifying bandwidth) when upstream lacks Range support.
 *
 * Security: Auth-First Fail-Closed, Anti-SSRF, Strict IPv4/IPv6 + DoH Checks, DoS Bounds.
 */

function timingSafeEqual(a, b) {
  if (typeof a !== "string" || typeof b !== "string") return false;
  const enc = new TextEncoder();
  const bufA = enc.encode(a);
  const bufB = enc.encode(b);
  if (bufA.byteLength !== bufB.byteLength) return false;
  let diff = 0;
  for (let i = 0; i < bufA.byteLength; i++) {
    diff |= bufA[i] ^ bufB[i];
  }
  return diff === 0;
}

function isProhibitedIpv4(o1, o2, o3, o4) {
  if (o1 === 127)
    return { isPrivate: true, reason: "Loopback IPv4 addresses prohibited" };
  if (o1 === 10)
    return {
      isPrivate: true,
      reason: "Private RFC 1918 IPv4 addresses prohibited",
    };
  if (o1 === 172 && o2 >= 16 && o2 <= 31)
    return {
      isPrivate: true,
      reason: "Private RFC 1918 IPv4 addresses prohibited",
    };
  if (o1 === 192 && o2 === 168)
    return {
      isPrivate: true,
      reason: "Private RFC 1918 IPv4 addresses prohibited",
    };
  if (o1 === 169 && o2 === 254)
    return {
      isPrivate: true,
      reason: "Link-local and cloud metadata IPs prohibited",
    };
  if (o1 === 100 && o2 >= 64 && o2 <= 127)
    return { isPrivate: true, reason: "Carrier-Grade NAT IPs prohibited" };
  if (o1 === 198 && (o2 === 18 || o2 === 19))
    return { isPrivate: true, reason: "Benchmark network IPs prohibited" };
  if (o1 >= 224)
    return { isPrivate: true, reason: "Multicast or reserved IPv4 addresses prohibited" };
  if (o1 === 0)
    return { isPrivate: true, reason: "Invalid or zero target IP address" };
  return { isPrivate: false };
}

function parseIpv4String(ipStr) {
  const parts = ipStr.split(".");
  if (parts.length !== 4) return null;
  if (parts.some((p) => !/^\d{1,3}${'$'}/.test(p))) return null;
  const nums = parts.map((p) => Number(p));
  if (nums.some((n) => !Number.isInteger(n) || n < 0 || n > 255)) return null;
  return nums;
}

function expandIpv6ToWords(rawIp6) {
  let clean = rawIp6.toLowerCase().replace(/^\[|\]${'$'}/g, "").trim();
  const zoneIdx = clean.indexOf("%");
  if (zoneIdx !== -1) clean = clean.slice(0, zoneIdx);

  // Convert trailing dotted-quad IPv4 suffix into two 16-bit hex words
  const lastColon = clean.lastIndexOf(":");
  if (lastColon !== -1 && clean.slice(lastColon + 1).includes(".")) {
    const v4 = parseIpv4String(clean.slice(lastColon + 1));
    if (!v4) return null;
    const w1 = ((v4[0] << 8) | v4[1]).toString(16);
    const w2 = ((v4[2] << 8) | v4[3]).toString(16);
    clean = clean.slice(0, lastColon + 1) + w1 + ":" + w2;
  }

  const halves = clean.split("::");
  if (halves.length > 2) return null;
  const left = halves[0] ? halves[0].split(":").filter(Boolean) : [];
  const right = halves.length === 2 && halves[1] ? halves[1].split(":").filter(Boolean) : [];
  const missing = halves.length === 2 ? 8 - (left.length + right.length) : 0;
  if (missing < 0 || (halves.length === 1 && left.length !== 8)) return null;
  const full = [...left, ...Array(missing).fill("0"), ...right];
  if (full.length !== 8) return null;
  const words = full.map((g) => (/^[0-9a-f]{1,4}${'$'}/.test(g) ? parseInt(g, 16) : NaN));
  if (words.some((w) => isNaN(w) || w < 0 || w > 0xffff)) return null;
  return words;
}

function isProhibitedIpv6(rawIp6) {
  const words = expandIpv6ToWords(rawIp6);
  if (!words) {
    return { isPrivate: true, reason: "Invalid IPv6 address syntax" };
  }
  const [w0, w1, w2, w3, w4, w5, w6, w7] = words;
  const isAllZeroPrefix = w0 === 0 && w1 === 0 && w2 === 0 && w3 === 0 && w4 === 0;

  // :: unspecified or ::1 loopback
  if (isAllZeroPrefix && w5 === 0 && w6 === 0 && (w7 === 0 || w7 === 1)) {
    return { isPrivate: true, reason: "Loopback or unspecified IPv6 address prohibited" };
  }
  // IPv4-mapped (::ffff:0:0/96) or legacy IPv4-compatible (::/96)
  if (isAllZeroPrefix && (w5 === 0xffff || w5 === 0)) {
    const o1 = (w6 >> 8) & 0xff;
    const o2 = w6 & 0xff;
    const o3 = (w7 >> 8) & 0xff;
    const o4 = w7 & 0xff;
    const v4Check = isProhibitedIpv4(o1, o2, o3, o4);
    if (v4Check.isPrivate || w5 === 0) {
      return { isPrivate: true, reason: v4Check.reason || "Deprecated IPv4-compatible IPv6 address prohibited" };
    }
  }
  // Discard prefix 100::/64
  if (w0 === 0x0100 && w1 === 0 && w2 === 0 && w3 === 0) {
    return { isPrivate: true, reason: "Discard IPv6 prefix prohibited" };
  }
  // NAT64 well-known (64:ff9b::/96) and local-use (64:ff9b:1::/48)
  if (w0 === 0x0064 && w1 === 0xff9b && ((w2 === 0 && w3 === 0 && w4 === 0 && w5 === 0) || w2 === 0x0001)) {
    return { isPrivate: true, reason: "NAT64 prefix prohibited" };
  }
  // Teredo 2001:0000::/32
  if (w0 === 0x2001 && w1 === 0x0000) {
    return { isPrivate: true, reason: "Teredo IPv6 prefix prohibited" };
  }
  // Documentation 2001:db8::/32
  if (w0 === 0x2001 && w1 === 0x0db8) {
    return { isPrivate: true, reason: "Documentation IPv6 prefix prohibited" };
  }
  // 6to4 2002::/16
  if (w0 === 0x2002) {
    return { isPrivate: true, reason: "6to4 prefix prohibited" };
  }
  // Unique local fc00::/7
  if ((w0 & 0xfe00) === 0xfc00) {
    return { isPrivate: true, reason: "Unique local IPv6 address prohibited" };
  }
  // Link-local fe80::/10
  if ((w0 & 0xffc0) === 0xfe80) {
    return { isPrivate: true, reason: "Link-local IPv6 address prohibited" };
  }
  // Multicast ff00::/8
  if ((w0 & 0xff00) === 0xff00) {
    return { isPrivate: true, reason: "Multicast IPv6 address prohibited" };
  }
  return { isPrivate: false };
}

function validateTargetUrl(rawUrl) {
  let parsed;
  try {
    parsed = new URL(rawUrl);
  } catch (_) {
    return { valid: false, error: "Invalid URL syntax" };
  }

  if (parsed.protocol !== "http:" && parsed.protocol !== "https:") {
    return {
      valid: false,
      error: "Prohibited protocol: Only HTTP and HTTPS are permitted",
    };
  }

  const port = parsed.port;
  if (port && port !== "80" && port !== "443") {
    return {
      valid: false,
      error:
        "Prohibited port (" +
        port +
        "): Only standard web ports (80, 443) are permitted",
    };
  }

  const hostname = parsed.hostname.toLowerCase();
  const blockedHostnames = [
    "localhost",
    "metadata.google.internal",
    "instance-data",
    "169.254.169.254",
  ];
  if (blockedHostnames.includes(hostname)) {
    return {
      valid: false,
      error: "Access to internal or metadata host is strictly prohibited",
    };
  }

  const blockedDynamicDns = [
    "nip.io",
    "sslip.io",
    "xip.io",
    "localtest.me",
    "vcap.me",
    "lvh.me",
  ];
  for (const service of blockedDynamicDns) {
    if (hostname === service || hostname.endsWith("." + service)) {
      return {
        valid: false,
        error: "Dynamic DNS service (" + service + ") is prohibited",
      };
    }
  }

  const blockedTlds = [
    ".local",
    ".internal",
    ".lan",
    ".home",
    ".corp",
    ".intra",
  ];
  for (const tld of blockedTlds) {
    if (hostname.endsWith(tld)) {
      return {
        valid: false,
        error: "Internal TLD (" + tld + ") is prohibited",
      };
    }
  }

  const ipv4Match = hostname.match(
    /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})${'$'}/,
  );
  if (ipv4Match) {
    const o1 = parseInt(ipv4Match[1], 10);
    const o2 = parseInt(ipv4Match[2], 10);
    const o3 = parseInt(ipv4Match[3], 10);
    const o4 = parseInt(ipv4Match[4], 10);
    const check = isProhibitedIpv4(o1, o2, o3, o4);
    if (check.isPrivate) {
      return { valid: false, error: check.reason };
    }
  }

  if (hostname.startsWith("[")) {
    const check = isProhibitedIpv6(hostname);
    if (check.isPrivate) {
      return { valid: false, error: check.reason };
    }
  }

  return { valid: true, parsed };
}

async function verifyDnsResolution(hostname) {
  if (/^(\d{1,3}\.){3}\d{1,3}${'$'}/.test(hostname)) {
    return { valid: true };
  }
  if (hostname.startsWith("[")) {
    return { valid: !isProhibitedIpv6(hostname).isPrivate };
  }
  try {
    const [resA, resAAAA] = await Promise.all([
      fetch(
        "https://cloudflare-dns.com/dns-query?name=" +
          encodeURIComponent(hostname) +
          "&type=A",
        { headers: { Accept: "application/dns-json" } },
      ),
      fetch(
        "https://cloudflare-dns.com/dns-query?name=" +
          encodeURIComponent(hostname) +
          "&type=AAAA",
        { headers: { Accept: "application/dns-json" } },
      ),
    ]);

    if (!resA.ok || !resAAAA.ok) {
      return {
        valid: false,
        error: "Fail-closed: DNS resolution failed upstream",
      };
    }

    const dataA = await resA.json();
    if (typeof dataA.Status === "number" && dataA.Status !== 0) {
      return {
        valid: false,
        error: "Fail-closed: DNS A lookup returned non-zero status",
      };
    }
    if (dataA.Answer && Array.isArray(dataA.Answer)) {
      for (const ans of dataA.Answer) {
        if (ans.type === 1 && ans.data) {
          const parts = parseIpv4String(ans.data);
          if (parts) {
            const check = isProhibitedIpv4(parts[0], parts[1], parts[2], parts[3]);
            if (check.isPrivate) {
              return {
                valid: false,
                error: "DNS Rebinding: Hostname resolves to prohibited private IPv4",
              };
            }
          }
        }
      }
    }

    const dataAAAA = await resAAAA.json();
    if (typeof dataAAAA.Status === "number" && dataAAAA.Status !== 0) {
      return {
        valid: false,
        error: "Fail-closed: DNS AAAA lookup returned non-zero status",
      };
    }
    if (dataAAAA.Answer && Array.isArray(dataAAAA.Answer)) {
      for (const ans of dataAAAA.Answer) {
        if (ans.type === 28 && ans.data) {
          const check = isProhibitedIpv6(ans.data);
          if (check.isPrivate) {
            return {
              valid: false,
              error: "DNS Rebinding: Hostname resolves to prohibited IPv6",
            };
          }
        }
      }
    }
    return { valid: true };
  } catch (err) {
    return { valid: false, error: "Fail-closed: DNS resolution error" };
  }
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);

    // SEC-AUDIT M-1: Public health check ping (does not disclose secret presence)
    if (url.pathname === "/health") {
      return new Response(
        JSON.stringify({
          status: "ok",
          service: "DualBoost Cloud Slicer",
          version: "1.2.1-hardened",
          timestamp: Date.now(),
        }),
        {
          headers: {
            "Content-Type": "application/json",
            "Access-Control-Allow-Origin": "*",
          },
        },
      );
    }

    if (request.method === "OPTIONS") {
      return new Response(null, {
        headers: {
          "Access-Control-Allow-Origin": "*",
          "Access-Control-Allow-Methods": "GET, HEAD, OPTIONS",
          "Access-Control-Allow-Headers": "Range, X-Slicer-Key, Content-Type",
        },
      });
    }

    const configuredKey = env?.SECRET_KEY;
    if (!configuredKey || configuredKey.trim() === "") {
      return new Response(
        JSON.stringify({
          error: "Slicer Configuration Error",
          message: "Worker authentication is not configured.",
        }),
        {
          status: 500,
          headers: {
            "Content-Type": "application/json",
            "Access-Control-Allow-Origin": "*",
          },
        },
      );
    }

    // Authenticate BEFORE parsing target URL or issuing outbound DoH lookups
    const clientKey = request.headers.get("X-Slicer-Key");
    if (!clientKey || !timingSafeEqual(clientKey, configuredKey)) {
      return new Response(
        "Unauthorized: Missing or invalid X-Slicer-Key header",
        {
          status: 401,
          headers: { "Access-Control-Allow-Origin": "*" },
        },
      );
    }

    if (request.method !== "GET" && request.method !== "HEAD") {
      return new Response("Method Not Allowed", {
        status: 405,
        headers: {
          Allow: "GET, HEAD, OPTIONS",
          "Access-Control-Allow-Origin": "*",
        },
      });
    }

    const targetUrl = url.searchParams.get("url");
    if (!targetUrl) {
      return new Response(
        "DualBoost Cloud Slicer: Missing target URL parameter (?url=https://...)",
        {
          status: 400,
          headers: { "Access-Control-Allow-Origin": "*" },
        },
      );
    }

    const ssrfCheck = validateTargetUrl(targetUrl);
    if (!ssrfCheck.valid) {
      return new Response(
        `DualBoost Cloud Slicer Security Alert: ${'$'}{ssrfCheck.error}`,
        {
          status: 403,
          headers: { "Access-Control-Allow-Origin": "*" },
        },
      );
    }

    const dnsCheck = await verifyDnsResolution(ssrfCheck.parsed.hostname);
    if (!dnsCheck.valid) {
      return new Response(
        `DualBoost Cloud Slicer Security Alert: ${'$'}{dnsCheck.error}`,
        {
          status: 403,
          headers: { "Access-Control-Allow-Origin": "*" },
        },
      );
    }

    const resolvedHostname = ssrfCheck.parsed.hostname;

    const rangeHeader = request.headers.get("Range");
    if (rangeHeader && !/^bytes=(\d+-\d*|-\d+)${'$'}/i.test(rangeHeader.trim())) {
      return new Response("Bad Request: Malformed or multi-range header", {
        status: 400,
        headers: { "Access-Control-Allow-Origin": "*" },
      });
    }

    if (!rangeHeader) {
      // SEC-AUDIT M-2: Enforce redirect: 'manual' to prevent SSRF redirect bypass
      let response;
      try {
        response = await fetch(targetUrl, {
          method: request.method,
          redirect: "manual",
          headers: {
            "User-Agent":
              "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
          },
          cf: {
            resolveOverride: resolvedHostname,
          },
        });
      } catch (_) {
        return new Response(JSON.stringify({ error: "Upstream fetch failed" }), {
          status: 502,
          headers: {
            "Content-Type": "application/json",
            "Access-Control-Allow-Origin": "*",
          },
        });
      }

      if (response.status >= 300 && response.status < 400) {
        try {
          await response.body?.cancel();
        } catch (_) {}
        return new Response(
          "DualBoost Cloud Slicer Security Alert: Upstream redirects prohibited",
          {
            status: 403,
            headers: { "Access-Control-Allow-Origin": "*" },
          },
        );
      }

      const newHeaders = new Headers(response.headers);
      newHeaders.set("Access-Control-Allow-Origin", "*");
      return new Response(response.body, {
        status: response.status,
        headers: newHeaders,
      });
    }

    // SEC-AUDIT M-2: Forward Range with redirect: 'manual'
    let forwardResponse;
    try {
      forwardResponse = await fetch(targetUrl, {
        method: "GET",
        redirect: "manual",
        headers: {
          "User-Agent":
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
          Range: rangeHeader.trim(),
        },
        cf: {
          resolveOverride: resolvedHostname,
        },
      });
    } catch (_) {
      return new Response(JSON.stringify({ error: "Upstream fetch failed" }), {
        status: 502,
        headers: {
          "Content-Type": "application/json",
          "Access-Control-Allow-Origin": "*",
        },
      });
    }

    if (forwardResponse.status >= 300 && forwardResponse.status < 400) {
      try {
        await forwardResponse.body?.cancel();
      } catch (_) {}
      return new Response(
        "DualBoost Cloud Slicer Security Alert: Upstream redirects prohibited",
        {
          status: 403,
          headers: { "Access-Control-Allow-Origin": "*" },
        },
      );
    }

    if (forwardResponse.status === 206) {
      const newHeaders = new Headers(forwardResponse.headers);
      newHeaders.set("Access-Control-Allow-Origin", "*");
      newHeaders.set("Accept-Ranges", "bytes");
      return new Response(forwardResponse.body, {
        status: 206,
        headers: newHeaders,
      });
    }

    // SEC-AUDIT M-6: If origin does NOT honor Range (e.g. returns 200 instead of 206),
    // cancel upstream body immediately to prevent O(n^2) bandwidth amplification!
    try {
      await forwardResponse.body?.cancel();
    } catch (_) {}
    return new Response(
      "DualBoost Cloud Slicer: Upstream origin does not support HTTP Range requests",
      {
        status: 501,
        statusText: "Not Implemented",
        headers: {
          "X-Slicer-Error": "Upstream does not support Range requests",
          "Access-Control-Allow-Origin": "*",
        },
      },
    );
  },
};
"""
}