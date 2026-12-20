package com.dualboost.downloader.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dualboost.downloader.data.formatSpeed
import com.dualboost.downloader.data.formatSpeedComponents
import com.dualboost.downloader.ui.theme.DualBoostSurfaces

/**
 * Exact Compose Canvas counterpart to the adaptive launcher icon (`ic_launcher_foreground.xml`):
 * two rounded converging capsule streams (Wi-Fi + Cellular) meeting at an optical overlap lens,
 * paired with a centered vertical capsule shaft forming the DualBoost downward mark.
 */
@Composable
fun DualBoostBrandMark(
    wifiColor: Color,
    cellularColor: Color,
    accentShaftColor: Color,
    overlapLensColor: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val sx = size.width / 108f
        val sy = size.height / 108f
        val s = minOf(sx, sy)
        val diagStroke = 13.5f * s
        val shaftStroke = 12.2f * s
        val radius = 6.75f * s

        // Left diagonal capsule (Wi-Fi stream)
        drawLine(
            brush = Brush.linearGradient(
                colors = listOf(lerp(wifiColor, accentShaftColor, 0.2f), wifiColor),
                start = Offset(28f * s, 45f * s),
                end = Offset(54f * s, 71f * s)
            ),
            start = Offset(33f * s, 50f * s),
            end = Offset(54f * s, 71f * s),
            strokeWidth = diagStroke,
            cap = StrokeCap.Round
        )

        // Right diagonal capsule (Cellular stream)
        drawLine(
            brush = Brush.linearGradient(
                colors = listOf(cellularColor, lerp(cellularColor, wifiColor, 0.18f)),
                start = Offset(80f * s, 45f * s),
                end = Offset(54f * s, 71f * s)
            ),
            start = Offset(75f * s, 50f * s),
            end = Offset(54f * s, 71f * s),
            strokeWidth = diagStroke,
            cap = StrokeCap.Round
        )

        // Teardrop intersection lens (exact geometric match to ic_launcher_foreground.xml)
        val lens = Path().apply {
            moveTo(54f * s, 61.454f * s)
            lineTo(58.773f * s, 66.227f * s)
            arcTo(
                rect = Rect(
                    left = 54f * s - radius,
                    top = 71f * s - radius,
                    right = 54f * s + radius,
                    bottom = 71f * s + radius
                ),
                startAngleDegrees = -45f,
                sweepAngleDegrees = 270f,
                forceMoveTo = false
            )
            close()
        }
        drawPath(path = lens, color = overlapLensColor)

        // Top vertical capsule shaft
        drawLine(
            brush = Brush.verticalGradient(
                colors = listOf(accentShaftColor, lerp(accentShaftColor, wifiColor, 0.45f)),
                startY = 29.9f * s,
                endY = 55.1f * s
            ),
            start = Offset(54f * s, 36f * s),
            end = Offset(54f * s, 49f * s),
            strokeWidth = shaftStroke,
            cap = StrokeCap.Round
        )
    }
}

/**
 * Crisp 4-bar hardware capsule signal strength meter harmonized with tonal container surfaces.
 */
@Composable
fun SignalBarsIndicator(
    level: Int,
    isActive: Boolean,
    activeColor: Color,
    modifier: Modifier = Modifier,
    inactiveColor: Color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.22f)
) {
    val clamped = if (isActive) level.coerceIn(0, 4) else 0

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        val barHeights = listOf(6.dp, 10.dp, 14.dp, 18.dp)
        barHeights.forEachIndexed { idx, height ->
            val filled = isActive && idx < clamped
            val barColor by animateColorAsState(
                targetValue = if (filled) activeColor else inactiveColor,
                animationSpec = tween(220),
                label = "SignalBarColor$idx"
            )
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(height)
                    .clip(CircleShape)
                    .background(barColor)
            )
        }
    }
}

/**
 * Concise single-word signal quality label paired with [SignalBarsIndicator].
 */
fun signalQualityWord(level: Int): String = when (level) {
    4 -> "Excellent"
    3 -> "Good"
    2 -> "Fair"
    1 -> "Weak"
    else -> "Connecting"
}

/**
 * Monumental tabular speed readout using a single [Text] composable with [AnnotatedString]
 * so numeric value and unit carry distinct typographic hierarchy while preserving exact string semantics.
 */
@Composable
fun HeroSpeedReadout(
    speedMBps: Double,
    modifier: Modifier = Modifier,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
    unitColor: Color = MaterialTheme.colorScheme.onSurfaceVariant
) {
    val (valueText, unitText) = formatSpeedComponents(speedMBps.toFloat())
    val fullFormatted = formatSpeed(speedMBps)
    val displayText = if (fullFormatted == "$valueText $unitText") {
        buildAnnotatedString {
            withStyle(
                SpanStyle(
                    fontSize = 38.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-1.1).sp,
                    color = valueColor
                )
            ) {
                append(valueText)
            }
            append(" ")
            withStyle(
                SpanStyle(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.sp,
                    color = unitColor
                )
            ) {
                append(unitText)
            }
        }
    } else {
        buildAnnotatedString {
            withStyle(
                SpanStyle(
                    fontSize = 38.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-1.1).sp,
                    color = valueColor
                )
            ) {
                append(fullFormatted)
            }
        }
    }

    Text(
        text = displayText,
        style = MaterialTheme.typography.displaySmallEmphasized,
        maxLines = 1,
        modifier = modifier
    )
}

/**
 * Sculpted dual-channel capsule progress track featuring an optical seam separating
 * Wi-Fi and Cellular byte contributions so parallel bonding reads instantly.
 */
@Composable
fun DualChannelProgressTrack(
    progress: Float,
    wifiRatio: Float,
    cellularRatio: Float,
    wifiColor: Color,
    cellularColor: Color,
    modifier: Modifier = Modifier,
    trackColor: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
    height: Dp = 16.dp
) {
    val clampedProgress = progress.coerceIn(0f, 1f)
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(CircleShape)
    ) {
        val w = size.width
        val h = size.height
        val r = h / 2f

        drawRoundRect(
            color = trackColor,
            topLeft = Offset.Zero,
            size = Size(w, h),
            cornerRadius = CornerRadius(r, r)
        )

        val filledWidth = w * clampedProgress
        if (filledWidth <= 1f) return@Canvas

        val totalRatio = (wifiRatio + cellularRatio).coerceAtLeast(0.0001f)
        val normWifi = (wifiRatio / totalRatio).coerceIn(0f, 1f)
        val normCell = (cellularRatio / totalRatio).coerceIn(0f, 1f)

        val hasBoth = normWifi > 0.02f && normCell > 0.02f && filledWidth > 14.dp.toPx()
        val seam = if (hasBoth) 3.dp.toPx() else 0f

        if (hasBoth) {
            val wifiW = ((filledWidth - seam) * normWifi).coerceAtLeast(h * 0.5f)
            val cellW = (filledWidth - seam - wifiW).coerceAtLeast(0f)
            drawRoundRect(
                color = wifiColor,
                topLeft = Offset.Zero,
                size = Size(wifiW, h),
                cornerRadius = CornerRadius(r, r)
            )
            if (cellW > 0.5f) {
                drawRoundRect(
                    color = cellularColor,
                    topLeft = Offset(wifiW + seam, 0f),
                    size = Size(cellW, h),
                    cornerRadius = CornerRadius(r, r)
                )
            }
        } else {
            val dominantColor = if (normWifi >= normCell) wifiColor else cellularColor
            drawRoundRect(
                color = dominantColor,
                topLeft = Offset.Zero,
                size = Size(filledWidth, h),
                cornerRadius = CornerRadius(r, r)
            )
        }
    }
}

/**
 * Borderless tonal status pill with crisp vector icon replacing emoji/outlined chips.
 */
@Composable
fun StatusPillBadge(
    label: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    @DrawableRes iconRes: Int? = null
) {
    Surface(
        shape = CircleShape,
        color = containerColor,
        modifier = modifier
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp)
        ) {
            if (iconRes != null) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(13.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmallEmphasized,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Balanced single-line channel readout pill harmonized with its matching radio container hue.
 */
@Composable
fun ChannelTelemetryPill(
    label: String,
    @DrawableRes iconRes: Int,
    dotColor: Color,
    isActive: Boolean,
    modifier: Modifier = Modifier,
    activeContainerColor: Color = DualBoostSurfaces.insetWell(),
    activeContentColor: Color = MaterialTheme.colorScheme.onSurface
) {
    Surface(
        shape = CircleShape,
        color = if (isActive) activeContainerColor else DualBoostSurfaces.insetWell(),
        modifier = modifier
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(if (isActive) dotColor else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.28f))
            )
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = if (isActive) activeContentColor.copy(alpha = 0.85f) else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.42f),
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmallEmphasized.copy(
                    fontFeatureSettings = "tnum"
                ),
                color = if (isActive) activeContentColor else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.58f),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Minimal dual-line throughput sparkline showing live Wi-Fi vs Cellular speeds over recent samples.
 */
@Composable
fun DualChannelSparkline(
    samples: List<SpeedSample>,
    peakSpeedMBps: Double,
    wifiColor: Color,
    cellularColor: Color,
    modifier: Modifier = Modifier,
    height: Dp = 44.dp
) {
    val gridColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.14f)
    val safePeak = maxOf(1.0, if (peakSpeedMBps.isFinite()) peakSpeedMBps else 1.0)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(MaterialTheme.shapes.medium)
            .background(DualBoostSurfaces.insetWell())
    ) {
        val w = size.width
        val h = size.height
        val padY = 6.dp.toPx()
        val usableH = (h - padY * 2f).coerceAtLeast(1f)

        // Quiet mid reference line
        drawLine(
            color = gridColor,
            start = Offset(0f, h * 0.5f),
            end = Offset(w, h * 0.5f),
            strokeWidth = 1.dp.toPx()
        )

        if (samples.size < 2) return@Canvas
        val stepX = w / (samples.size - 1).coerceAtLeast(1)

        fun buildSeriesPath(selector: (SpeedSample) -> Double): Path {
            val p = Path()
            samples.forEachIndexed { idx, sample ->
                val v = selector(sample).coerceIn(0.0, safePeak)
                val x = idx * stepX
                val y = padY + usableH * (1f - (v / safePeak).toFloat())
                if (idx == 0) p.moveTo(x, y) else p.lineTo(x, y)
            }
            return p
        }

        val wifiPath = buildSeriesPath { it.wifiMBps }
        val cellPath = buildSeriesPath { it.cellularMBps }

        // Soft translucent fills under each curve
        val wifiFill = Path().apply {
            addPath(wifiPath)
            lineTo(w, h)
            lineTo(0f, h)
            close()
        }
        drawPath(wifiFill, brush = Brush.verticalGradient(listOf(wifiColor.copy(alpha = 0.22f), Color.Transparent)))

        val cellFill = Path().apply {
            addPath(cellPath)
            lineTo(w, h)
            lineTo(0f, h)
            close()
        }
        drawPath(cellFill, brush = Brush.verticalGradient(listOf(cellularColor.copy(alpha = 0.22f), Color.Transparent)))

        drawPath(
            path = wifiPath,
            color = wifiColor,
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
        )
        drawPath(
            path = cellPath,
            color = cellularColor,
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
        )
    }
}
