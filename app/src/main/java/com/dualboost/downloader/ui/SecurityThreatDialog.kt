package com.dualboost.downloader.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dualboost.downloader.data.DownloadState
import com.dualboost.downloader.security.ThreatSeverity
import com.dualboost.downloader.security.ThreatType
import com.dualboost.downloader.ui.theme.DualBoostIcons
import com.dualboost.downloader.ui.theme.DualBoostRadii
import com.dualboost.downloader.ui.theme.DualBoostSurfaces

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SecurityThreatDialog(
    threatState: DownloadState.ThreatDetected,
    onSafeDiscard: () -> Unit,
    onOverrideDownload: (url: String) -> Unit,
    onDismiss: () -> Unit
) {
    val threat = threatState.threat
    val isCritical = threat.severity == ThreatSeverity.CRITICAL
    val riskLabel = when (threat.severity) {
        ThreatSeverity.CRITICAL, ThreatSeverity.HIGH -> "High risk"
        ThreatSeverity.MEDIUM -> "Medium risk"
        ThreatSeverity.LOW -> "Heads up"
    }
    val reasonLabel = when (threat.threatType) {
        ThreatType.DOUBLE_EXTENSION -> "Disguised file"
        ThreatType.MALICIOUS_MIME -> "Unsafe app file"
        ThreatType.DISGUISED_EXECUTABLE -> "Hidden program"
        ThreatType.MAGIC_BYTE_MISMATCH -> "File type mismatch"
        ThreatType.KNOWN_MALICIOUS_DOMAIN -> "Unsafe website"
        ThreatType.CLOUD_FLAGGED_MALWARE -> "Flagged link"
        null -> "Potential risk"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.size(56.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(DualBoostIcons.Security),
                        contentDescription = "Safety alert",
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
        },
        title = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "Potential risk blocked",
                    style = MaterialTheme.typography.titleLargeEmphasized,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    shape = CircleShape,
                    color = if (isCritical) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary
                ) {
                    Text(
                        text = "$riskLabel • $reasonLabel",
                        style = MaterialTheme.typography.labelSmallEmphasized,
                        color = if (isCritical) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onTertiary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = threat.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Surface(
                    shape = DualBoostRadii.Inset,
                    color = DualBoostSurfaces.insetWell(),
                    border = DualBoostSurfaces.subtleControlBorder(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        threat.originalTarget?.let { orig ->
                            Text(
                                text = "Expected file:",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = orig,
                                style = MaterialTheme.typography.labelMediumEmphasized,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                        }

                        threat.disguisedTarget?.let { disguised ->
                            Text(
                                text = "Actually looks like:",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error
                            )
                            Text(
                                text = disguised,
                                style = MaterialTheme.typography.labelMediumEmphasized.copy(
                                    fontFamily = FontFamily.Monospace
                                ),
                                color = MaterialTheme.colorScheme.error,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Text(
                    text = "We stopped this download and removed the unfinished file to help keep your phone safe.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onSafeDiscard,
                shapes = ButtonDefaults.shapes(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(painter = painterResource(DualBoostIcons.Shield), contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Remove safely (Recommended)", style = MaterialTheme.typography.labelLargeEmphasized)
            }
        },
        dismissButton = {
            TextButton(
                onClick = { onOverrideDownload(threatState.url) },
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    painter = painterResource(DualBoostIcons.Warning),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.error
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    "Download anyway",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.labelMediumEmphasized
                )
            }
        },
        containerColor = DualBoostSurfaces.dialog(),
        shape = DualBoostRadii.Card
    )
}
