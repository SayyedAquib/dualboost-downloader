package com.dualboost.downloader.ui.theme

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dualboost.downloader.R
import com.dualboost.downloader.ui.StudioSurfaceColors
import com.dualboost.downloader.ui.resolveStudioSurfaceColors

internal val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF4CC9FF),
    onPrimary = Color(0xFF002636),
    primaryContainer = Color(0xFF083E58),
    onPrimaryContainer = Color(0xFFC8EEFF),

    secondary = Color(0xFFB4C6E6),
    onSecondary = Color(0xFF16253E),
    secondaryContainer = Color(0xFF233044),
    onSecondaryContainer = Color(0xFFDCE6F7),

    tertiary = Color(0xFFA88FFF),
    onTertiary = Color(0xFF241357),
    tertiaryContainer = Color(0xFF392B68),
    onTertiaryContainer = Color(0xFFEBE3FF),

    background = Color(0xFF0C1016),
    onBackground = Color(0xFFEDF1F7),
    surface = Color(0xFF0C1016),
    onSurface = Color(0xFFEDF1F7),
    surfaceVariant = Color(0xFF28303E),
    onSurfaceVariant = Color(0xFF9AA6B8),
    surfaceContainerLowest = Color(0xFF0A0D12),
    surfaceContainerLow = Color(0xFF10141B),
    surfaceContainer = Color(0xFF151A22),
    surfaceContainerHigh = Color(0xFF1C222D),
    surfaceContainerHighest = Color(0xFF252D3B),
    surfaceBright = Color(0xFF303949),
    surfaceDim = Color(0xFF0A0D12),
    outline = Color(0xFF707D91),
    outlineVariant = Color(0xFF27303D),

    primaryFixed = Color(0xFFC8EEFF),
    primaryFixedDim = Color(0xFF4CC9FF),
    onPrimaryFixed = Color(0xFF001D2B),
    onPrimaryFixedVariant = Color(0xFF083E58),
    secondaryFixed = Color(0xFFDCE6F7),
    secondaryFixedDim = Color(0xFFB4C6E6),
    onSecondaryFixed = Color(0xFF0E1B30),
    onSecondaryFixedVariant = Color(0xFF233044),
    tertiaryFixed = Color(0xFFEBE3FF),
    tertiaryFixedDim = Color(0xFFA88FFF),
    onTertiaryFixed = Color(0xFF1B0C45),
    onTertiaryFixedVariant = Color(0xFF392B68),

    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF7A1D1B),
    onErrorContainer = Color(0xFFFFDAD6)
)

internal val LightColorScheme = lightColorScheme(
    primary = Color(0xFF006FB8),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD6EEFF),
    onPrimaryContainer = Color(0xFF001E33),

    secondary = Color(0xFF445572),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE2E9F4),
    onSecondaryContainer = Color(0xFF13223A),

    tertiary = Color(0xFF5D3FD3),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFECE6FF),
    onTertiaryContainer = Color(0xFF1F1054),

    background = Color(0xFFF1F4F9),
    onBackground = Color(0xFF11161F),
    surface = Color(0xFFF1F4F9),
    onSurface = Color(0xFF11161F),
    surfaceVariant = Color(0xFFE1E6EF),
    onSurfaceVariant = Color(0xFF515E72),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF3F6FA),
    surfaceContainer = Color(0xFFEBEEF4),
    surfaceContainerHigh = Color(0xFFE5EAF2),
    surfaceContainerHighest = Color(0xFFDCE2EC),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFD4DBE6),
    outline = Color(0xFF6A778B),
    outlineVariant = Color(0xFFC8D0DC),

    primaryFixed = Color(0xFFD6EEFF),
    primaryFixedDim = Color(0xFF4CC9FF),
    onPrimaryFixed = Color(0xFF001E33),
    onPrimaryFixedVariant = Color(0xFF004F82),
    secondaryFixed = Color(0xFFE2E9F4),
    secondaryFixedDim = Color(0xFFB4C6E6),
    onSecondaryFixed = Color(0xFF13223A),
    onSecondaryFixedVariant = Color(0xFF2B3B54),
    tertiaryFixed = Color(0xFFECE6FF),
    tertiaryFixedDim = Color(0xFFA88FFF),
    onTertiaryFixed = Color(0xFF1F1054),
    onTertiaryFixedVariant = Color(0xFF3E2699),

    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002)
)

internal val DualBoostShapes = Shapes(
    extraSmall = ShapeDefaults.ExtraSmall,
    small = ShapeDefaults.Small,
    medium = ShapeDefaults.Medium,
    large = ShapeDefaults.Large,
    largeIncreased = ShapeDefaults.LargeIncreased,
    extraLarge = ShapeDefaults.ExtraLarge,
    extraLargeIncreased = ShapeDefaults.ExtraLargeIncreased,
    extraExtraLarge = ShapeDefaults.ExtraExtraLarge
)

@OptIn(ExperimentalTextApi::class)
private val BaseFontFamily = FontFamily(
    Font(
        resId = R.font.plus_jakarta_sans,
        weight = FontWeight.Normal,
        variationSettings = FontVariation.Settings(FontVariation.weight(400))
    ),
    Font(
        resId = R.font.plus_jakarta_sans,
        weight = FontWeight.Medium,
        variationSettings = FontVariation.Settings(FontVariation.weight(500))
    ),
    Font(
        resId = R.font.plus_jakarta_sans,
        weight = FontWeight.SemiBold,
        variationSettings = FontVariation.Settings(FontVariation.weight(600))
    ),
    Font(
        resId = R.font.plus_jakarta_sans,
        weight = FontWeight.Bold,
        variationSettings = FontVariation.Settings(FontVariation.weight(700))
    )
)

internal val DualBoostTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = BaseFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 36.sp,
        lineHeight = 40.sp,
        letterSpacing = (-0.8).sp
    ),
    displaySmallEmphasized = TextStyle(
        fontFamily = BaseFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 38.sp,
        lineHeight = 42.sp,
        letterSpacing = (-1.0).sp,
        fontFeatureSettings = "tnum"
    ),
    headlineSmall = TextStyle(
        fontFamily = BaseFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.4).sp
    ),
    headlineSmallEmphasized = TextStyle(
        fontFamily = BaseFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.5).sp,
        fontFeatureSettings = "tnum"
    ),
    titleLarge = TextStyle(
        fontFamily = BaseFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.3).sp
    ),
    titleLargeEmphasized = TextStyle(
        fontFamily = BaseFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 21.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.35).sp
    ),
    titleMedium = TextStyle(
        fontFamily = BaseFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.15).sp
    ),
    titleMediumEmphasized = TextStyle(
        fontFamily = BaseFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.2).sp
    ),
    titleSmall = TextStyle(
        fontFamily = BaseFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.05).sp
    ),
    titleSmallEmphasized = TextStyle(
        fontFamily = BaseFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.1).sp
    ),
    bodyLarge = TextStyle(
        fontFamily = BaseFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = BaseFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.05.sp
    ),
    bodySmall = TextStyle(
        fontFamily = BaseFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.5.sp,
        lineHeight = 17.sp,
        letterSpacing = 0.1.sp
    ),
    labelLarge = TextStyle(
        fontFamily = BaseFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.sp
    ),
    labelLargeEmphasized = TextStyle(
        fontFamily = BaseFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.sp
    ),
    labelMedium = TextStyle(
        fontFamily = BaseFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.15.sp
    ),
    labelMediumEmphasized = TextStyle(
        fontFamily = BaseFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.1.sp
    ),
    labelSmall = TextStyle(
        fontFamily = BaseFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.5.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.15.sp
    ),
    labelSmallEmphasized = TextStyle(
        fontFamily = BaseFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.5.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.1.sp
    )
)

/**
 * Concentric precision radius family so nested controls harmonize with parent cards
 * across both phone portrait and compact landscape tiles.
 */
object DualBoostRadii {
    val Card = RoundedCornerShape(22.dp)
    val CompactCard = RoundedCornerShape(18.dp)
    val Banner = RoundedCornerShape(16.dp)
    val Control = RoundedCornerShape(14.dp)
    val Inset = RoundedCornerShape(12.dp)
    val Chip = RoundedCornerShape(10.dp)
}

val LocalIsDarkTheme = compositionLocalOf { false }

/**
 * Calibrated studio surface & hairline helpers for both Obsidian Dark and Porcelain Light modes.
 */
object DualBoostSurfaces {
    @Composable
    @ReadOnlyComposable
    fun current(): StudioSurfaceColors {
        return resolveStudioSurfaceColors(isDark = LocalIsDarkTheme.current, scheme = MaterialTheme.colorScheme)
    }

    @Composable
    @ReadOnlyComposable
    fun canvas(): Color = current().canvas

    @Composable
    @ReadOnlyComposable
    fun card(): Color = current().card

    @Composable
    @ReadOnlyComposable
    fun insetWell(): Color = current().insetWell

    @Composable
    @ReadOnlyComposable
    fun pill(): Color = current().pill

    @Composable
    @ReadOnlyComposable
    fun standbyTile(): Color = current().standbyTile

    @Composable
    @ReadOnlyComposable
    fun sheet(): Color = current().sheet

    @Composable
    @ReadOnlyComposable
    fun dialog(): Color = current().dialog

    @Composable
    @ReadOnlyComposable
    fun divider(): Color = current().divider

    @Composable
    @ReadOnlyComposable
    fun cardBorder(): BorderStroke {
        val s = current()
        return BorderStroke(
            width = 1.dp,
            brush = Brush.verticalGradient(listOf(s.borderTop, s.borderBottom))
        )
    }

    @Composable
    @ReadOnlyComposable
    fun accentCardBorder(accent: Color): BorderStroke {
        val isDark = LocalIsDarkTheme.current
        return BorderStroke(
            width = 1.dp,
            brush = Brush.verticalGradient(
                listOf(
                    accent.copy(alpha = if (isDark) 0.36f else 0.28f),
                    accent.copy(alpha = if (isDark) 0.12f else 0.10f)
                )
            )
        )
    }

    @Composable
    @ReadOnlyComposable
    fun subtleControlBorder(): BorderStroke {
        val isDark = LocalIsDarkTheme.current
        val c = if (isDark) Color.White.copy(alpha = 0.09f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f)
        return BorderStroke(width = 1.dp, color = c)
    }
}

/**
 * Wraps an expressive shape-morphing [IconButton] with a Material 3 1.5.0 anchored [PlainTooltip].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExpressiveTooltipIconButton(
    tooltip: String,
    onClick: () -> Unit,
    modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier,
    content: @Composable () -> Unit
) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(tooltip) } },
        state = rememberTooltipState()
    ) {
        IconButton(
            onClick = onClick,
            shapes = IconButtonDefaults.shapes(),
            modifier = modifier,
            content = content
        )
    }
}

@Composable
fun DualBoostTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    CompositionLocalProvider(LocalIsDarkTheme provides darkTheme) {
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            motionScheme = MotionScheme.expressive(),
            shapes = DualBoostShapes,
            typography = DualBoostTypography,
            content = content
        )
    }
}
