package com.dualboost.downloader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.dualboost.downloader.ui.DualBoostLayoutRules
import com.dualboost.downloader.ui.resolveBrandMarkColors
import com.dualboost.downloader.ui.resolveHeroTileStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Seam1UiLayoutAndMarkTddTest {

    @Test
    fun testResolveHeroTileStyle_DarkModeBrightPastelContainer_DropsToDarkBalancedCard() {
        val darkCard = Color(0xFF171B20)
        val brightPastelLavender = Color(0xFFD7D9FF)
        val accentViolet = Color(0xFFB5B8FF)

        val style = resolveHeroTileStyle(
            isDark = true,
            isDynamicPalette = true,
            containerToken = brightPastelLavender,
            accentToken = accentViolet,
            onAccentToken = Color(0xFF1B1F4B),
            onContainerToken = Color(0xFF1B1F4B),
            cardColor = darkCard,
            onSurfaceColor = Color(0xFFE6E9ED),
            fallbackIconFg = Color(0xFF0F0A1A)
        )

        assertTrue("Bright pastel dark tertiaryContainer must trigger muted dark fallback", style.isMutedFallback)
        assertTrue(
            "Fallback dark tile container luminance must stay dark (< 0.15), was ${style.containerColor.luminance()}",
            style.containerColor.luminance() < 0.15f
        )
        assertEquals(Color(0xFFE6E9ED), style.contentColor)

        // Monochrome Android 17 dark tertiaryContainer (~#9B9B9B, lum ~0.32) or mid-gray (~#888888, lum ~0.24)
        val midGray = Color(0xFF888888)
        val grayStyle = resolveHeroTileStyle(
            isDark = true,
            isDynamicPalette = true,
            containerToken = midGray,
            accentToken = Color(0xFFD0D0D0),
            onAccentToken = Color(0xFF1A1A1A),
            onContainerToken = Color(0xFF1A1A1A),
            cardColor = darkCard,
            onSurfaceColor = Color(0xFFE6E9ED),
            fallbackIconFg = Color(0xFF0F0A1A)
        )
        assertTrue("Mid-gray dark container (~0.24 lum) must also trigger dark fallback", grayStyle.isMutedFallback)
    }

    @Test
    fun testResolveHeroTileStyle_LightMode_PreservesPastelContainer() {
        val pastelSky = Color(0xFFC7E8FF)
        val style = resolveHeroTileStyle(
            isDark = false,
            isDynamicPalette = true,
            containerToken = pastelSky,
            accentToken = Color(0xFF006494),
            onAccentToken = Color.White,
            onContainerToken = Color(0xFF001E2F),
            cardColor = Color.White,
            onSurfaceColor = Color(0xFF15191E),
            fallbackIconFg = Color.White
        )

        assertFalse(style.isMutedFallback)
        assertEquals(pastelSky, style.containerColor)
        assertEquals(Color(0xFF001E2F), style.contentColor)
    }

    @Test
    fun testUseTwoPaneLayout_Follows600dpBreakpoint() {
        assertFalse(DualBoostLayoutRules.useTwoPaneLayout(412))
        assertFalse(DualBoostLayoutRules.useTwoPaneLayout(599))
        assertTrue(DualBoostLayoutRules.useTwoPaneLayout(600))
        assertTrue(DualBoostLayoutRules.useTwoPaneLayout(915))
    }

    @Test
    fun testResolveBrandMarkColors_LightModeEnrichesMutedMonetHue() {
        val mutedSlateWifi = Color(0xFF547282)
        val mutedSlateCell = Color(0xFF6B6E84)

        val resolved = resolveBrandMarkColors(
            isDark = false,
            isDynamicPalette = true,
            wifiColor = mutedSlateWifi,
            cellularColor = mutedSlateCell
        )

        // Wi-Fi wing should visibly shift brighter/more cerulean (higher blue-minus-red separation than muted slate)
        val originalChroma = mutedSlateWifi.blue - mutedSlateWifi.red
        val resolvedChroma = resolved.wifiColor.blue - resolved.wifiColor.red
        assertTrue("Expected richer blue chroma in TopBar brand mark: $resolvedChroma vs $originalChroma", resolvedChroma > originalChroma + 0.10f)
        assertTrue("Cellular wing should remain distinct from Wi-Fi wing", resolved.cellularColor != resolved.wifiColor)
    }
}
