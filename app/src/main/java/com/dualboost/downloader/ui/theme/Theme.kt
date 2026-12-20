package com.dualboost.downloader.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

internal val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF6BD6FF),
    onPrimary = Color(0xFF003549),
    primaryContainer = Color(0xFF004D69),
    onPrimaryContainer = Color(0xFFC6EAFF),

    secondary = Color(0xFFB4C8F8),
    onSecondary = Color(0xFF172B54),
    secondaryContainer = Color(0xFF2B3B5C),
    onSecondaryContainer = Color(0xFFDCE5F9),

    tertiary = Color(0xFFC8B6FF),
    onTertiary = Color(0xFF331C68),
    tertiaryContainer = Color(0xFF4A3580),
    onTertiaryContainer = Color(0xFFEBE1FF),

    background = Color(0xFF0B0E11),
    onBackground = Color(0xFFE6E9ED),
    surface = Color(0xFF0B0E11),
    onSurface = Color(0xFFE6E9ED),
    surfaceVariant = Color(0xFF3A414A),
    onSurfaceVariant = Color(0xFF9DA7B3),
    surfaceContainerLowest = Color(0xFF090B0E),
    surfaceContainerLow = Color(0xFF12161B),
    surfaceContainer = Color(0xFF171B20),
    surfaceContainerHigh = Color(0xFF20252C),
    surfaceContainerHighest = Color(0xFF2B313A),
    surfaceBright = Color(0xFF323943),
    surfaceDim = Color(0xFF090B0E),
    outline = Color(0xFF7B8591),
    outlineVariant = Color(0xFF30363E),

    primaryFixed = Color(0xFFC6EAFF),
    primaryFixedDim = Color(0xFF6BD6FF),
    onPrimaryFixed = Color(0xFF001E2B),
    onPrimaryFixedVariant = Color(0xFF004D69),
    secondaryFixed = Color(0xFFDCE5F9),
    secondaryFixedDim = Color(0xFFB4C8F8),
    onSecondaryFixed = Color(0xFF0F1D3A),
    onSecondaryFixedVariant = Color(0xFF2B3B5C),
    tertiaryFixed = Color(0xFFEBE1FF),
    tertiaryFixedDim = Color(0xFFC8B6FF),
    onTertiaryFixed = Color(0xFF200E4B),
    onTertiaryFixedVariant = Color(0xFF4A3580),

    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFFFDAD6)
)

internal val LightColorScheme = lightColorScheme(
    primary = Color(0xFF00658A),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFC6EAFF),
    onPrimaryContainer = Color(0xFF001E2B),

    secondary = Color(0xFF465A85),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDCE5F9),
    onSecondaryContainer = Color(0xFF0F1D3A),

    tertiary = Color(0xFF644CA2),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFEBE1FF),
    onTertiaryContainer = Color(0xFF200E4B),

    background = Color(0xFFF5F7FA),
    onBackground = Color(0xFF15191E),
    surface = Color(0xFFF5F7FA),
    onSurface = Color(0xFF15191E),
    surfaceVariant = Color(0xFFDCE2EA),
    onSurfaceVariant = Color(0xFF535D68),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFEFF2F7),
    surfaceContainer = Color(0xFFE8ECF2),
    surfaceContainerHigh = Color(0xFFE2E7EE),
    surfaceContainerHighest = Color(0xFFDCE2EA),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFD5DCE4),
    outline = Color(0xFF6D7681),
    outlineVariant = Color(0xFFC5CDD6),

    primaryFixed = Color(0xFFC6EAFF),
    primaryFixedDim = Color(0xFF6BD6FF),
    onPrimaryFixed = Color(0xFF001E2B),
    onPrimaryFixedVariant = Color(0xFF004D69),
    secondaryFixed = Color(0xFFDCE5F9),
    secondaryFixedDim = Color(0xFFB4C8F8),
    onSecondaryFixed = Color(0xFF0F1D3A),
    onSecondaryFixedVariant = Color(0xFF2B3B5C),
    tertiaryFixed = Color(0xFFEBE1FF),
    tertiaryFixedDim = Color(0xFFC8B6FF),
    onTertiaryFixed = Color(0xFF200E4B),
    onTertiaryFixedVariant = Color(0xFF4A3580),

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

private val BaseFontFamily = FontFamily.SansSerif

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
 * Tonal surface tier helpers for Rich Material 3 Expressive Monet layering:
 * - Light Mode: crisp white floating cards over a soft wallpaper-tinted Monet canvas.
 * - Dark Mode: lifted Monet charcoal cards over a deep rich Monet charcoal canvas.
 */
object DualBoostSurfaces {
    @Composable
    @ReadOnlyComposable
    fun canvas(): Color {
        val scheme = MaterialTheme.colorScheme
        return if (isSystemInDarkTheme()) scheme.surfaceContainerLowest else scheme.surfaceContainer
    }

    @Composable
    @ReadOnlyComposable
    fun card(): Color {
        val scheme = MaterialTheme.colorScheme
        return if (isSystemInDarkTheme()) scheme.surfaceContainer else scheme.surfaceContainerLowest
    }

    @Composable
    @ReadOnlyComposable
    fun insetWell(): Color {
        val scheme = MaterialTheme.colorScheme
        return if (isSystemInDarkTheme()) scheme.surfaceContainerHigh else scheme.surfaceContainerLow
    }

    @Composable
    @ReadOnlyComposable
    fun pill(): Color {
        val scheme = MaterialTheme.colorScheme
        return if (isSystemInDarkTheme()) scheme.surfaceContainerHighest else scheme.surfaceContainerHigh
    }

    @Composable
    @ReadOnlyComposable
    fun standbyTile(): Color {
        val scheme = MaterialTheme.colorScheme
        return if (isSystemInDarkTheme()) scheme.surfaceContainerLow else scheme.surfaceContainerLowest.copy(alpha = 0.72f)
    }

    @Composable
    @ReadOnlyComposable
    fun sheet(): Color {
        val scheme = MaterialTheme.colorScheme
        return if (isSystemInDarkTheme()) scheme.surfaceContainer else scheme.surfaceContainerLowest
    }

    @Composable
    @ReadOnlyComposable
    fun dialog(): Color {
        val scheme = MaterialTheme.colorScheme
        return if (isSystemInDarkTheme()) scheme.surfaceContainer else scheme.surfaceContainerLowest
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

    MaterialExpressiveTheme(
        colorScheme = colorScheme,
        motionScheme = MotionScheme.expressive(),
        shapes = DualBoostShapes,
        typography = DualBoostTypography,
        content = content
    )
}
