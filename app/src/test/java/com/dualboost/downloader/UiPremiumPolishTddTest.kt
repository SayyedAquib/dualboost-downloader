package com.dualboost.downloader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.dualboost.downloader.ui.resolveChannelAccentPair
import com.dualboost.downloader.ui.resolveStudioSurfaceColors
import com.dualboost.downloader.ui.theme.DarkColorScheme
import com.dualboost.downloader.ui.theme.LightColorScheme
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class UiPremiumPolishTddTest {

    private fun lum(c: Color): Double {
        fun ch(v: Float): Double {
            val d = v.toDouble()
            return if (d <= 0.04045) d / 12.92 else ((d + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * ch(c.red) + 0.7152 * ch(c.green) + 0.0722 * ch(c.blue)
    }

    private fun contrast(a: Color, b: Color): Double {
        val la = lum(a)
        val lb = lum(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    @Test
    fun testStudioSurfaceColors_DarkModeAvoidsPitchBlackAndSeparatesCardFromCanvas() {
        val pitchBlackMonet = DarkColorScheme.copy(
            surfaceContainerLowest = Color(0xFF000000),
            surfaceContainerLow = Color(0xFF101317),
            surfaceContainer = Color(0xFF161A20),
            surfaceContainerHigh = Color(0xFF20252E),
            surfaceContainerHighest = Color(0xFF2B323E)
        )
        val surfaces = resolveStudioSurfaceColors(isDark = true, scheme = pitchBlackMonet)

        assertTrue(
            "Dark canvas should stay rich obsidian (not harsh #000000), lum=${surfaces.canvas.luminance()}",
            surfaces.canvas.luminance() >= 0.002f && surfaces.canvas.luminance() < 0.015f
        )
        assertTrue(
            "Dark card must lift clearly above canvas",
            surfaces.card.luminance() > surfaces.canvas.luminance() + 0.003f
        )
        assertTrue(
            "Dark inset well must lift above card",
            surfaces.insetWell.luminance() > surfaces.card.luminance()
        )
        assertTrue(
            "Dark card text contrast must exceed WCAG AAA (7:1)",
            contrast(surfaces.card, pitchBlackMonet.onSurface) >= 7.0
        )
    }

    @Test
    fun testStudioSurfaceColors_LightModeUsesCrispWhiteCardsOverSoftPorcelainCanvas() {
        val surfaces = resolveStudioSurfaceColors(isDark = false, scheme = LightColorScheme)

        assertTrue(
            "Light card should be crisp bright white-ish surface, lum=${surfaces.card.luminance()}",
            surfaces.card.luminance() >= 0.96f
        )
        assertTrue(
            "Light canvas must sit noticeably below crisp card",
            surfaces.canvas.luminance() < surfaces.card.luminance() - 0.06f
        )
        assertTrue(
            "Light card text contrast must exceed WCAG AAA (7:1)",
            contrast(surfaces.card, LightColorScheme.onSurface) >= 7.0
        )
    }

    @Test
    fun testChannelAccentPair_StaysOpticallyBalancedOnMonochromeAndPastelMonet() {
        val darkCard = Color(0xFF151A22)
        val lightCard = Color(0xFFFFFFFF)

        // Monochrome gray dynamic Monet tokens
        val darkPair = resolveChannelAccentPair(
            isDark = true,
            isDynamicPalette = true,
            wifiToken = Color(0xFFAAAAAA),
            cellularToken = Color(0xFFD7D9FF)
        )
        assertNotEquals(darkPair.wifiAccent, darkPair.cellularAccent)
        assertTrue("Dark Wi-Fi accent contrast >= 4.5:1", contrast(darkPair.wifiAccent, darkCard) >= 4.5)
        assertTrue("Dark Cellular accent contrast >= 4.5:1", contrast(darkPair.cellularAccent, darkCard) >= 4.5)
        assertTrue(
            "Dark accents must be optically balanced in luminance",
            abs(darkPair.wifiAccent.luminance() - darkPair.cellularAccent.luminance()) < 0.25f
        )

        // Light mode muted slate Monet tokens
        val lightPair = resolveChannelAccentPair(
            isDark = false,
            isDynamicPalette = true,
            wifiToken = Color(0xFF547282),
            cellularToken = Color(0xFF6B6E84)
        )
        assertNotEquals(lightPair.wifiAccent, lightPair.cellularAccent)
        assertTrue("Light Wi-Fi accent contrast >= 4.5:1", contrast(lightPair.wifiAccent, lightCard) >= 4.5)
        assertTrue("Light Cellular accent contrast >= 4.5:1", contrast(lightPair.cellularAccent, lightCard) >= 4.5)
    }

    @Test
    fun testChannelAccentPair_PreservesCustomPaletteExactly() {
        val customWifi = Color(0xFF00E676)
        val customCell = Color(0xFFFFD54F)
        val pair = resolveChannelAccentPair(
            isDark = true,
            isDynamicPalette = false,
            wifiToken = customWifi,
            cellularToken = customCell
        )
        assertTrue(pair.wifiAccent == customWifi && pair.cellularAccent == customCell)
    }
}
