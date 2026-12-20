package com.dualboost.downloader

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontListFontFamily
import com.dualboost.downloader.ui.theme.DualBoostTypography
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TypographyAndCardFamilyTddTest {

    @Test
    fun testDualBoostTypography_UsesBundledSignatureFontFamily() {
        assertNotEquals(FontFamily.SansSerif, DualBoostTypography.titleLargeEmphasized.fontFamily)
        assertTrue(
            "Expected bundled FontListFontFamily (Plus Jakarta Sans), got ${DualBoostTypography.titleLargeEmphasized.fontFamily}",
            DualBoostTypography.titleLargeEmphasized.fontFamily is FontListFontFamily
        )
        assertEquals(
            DualBoostTypography.titleLargeEmphasized.fontFamily,
            DualBoostTypography.bodyMedium.fontFamily
        )
    }

    @Test
    fun testDualBoostTypography_PreservesTabularNumeralsOnSpeedStyles() {
        assertEquals("tnum", DualBoostTypography.displaySmallEmphasized.fontFeatureSettings)
        assertEquals("tnum", DualBoostTypography.headlineSmallEmphasized.fontFeatureSettings)
    }
}
