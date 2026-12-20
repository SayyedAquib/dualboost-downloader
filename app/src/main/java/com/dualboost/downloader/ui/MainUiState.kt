package com.dualboost.downloader.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import com.dualboost.downloader.data.DownloadState
import com.dualboost.downloader.engine.DualDownloaderEngine
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Explicit clipboard suggestion state replacing paired `hasClipboardContent: Boolean`
 * and `detectedClipboardUrl: String?` flows.
 */
sealed class ClipboardSuggestionState {
    object Hidden : ClipboardSuggestionState()
    object TextAvailable : ClipboardSuggestionState()
    data class UrlDetected(val url: String) : ClipboardSuggestionState()

    val isVisible: Boolean
        get() = this !is Hidden
}

/**
 * Explicit tri-state mode for Watch While Downloading (sequential video streaming),
 * replacing nullable `Boolean?` (`null` = Auto, `true` = On, `false` = Off).
 */
enum class SequentialStreamMode(val legacyValue: Boolean?) {
    AUTO(null),
    FORCE_ON(true),
    FORCE_OFF(false);

    companion object {
        fun fromLegacy(value: Boolean?): SequentialStreamMode {
            return when (value) {
                true -> FORCE_ON
                false -> FORCE_OFF
                null -> AUTO
            }
        }
    }
}

/**
 * Resolved presentation state for the "Watch While Downloading" toggle row.
 */
data class SequentialStreamUiState(
    val mode: SequentialStreamMode,
    val isAutoVideoUrl: Boolean,
    val isEffectiveSequential: Boolean,
    val statusText: String
) {
    val isManualOverride: Boolean
        get() = mode != SequentialStreamMode.AUTO

    companion object {
        fun resolve(mode: SequentialStreamMode, urlInput: String): SequentialStreamUiState {
            val isAutoVideo = mode == SequentialStreamMode.AUTO && DualDownloaderEngine.isVideoFile(urlInput)
            val isActive = mode == SequentialStreamMode.FORCE_ON || isAutoVideo
            val statusText = when (mode) {
                SequentialStreamMode.FORCE_ON -> "On • Downloads in order"
                SequentialStreamMode.FORCE_OFF -> "Off • Maximum speed"
                SequentialStreamMode.AUTO -> {
                    if (isAutoVideo) "Video detected • Ready to watch while downloading"
                    else "Auto for video links"
                }
            }
            return SequentialStreamUiState(
                mode = mode,
                isAutoVideoUrl = isAutoVideo,
                isEffectiveSequential = isActive,
                statusText = statusText
            )
        }
    }
}

/**
 * Explicit OEM battery exemption guidance lifecycle.
 */
enum class BatteryGuidanceState {
    NOT_REQUIRED,
    ACTION_REQUIRED,
    EXEMPTED,
    DISMISSED;

    val shouldShowBanner: Boolean
        get() = this == ACTION_REQUIRED

    fun canTransitionTo(next: BatteryGuidanceState): Boolean {
        if (this == next) return true
        return when (this) {
            NOT_REQUIRED -> false
            ACTION_REQUIRED -> next == EXEMPTED || next == DISMISSED
            EXEMPTED -> next == ACTION_REQUIRED
            DISMISSED -> next == EXEMPTED
        }
    }
}

/**
 * Explicit modal dialog coordinator preventing overlapping confirmation dialogs in [MainScreen].
 */
sealed class MainDialogState {
    object None : MainDialogState()

    data class ConfirmCancelOrDiscard(
        val fileName: String?,
        val isPaused: Boolean
    ) : MainDialogState()

    object ConfirmBackgroundExit : MainDialogState()
}

/**
 * Unified state machine for the primary download CTA button.
 * Combines enablement rules and button labeling into a single source of truth.
 */
sealed class PrimaryActionUiState(
    val label: String,
    val isEnabled: Boolean,
    val isResumeStyle: Boolean = false
) {
    data class ReadyToBoost(val url: String) : PrimaryActionUiState("Boost Download", isEnabled = true)
    data class ReadyToResume(val url: String) : PrimaryActionUiState("Resume Download", isEnabled = true, isResumeStyle = true)
    object Probing : PrimaryActionUiState("Probing Server...", isEnabled = false)
    object Downloading : PrimaryActionUiState("Boost Download", isEnabled = false)
    data class DisabledInvalidUrl(val isResume: Boolean) : PrimaryActionUiState(
        label = if (isResume) "Resume Download" else "Boost Download",
        isEnabled = false,
        isResumeStyle = isResume
    )

    companion object {
        fun resolve(state: DownloadState, rawInput: String): PrimaryActionUiState {
            val trimmed = rawInput.trim()
            val parsed = runCatching { trimmed.toHttpUrlOrNull() }.getOrNull()
            // Match app security policy (usesCleartextTraffic=false): accept valid HTTPS URLs only
            val isValidHttps = parsed != null && parsed.scheme.equals("https", ignoreCase = true)

            return when (state) {
                is DownloadState.Probing -> Probing
                is DownloadState.Downloading -> Downloading
                is DownloadState.Paused -> {
                    val matchesPausedUrl = state.url.isBlank() || trimmed.equals(state.url.trim(), ignoreCase = false)
                    if (!isValidHttps) {
                        DisabledInvalidUrl(isResume = matchesPausedUrl)
                    } else if (matchesPausedUrl) {
                        ReadyToResume(trimmed)
                    } else {
                        ReadyToBoost(trimmed)
                    }
                }
                else -> {
                    if (isValidHttps) ReadyToBoost(trimmed) else DisabledInvalidUrl(isResume = false)
                }
            }
        }
    }
}

/**
 * Responsive layout breakpoints matching `docs/DESIGN.md`.
 */
object DualBoostLayoutRules {
    const val TWO_PANE_MIN_WIDTH_DP = 600

    fun useTwoPaneLayout(widthDp: Int): Boolean = widthDp >= TWO_PANE_MIN_WIDTH_DP
}

/**
 * Resolved color bundle for an active Wi-Fi or Cellular hero tile.
 */
data class HeroTilePalette(
    val containerColor: Color,
    val iconBg: Color,
    val iconFg: Color,
    val contentColor: Color,
    val isMutedFallback: Boolean
)

/**
 * Protects Dark Mode hero tiles from bright pastel Monet containers (e.g. Android 17 `tertiaryContainer`),
 * keeping both active radio tiles optically balanced side-by-side.
 */
fun resolveHeroTileStyle(
    isDark: Boolean,
    isDynamicPalette: Boolean,
    containerToken: Color,
    accentToken: Color,
    onAccentToken: Color,
    onContainerToken: Color,
    cardColor: Color,
    onSurfaceColor: Color,
    fallbackIconFg: Color
): HeroTilePalette {
    val isLightInDark = isDynamicPalette && isDark && containerToken.luminance() > 0.18f
    val resolvedContainer = when {
        !isDynamicPalette -> lerp(cardColor, accentToken, if (isDark) 0.22f else 0.16f)
        isLightInDark -> lerp(cardColor, accentToken, 0.24f)
        else -> containerToken
    }
    val resolvedContent = when {
        !isDynamicPalette || isLightInDark -> onSurfaceColor
        else -> onContainerToken
    }
    return HeroTilePalette(
        containerColor = resolvedContainer,
        iconBg = accentToken,
        iconFg = if (isDynamicPalette) onAccentToken else fallbackIconFg,
        contentColor = resolvedContent,
        isMutedFallback = isLightInDark
    )
}

/**
 * Harmonized colors for the in-app 3-capsule `DualBoostBrandMark`.
 */
data class BrandMarkColors(
    val wifiColor: Color,
    val cellularColor: Color,
    val shaftColor: Color,
    val overlapLensColor: Color
)

/**
 * Gently boosts Monet TopBar brand mark saturation toward the vivid blue/cyan/violet launcher icon
 * so the in-app header feels visually connected to the home screen icon across Light and Dark modes.
 */
fun resolveBrandMarkColors(
    isDark: Boolean,
    isDynamicPalette: Boolean,
    wifiColor: Color,
    cellularColor: Color
): BrandMarkColors {
    val sigWifi = if (isDark) Color(0xFF42C2FF) else Color(0xFF1A73E8)
    val sigCell = if (isDark) Color(0xFFA282FF) else Color(0xFF673AB7)
    val sigShaft = if (isDark) Color(0xFF36DBF0) else Color(0xFF00B4DC)

    val blendedWifi = if (isDynamicPalette) lerp(wifiColor, sigWifi, 0.62f) else wifiColor
    val blendedCell = if (isDynamicPalette) lerp(cellularColor, sigCell, 0.62f) else cellularColor
    val shaft = if (isDynamicPalette) {
        lerp(blendedWifi, sigShaft, 0.55f)
    } else {
        lerp(blendedWifi, Color.White, if (isDark) 0.25f else 0.12f)
    }
    val overlap = lerp(
        lerp(blendedWifi, blendedCell, 0.5f),
        Color(0xFF1B1966),
        if (isDark) 0.42f else 0.52f
    )
    return BrandMarkColors(
        wifiColor = blendedWifi,
        cellularColor = blendedCell,
        shaftColor = shaft,
        overlapLensColor = overlap
    )
}

/**
 * Single live throughput sample for the dual-channel sparkline graph.
 */
data class SpeedSample(
    val wifiMBps: Double,
    val cellularMBps: Double
)

/**
 * Bounded FIFO ring buffer storing recent Wi-Fi and Cellular speeds for live sparkline rendering.
 */
class ThroughputHistoryBuffer(private val maxSamples: Int = 30) {
    private val ring = ArrayDeque<SpeedSample>()

    init {
        require(maxSamples > 0) { "maxSamples must be positive" }
    }

    @Synchronized
    fun record(wifiMBps: Double, cellularMBps: Double) {
        val safeWifi = if (wifiMBps.isFinite() && wifiMBps > 0.0) wifiMBps else 0.0
        val safeCell = if (cellularMBps.isFinite() && cellularMBps > 0.0) cellularMBps else 0.0
        if (ring.size >= maxSamples) {
            ring.removeFirst()
        }
        ring.addLast(SpeedSample(safeWifi, safeCell))
    }

    @Synchronized
    fun samples(): List<SpeedSample> = ring.toList()

    @Synchronized
    fun peakSpeedMBps(): Double {
        val maxVal = ring.maxOfOrNull { maxOf(it.wifiMBps, it.cellularMBps) } ?: 0.0
        return maxOf(1.0, maxVal)
    }

    @Synchronized
    fun reset() {
        ring.clear()
    }
}

/**
 * Precision surface hierarchy separating canvas, elevated architectural cards,
 * recessed wells, and top-lit hairline borders across both Light and Dark themes.
 */
data class StudioSurfaceColors(
    val canvas: Color,
    val card: Color,
    val insetWell: Color,
    val pill: Color,
    val standbyTile: Color,
    val sheet: Color,
    val dialog: Color,
    val borderTop: Color,
    val borderBottom: Color,
    val divider: Color
)

/**
 * Resolves calibrated studio surfaces harmonized with the active Material 3 color scheme
 * while preventing pitch-black OLED harshness in Dark Mode and washed-out gray cards in Light Mode.
 */
fun resolveStudioSurfaceColors(isDark: Boolean, scheme: ColorScheme): StudioSurfaceColors {
    return if (isDark) {
        val obsidianFloor = Color(0xFF0C1016)
        val obsidianCard = Color(0xFF151A22)
        val obsidianWell = Color(0xFF1C222D)
        val obsidianPill = Color(0xFF252D3B)
        val canvas = if (scheme.surfaceContainerLowest.luminance() < 0.002f) {
            lerp(scheme.surfaceContainerLowest, obsidianFloor, 0.78f)
        } else {
            lerp(scheme.surfaceContainerLowest, obsidianFloor, 0.42f)
        }
        val card = lerp(scheme.surfaceContainer, obsidianCard, 0.55f)
        val insetWell = lerp(scheme.surfaceContainerHigh, obsidianWell, 0.50f)
        val pill = lerp(scheme.surfaceContainerHighest, obsidianPill, 0.42f)
        StudioSurfaceColors(
            canvas = canvas,
            card = card,
            insetWell = insetWell,
            pill = pill,
            standbyTile = lerp(canvas, card, 0.52f),
            sheet = lerp(card, insetWell, 0.25f),
            dialog = lerp(card, insetWell, 0.35f),
            borderTop = Color.White.copy(alpha = 0.13f),
            borderBottom = Color.White.copy(alpha = 0.04f),
            divider = Color.White.copy(alpha = 0.075f)
        )
    } else {
        val porcelainCanvas = Color(0xFFF1F4F9)
        val porcelainWell = Color(0xFFF3F6FA)
        val porcelainPill = Color(0xFFE5EAF2)
        val canvas = lerp(scheme.surfaceContainerLow, porcelainCanvas, 0.55f)
        val card = lerp(scheme.surfaceContainerLowest, Color.White, 0.75f)
        val insetWell = lerp(scheme.surfaceContainerLow, porcelainWell, 0.55f)
        val pill = lerp(scheme.surfaceContainerHigh, porcelainPill, 0.45f)
        StudioSurfaceColors(
            canvas = canvas,
            card = card,
            insetWell = insetWell,
            pill = pill,
            standbyTile = lerp(canvas, card, 0.62f),
            sheet = card,
            dialog = card,
            borderTop = scheme.onSurface.copy(alpha = 0.085f),
            borderBottom = scheme.onSurface.copy(alpha = 0.055f),
            divider = scheme.onSurface.copy(alpha = 0.08f)
        )
    }
}

/**
 * Optically balanced Wi-Fi and Cellular accent colors used across hero tiles,
 * the convergence bridge, progress track, sparkline, and brand mark.
 */
data class ChannelAccentPair(
    val wifiAccent: Color,
    val cellularAccent: Color,
    val shaftAccent: Color,
    val overlapLens: Color
)

/**
 * Harmonizes dynamic Monet tokens toward precision cerulean (Wi-Fi) and iris-violet (Cellular)
 * so both channels always read with equal visual weight and WCAG AA contrast on any wallpaper,
 * while preserving user-selected custom [com.dualboost.downloader.data.StreamPalette] themes verbatim.
 */
fun resolveChannelAccentPair(
    isDark: Boolean,
    isDynamicPalette: Boolean,
    wifiToken: Color,
    cellularToken: Color
): ChannelAccentPair {
    if (!isDynamicPalette) {
        val shaft = lerp(wifiToken, if (isDark) Color.White else wifiToken, if (isDark) 0.20f else 0.0f)
        val overlap = lerp(lerp(wifiToken, cellularToken, 0.5f), Color(0xFF1A185E), if (isDark) 0.40f else 0.50f)
        return ChannelAccentPair(wifiToken, cellularToken, shaft, overlap)
    }

    val targetWifi = if (isDark) Color(0xFF4CC9FF) else Color(0xFF006FB8)
    val targetCell = if (isDark) Color(0xFFA086FF) else Color(0xFF5D3FD3)
    val targetShaft = if (isDark) Color(0xFF39DCF2) else Color(0xFF00A8D6)

    val wifiAccent = lerp(wifiToken, targetWifi, 0.72f)
    val cellularAccent = lerp(cellularToken, targetCell, 0.76f)
    val shaftAccent = lerp(wifiAccent, targetShaft, 0.58f)
    val overlap = lerp(
        lerp(wifiAccent, cellularAccent, 0.5f),
        Color(0xFF1B1966),
        if (isDark) 0.42f else 0.52f
    )
    return ChannelAccentPair(wifiAccent, cellularAccent, shaftAccent, overlap)
}

/**
 * Plain-English inline validation helper for the download link input field.
 */
object UrlInputValidation {
    fun resolve(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("http://", ignoreCase = true)) {
            return "Only HTTPS links are supported for security"
        }
        val parsed = runCatching { trimmed.toHttpUrlOrNull() }.getOrNull()
        val isValidHttps = parsed != null && parsed.scheme.equals("https", ignoreCase = true)
        return if (isValidHttps) null else "Enter a valid link starting with https://"
    }
}

/**
 * Converts common technical download errors into plain-English, actionable user messages.
 */
object FriendlyErrorFormatter {
    fun format(rawError: String): String {
        val cleaned = rawError.trim()
        if (cleaned.isEmpty()) return "Download stopped unexpectedly. Tap Retry to try again."
        val lower = cleaned.lowercase()
        return when {
            lower.contains("enospc") || lower.contains("no space left") ->
                "Not enough storage space. Free up space and tap Retry."
            lower.contains("unknownhost") || lower.contains("unable to resolve host") ->
                "Couldn't reach the server. Check your internet connection and tap Retry."
            lower.contains("timeout") || lower.contains("timed out") ->
                "Connection timed out. Tap Retry to resume where it left off."
            lower.contains("416") || lower.contains("byte range") || lower.contains("range not satisfiable") ->
                "This server blocked splitting. Tap Retry to continue cleanly."
            lower.contains("403") ->
                "This server blocked access (403). Try a fresh link or Retry."
            lower.contains("404") ->
                "File not found (404). Check that the link hasn't expired."
            lower.contains("429") ->
                "Too many requests (429). Wait a moment and tap Retry."
            else -> cleaned
        }
    }
}
