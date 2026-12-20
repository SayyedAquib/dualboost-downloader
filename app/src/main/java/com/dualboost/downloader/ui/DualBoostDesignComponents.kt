package com.dualboost.downloader.ui

import android.animation.ValueAnimator
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import com.dualboost.downloader.ui.theme.DualBoostIcons
import com.dualboost.downloader.ui.theme.DualBoostRadii
import com.dualboost.downloader.ui.theme.DualBoostSurfaces
import com.dualboost.downloader.ui.theme.LocalIsDarkTheme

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
                colors = listOf(lerp(wifiColor, accentShaftColor, 0.25f), wifiColor),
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
                colors = listOf(cellularColor, lerp(cellularColor, wifiColor, 0.16f)),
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
 * Architectural dual-lane convergence bridge visually uniting both physical radios
 * into a single accelerated download pipe above the composer card.
 */
@Composable
fun DualStreamConvergenceBridge(
    isWifiActive: Boolean,
    isCellularActive: Boolean,
    isTransferring: Boolean,
    wifiColor: Color,
    cellularColor: Color,
    modifier: Modifier = Modifier
) {
    val isDark = LocalIsDarkTheme.current
    val inactiveColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (isDark) 0.22f else 0.18f)
    val leftColor by animateColorAsState(
        targetValue = if (isWifiActive) wifiColor.copy(alpha = if (isTransferring) 0.85f else 0.58f) else inactiveColor,
        animationSpec = tween(280),
        label = "BridgeWifiColor"
    )
    val rightColor by animateColorAsState(
        targetValue = if (isCellularActive) cellularColor.copy(alpha = if (isTransferring) 0.85f else 0.58f) else inactiveColor,
        animationSpec = tween(280),
        label = "BridgeCellColor"
    )
    val bothActive = isWifiActive && isCellularActive
    val nexusColor by animateColorAsState(
        targetValue = when {
            bothActive -> lerp(wifiColor, cellularColor, 0.5f)
            isWifiActive -> wifiColor
            isCellularActive -> cellularColor
            else -> inactiveColor
        },
        animationSpec = tween(280),
        label = "BridgeNexusColor"
    )

    val animatorsEnabled = remember {
        runCatching { ValueAnimator.areAnimatorsEnabled() }.getOrDefault(true)
    }
    val animatePulse = shouldAnimateBridgePulse(
        isTransferring = isTransferring,
        animatorsEnabled = animatorsEnabled,
        isWifiActive = isWifiActive,
        isCellularActive = isCellularActive
    )
    val pulseFraction = if (animatePulse) {
        val transition = rememberInfiniteTransition(label = "BridgePulse")
        val progress by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1500, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "BridgePulseFraction"
        )
        progress
    } else {
        -1f
    }
    val pathMeasure = remember { PathMeasure() }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(26.dp)
    ) {
        val w = size.width
        val h = size.height
        val strokeWidth = if (isTransferring) 2.dp.toPx() else 1.5.dp.toPx()
        val dashEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()), 0f)

        val leftStartX = (w - 12.dp.toPx()) * 0.25f
        val rightStartX = w - leftStartX
        val centerX = w * 0.5f
        val endY = h

        val leftPath = Path().apply {
            moveTo(leftStartX, 0f)
            cubicTo(leftStartX, h * 0.65f, centerX, h * 0.25f, centerX, endY)
        }
        val rightPath = Path().apply {
            moveTo(rightStartX, 0f)
            cubicTo(rightStartX, h * 0.65f, centerX, h * 0.25f, centerX, endY)
        }

        drawPath(
            path = leftPath,
            color = leftColor,
            style = Stroke(
                width = strokeWidth,
                cap = StrokeCap.Round,
                pathEffect = if (isWifiActive) null else dashEffect
            )
        )
        drawPath(
            path = rightPath,
            color = rightColor,
            style = Stroke(
                width = strokeWidth,
                cap = StrokeCap.Round,
                pathEffect = if (isCellularActive) null else dashEffect
            )
        )

        if (animatePulse && pulseFraction >= 0f) {
            val fadeAlpha = kotlin.math.sin(pulseFraction * Math.PI).toFloat().coerceIn(0f, 1f)
            if (isWifiActive) {
                pathMeasure.setPath(leftPath, false)
                if (pathMeasure.length > 0f) {
                    val pos = pathMeasure.getPosition(pathMeasure.length * pulseFraction)
                    drawCircle(color = wifiColor.copy(alpha = fadeAlpha * 0.35f), radius = 6.dp.toPx(), center = pos)
                    drawCircle(color = wifiColor.copy(alpha = fadeAlpha), radius = 2.6.dp.toPx(), center = pos)
                }
            }
            if (isCellularActive) {
                pathMeasure.setPath(rightPath, false)
                if (pathMeasure.length > 0f) {
                    val pos = pathMeasure.getPosition(pathMeasure.length * pulseFraction)
                    drawCircle(color = cellularColor.copy(alpha = fadeAlpha * 0.35f), radius = 6.dp.toPx(), center = pos)
                    drawCircle(color = cellularColor.copy(alpha = fadeAlpha), radius = 2.6.dp.toPx(), center = pos)
                }
            }
        }

        // Subtle luminous convergence node centered between tiles and composer
        val dotY = h * 0.50f
        if (bothActive || isTransferring) {
            drawCircle(
                color = nexusColor.copy(alpha = if (isTransferring) 0.30f else 0.18f),
                radius = if (isTransferring) 7.dp.toPx() else 5.5.dp.toPx(),
                center = Offset(centerX, dotY)
            )
        }
        drawCircle(
            color = nexusColor,
            radius = if (isTransferring) 3.dp.toPx() else 2.5.dp.toPx(),
            center = Offset(centerX, dotY)
        )
    }
}

/**
 * Refined status indicator pill displaying twin luminous channel dots when both radios are ready.
 */
@Composable
fun DualChannelStatusPill(
    label: String,
    isWifiReady: Boolean,
    isCellularReady: Boolean,
    wifiColor: Color,
    cellularColor: Color,
    isWarningOrError: Boolean = false,
    warningColor: Color = MaterialTheme.colorScheme.error,
    modifier: Modifier = Modifier
) {
    val isDark = LocalIsDarkTheme.current
    val container = if (isWarningOrError) {
        MaterialTheme.colorScheme.errorContainer.copy(alpha = if (isDark) 0.65f else 0.90f)
    } else {
        DualBoostSurfaces.card()
    }
    val border = if (isWarningOrError) {
        BorderStroke(1.dp, warningColor.copy(alpha = 0.30f))
    } else {
        DualBoostSurfaces.subtleControlBorder()
    }
    val fg = if (isWarningOrError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val offDot = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.24f)

    Surface(
        shape = CircleShape,
        color = container,
        border = border,
        modifier = modifier
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            if (isWarningOrError) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(warningColor)
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (isWifiReady) wifiColor else offDot)
                )
                Spacer(modifier = Modifier.width(3.dp))
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (isCellularReady) cellularColor else offDot)
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmallEmphasized,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Crisp 4-bar hardware capsule signal strength meter harmonized with studio tiles.
 */
@Composable
fun SignalBarsIndicator(
    level: Int,
    isActive: Boolean,
    activeColor: Color,
    modifier: Modifier = Modifier,
    inactiveColor: Color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.20f)
) {
    val clamped = if (isActive) level.coerceIn(0, 4) else 0

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(2.5.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        val barHeights = listOf(5.dp, 8.dp, 12.dp, 16.dp)
        barHeights.forEachIndexed { idx, height ->
            val filled = isActive && idx < clamped
            val barColor by animateColorAsState(
                targetValue = if (filled) activeColor else inactiveColor,
                animationSpec = tween(220),
                label = "SignalBarColor$idx"
            )
            Box(
                modifier = Modifier
                    .width(3.dp)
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
                    fontSize = 40.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-1.3).sp,
                    color = valueColor
                )
            ) {
                append(valueText)
            }
            append(" ")
            withStyle(
                SpanStyle(
                    fontSize = 14.sp,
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
                    fontSize = 40.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-1.3).sp,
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
    trackColor: Color = DualBoostSurfaces.pill(),
    height: Dp = 11.dp,
    wifiLabel: String = "Wi-Fi",
    cellularLabel: String = "Cellular"
) {
    val clampedProgress = progress.coerceIn(0f, 1f)
    val a11yLabel = buildProgressAccessibilityLabel(
        progress = clampedProgress,
        wifiRatio = wifiRatio,
        cellularRatio = cellularRatio,
        wifiLabel = wifiLabel,
        cellularLabel = cellularLabel
    )
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(CircleShape)
            .semantics { contentDescription = a11yLabel }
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
        val seam = if (hasBoth) 2.5.dp.toPx() else 0f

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
 * Refined status pill with crisp vector icon and subtle hairline edge.
 */
@Composable
fun StatusPillBadge(
    label: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    border: BorderStroke? = null,
    @DrawableRes iconRes: Int? = null
) {
    Surface(
        shape = DualBoostRadii.Chip,
        color = containerColor,
        border = border,
        modifier = modifier
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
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
 * Balanced single-line channel readout chip with concentric radius and translucent accent tint.
 */
@Composable
fun ChannelTelemetryPill(
    label: String,
    @DrawableRes iconRes: Int,
    dotColor: Color,
    isActive: Boolean,
    modifier: Modifier = Modifier,
    activeContainerColor: Color = dotColor.copy(alpha = 0.12f),
    activeContentColor: Color = MaterialTheme.colorScheme.onSurface
) {
    val borderColor = if (isActive) {
        dotColor.copy(alpha = if (LocalIsDarkTheme.current) 0.28f else 0.22f)
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
    }

    Surface(
        shape = DualBoostRadii.Inset,
        color = if (isActive) activeContainerColor else DualBoostSurfaces.insetWell(),
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (isActive) dotColor else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.28f))
            )
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = if (isActive) dotColor else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.42f),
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
 * Smooth cubic-Bezier dual-line throughput sparkline showing live Wi-Fi vs Cellular speeds
 * with faint horizontal reference line and glowing right-edge endpoint dots.
 */
@Composable
fun DualChannelSparkline(
    samples: List<SpeedSample>,
    peakSpeedMBps: Double,
    wifiColor: Color,
    cellularColor: Color,
    modifier: Modifier = Modifier,
    wifiLabel: String = "Wi-Fi",
    cellularLabel: String = "Cellular",
    height: Dp = 54.dp
) {
    val gridColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.16f)
    val safePeak = maxOf(1.0, if (peakSpeedMBps.isFinite()) peakSpeedMBps else 1.0)
    val peakDisplay = samples.maxOfOrNull { maxOf(it.wifiMBps, it.cellularMBps) } ?: 0.0
    val latestSample = samples.lastOrNull() ?: SpeedSample(0.0, 0.0)
    val a11yLabel = buildSparklineAccessibilityLabel(
        wifiMBps = latestSample.wifiMBps,
        cellularMBps = latestSample.cellularMBps,
        peakMBps = peakDisplay,
        wifiLabel = wifiLabel,
        cellularLabel = cellularLabel
    )

    Surface(
        shape = DualBoostRadii.Inset,
        color = DualBoostSurfaces.insetWell(),
        border = DualBoostSurfaces.subtleControlBorder(),
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = a11yLabel }
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SparklineLegendDot(label = wifiLabel, color = wifiColor)
                    SparklineLegendDot(label = cellularLabel, color = cellularColor)
                }
                Text(
                    text = formatSparklinePeakLabel(peakDisplay),
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(height)
            ) {
            val w = size.width
            val h = size.height
            val padY = 8.dp.toPx()
            val padX = 6.dp.toPx()
            val usableW = (w - padX * 2f).coerceAtLeast(1f)
            val usableH = (h - padY * 2f).coerceAtLeast(1f)
            val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()), 0f)

            drawLine(
                color = gridColor,
                start = Offset(padX, h * 0.5f),
                end = Offset(w - padX, h * 0.5f),
                strokeWidth = 1.dp.toPx(),
                pathEffect = dash
            )

            if (samples.size < 2) return@Canvas
            val stepX = usableW / (samples.size - 1).coerceAtLeast(1)

            fun pointsFor(selector: (SpeedSample) -> Double): List<Offset> {
                return samples.mapIndexed { idx, sample ->
                    val v = selector(sample).coerceIn(0.0, safePeak)
                    val x = padX + idx * stepX
                    val y = padY + usableH * (1f - (v / safePeak).toFloat())
                    Offset(x, y)
                }
            }

            fun smoothPath(pts: List<Offset>): Path {
                val p = Path()
                p.moveTo(pts.first().x, pts.first().y)
                for (i in 0 until pts.size - 1) {
                    val p0 = pts[i]
                    val p1 = pts[i + 1]
                    val midX = (p0.x + p1.x) * 0.5f
                    p.cubicTo(midX, p0.y, midX, p1.y, p1.x, p1.y)
                }
                return p
            }

            val wifiPts = pointsFor { it.wifiMBps }
            val cellPts = pointsFor { it.cellularMBps }
            val wifiPath = smoothPath(wifiPts)
            val cellPath = smoothPath(cellPts)

            val wifiFill = Path().apply {
                addPath(wifiPath)
                lineTo(wifiPts.last().x, h)
                lineTo(wifiPts.first().x, h)
                close()
            }
            drawPath(wifiFill, brush = Brush.verticalGradient(listOf(wifiColor.copy(alpha = 0.20f), Color.Transparent)))

            val cellFill = Path().apply {
                addPath(cellPath)
                lineTo(cellPts.last().x, h)
                lineTo(cellPts.first().x, h)
                close()
            }
            drawPath(cellFill, brush = Brush.verticalGradient(listOf(cellularColor.copy(alpha = 0.20f), Color.Transparent)))

            drawPath(
                path = wifiPath,
                color = wifiColor,
                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
            )
            drawPath(
                path = cellPath,
                color = cellularColor,
                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
            )

            // Crisp live endpoint markers
            drawCircle(color = wifiColor, radius = 3.dp.toPx(), center = wifiPts.last())
            drawCircle(color = cellularColor, radius = 3.dp.toPx(), center = cellPts.last())
            }
        }
    }
}

@Composable
private fun SparklineLegendDot(label: String, color: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false
        )
    }
}

/**
 * Whisper-quiet consumer trust strip grounding the bottom of tall displays with zero card chrome.
 */
@Composable
fun TrustCapabilitiesFooter(
    modifier: Modifier = Modifier
) {
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TrustItem(iconRes = DualBoostIcons.Shield, label = "Safety check", color = mutedColor)
        TrustItem(iconRes = DualBoostIcons.Refresh, label = "Pause anytime", color = mutedColor)
        TrustItem(iconRes = DualBoostIcons.Security, label = "Secure links", color = mutedColor)
    }
}

@Composable
private fun TrustItem(
    @DrawableRes iconRes: Int,
    label: String,
    color: Color
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(13.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1,
            softWrap = false
        )
    }
}
