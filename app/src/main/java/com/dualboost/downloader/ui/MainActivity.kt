package com.dualboost.downloader.ui

import android.Manifest
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.DrawableRes
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.dualboost.downloader.data.DownloadChannelMode
import com.dualboost.downloader.data.DownloadState
import com.dualboost.downloader.data.StreamReadiness
import com.dualboost.downloader.data.formatMobileDataUsage
import com.dualboost.downloader.social.SocialIntakeState
import com.dualboost.downloader.ui.theme.DualBoostIcons
import com.dualboost.downloader.ui.theme.DualBoostSurfaces
import com.dualboost.downloader.ui.theme.DualBoostTheme
import com.dualboost.downloader.ui.theme.ExpressiveTooltipIconButton
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.util.Locale

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Handled */ }

    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Handled */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        // Request notification permission for Android 13+ / 14 / 15 / 17+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
            // Request legacy storage write permission on Android 8–10 so public Downloads works
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }

        handleIncomingIntent(intent)

        setContent {
            val isDark = isSystemInDarkTheme()
            DisposableEffect(isDark) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT
                    ) { isDark },
                    navigationBarStyle = SystemBarStyle.auto(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT
                    ) { isDark }
                )
                onDispose {}
            }
            DualBoostTheme(darkTheme = isDark) {
                val snackbarHostState = remember { SnackbarHostState() }
                val coroutineScope = rememberCoroutineScope()
                val showSnackbar: (String) -> Unit = { message ->
                    coroutineScope.launch {
                        snackbarHostState.showSnackbar(message)
                    }
                }
                MainScreen(
                    viewModel = viewModel,
                    snackbarHostState = snackbarHostState,
                    onOpenFile = { path, uri -> openDownloadedFile(path, uri, showSnackbar) },
                    onShareFile = { path, uri -> shareDownloadedFile(path, uri, showSnackbar) },
                    onOpenFileLocation = { path, uri -> openFileInFilesApp(path, uri, showSnackbar) },
                    onPasteFromClipboard = { pasteFromClipboard(showSnackbar) }
                )
            }
        }
        checkClipboardMetadata()
    }

    override fun onResume() {
        super.onResume()
        checkClipboardMetadata()
        viewModel.refreshBatteryGuidance()
    }

    // SEC-AUDIT-02: Privacy-preserving metadata check (does not access clipboard payload bytes)
    private fun checkClipboardMetadata() {
        try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val hasClip = clipboard?.hasPrimaryClip() == true
            val desc = clipboard?.primaryClipDescription
            val isSupportedMime = desc != null && (
                desc.hasMimeType(android.content.ClipDescription.MIMETYPE_TEXT_PLAIN) ||
                    desc.hasMimeType(android.content.ClipDescription.MIMETYPE_TEXT_HTML) ||
                    desc.hasMimeType("text/uri-list")
                )
            viewModel.onClipboardStateChanged(hasClip && isSupportedMime)
        } catch (_: Exception) {}
    }

    private fun pasteFromClipboard(onMessage: (String) -> Unit) {
        try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val primaryClip = clipboard?.primaryClip
            val rawText = if (primaryClip != null && primaryClip.itemCount > 0) {
                primaryClip.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
            } else null
            if (rawText.isNullOrBlank()) {
                onMessage("Clipboard is empty")
                viewModel.onClipboardStateChanged(false)
                return
            }
            val extracted = extractHttpUrl(rawText)
            if (extracted.startsWith("https://", ignoreCase = true)) {
                viewModel.onLinkReceived(extracted)
                viewModel.onClipboardStateChanged(false)
            } else if (extracted.startsWith("http://", ignoreCase = true)) {
                onMessage("Only HTTPS links are supported for security")
                viewModel.onClipboardStateChanged(false)
            } else {
                onMessage("Clipboard does not contain a valid HTTPS URL")
                viewModel.onClipboardStateChanged(false)
            }
        } catch (e: Exception) {
            onMessage("Cannot access clipboard: ${e.message}")
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val isPlainText = intent?.type?.startsWith("text/plain", ignoreCase = true) == true
        if (intent?.action == Intent.ACTION_SEND && isPlainText) {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (!sharedText.isNullOrBlank()) {
                val extracted = extractHttpUrl(sharedText)
                if (extracted.startsWith("https://", ignoreCase = true)) {
                    viewModel.onLinkReceived(extracted)
                }
            }
        }
    }

    private fun openDownloadedFile(filePath: String, contentUriString: String? = null, onMessage: (String) -> Unit = {}) {
        try {
            val uri = contentUriString?.let { Uri.parse(it) } ?: run {
                val file = File(filePath)
                if (!file.exists()) {
                    onMessage("File does not exist: $filePath")
                    return
                }
                FileProvider.getUriForFile(
                    this,
                    "${applicationContext.packageName}.fileprovider",
                    file
                )
            }
            val ext = filePath.substringAfterLast('.', "").lowercase()
            val mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?: if (ext in listOf("mkv", "mp4", "webm", "mov", "avi", "ts", "m4v", "flv")) "video/*"
                else (contentResolver.getType(uri) ?: "*/*")

            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (e: Exception) {
            onMessage("Cannot open file: ${e.message}")
        }
    }

    private fun shareDownloadedFile(filePath: String, contentUriString: String? = null, onMessage: (String) -> Unit = {}) {
        try {
            val uri = contentUriString?.let { Uri.parse(it) } ?: run {
                val file = File(filePath)
                if (!file.exists()) {
                    onMessage("File does not exist: $filePath")
                    return
                }
                FileProvider.getUriForFile(
                    this,
                    "${applicationContext.packageName}.fileprovider",
                    file
                )
            }
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = contentResolver.getType(uri) ?: "*/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Share Downloaded File"))
        } catch (e: Exception) {
            onMessage("Cannot share file: ${e.message}")
        }
    }

    private fun openFileInFilesApp(filePath: String, contentUriString: String? = null, onMessage: (String) -> Unit = {}) {
        try {
            val intent = Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (_: Exception) {
            try {
                val launchIntent = packageManager.getLaunchIntentForPackage("com.google.android.apps.nbu.files")
                if (launchIntent != null) {
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(launchIntent)
                    return
                }
                // Never build a raw file:// URI on API 24+ (throws FileUriExposedException); use content/FileProvider URI instead
                val contentUri = contentUriString?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
                    ?: File(filePath).takeIf { it.exists() }?.let {
                        FileProvider.getUriForFile(this, "${applicationContext.packageName}.fileprovider", it)
                    }
                if (contentUri != null) {
                    val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(contentUri, contentResolver.getType(contentUri) ?: "*/*")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(viewIntent)
                } else {
                    onMessage("No Files app available to open Downloads folder")
                }
            } catch (e: Exception) {
                onMessage("Could not open Files app: ${e.message}")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MainScreen(
    viewModel: MainViewModel,
    onOpenFile: (String, String?) -> Unit,
    onShareFile: (String, String?) -> Unit,
    onOpenFileLocation: (String, String?) -> Unit = { _, _ -> },
    onPasteFromClipboard: () -> Unit = {},
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() }
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current

    val downloadState by viewModel.downloadState.collectAsState()
    val socialIntakeState by viewModel.socialIntakeState.collectAsState()
    val dialogState by viewModel.dialogState.collectAsState()
    val isAnySheetOrDialogActive = socialIntakeState !is SocialIntakeState.Idle ||
            dialogState !is MainDialogState.None ||
            downloadState is DownloadState.ThreatDetected
    val isDownloadRunning = downloadState.isTransferInProgress

    BackHandler(enabled = isAnySheetOrDialogActive || isDownloadRunning) {
        when {
            socialIntakeState !is SocialIntakeState.Idle -> viewModel.dismissSocialIntake()
            dialogState !is MainDialogState.None -> viewModel.dismissDialog()
            downloadState is DownloadState.ThreatDetected -> viewModel.resetToIdle()
            isDownloadRunning -> viewModel.openBackgroundExitDialog()
        }
    }
    val wifiAvailable by viewModel.isWifiAvailable.collectAsState()
    val cellularAvailable by viewModel.isCellularAvailable.collectAsState()
    val wifiSignalLevel by viewModel.wifiSignalLevel.collectAsState()
    val cellularSignalLevel by viewModel.cellularSignalLevel.collectAsState()
    val cellularGeneration by viewModel.cellularGeneration.collectAsState()
    val wifiDetails by viewModel.wifiDetails.collectAsState()
    val batteryGuidanceState by viewModel.batteryGuidanceState.collectAsState()
    val networkTopology by viewModel.networkTopology.collectAsState()
    val isVpnActive by viewModel.isVpnActive.collectAsState()
    val isRoamingActive by viewModel.isRoamingActive.collectAsState()
    val cellularCarrierName by viewModel.cellularCarrierName.collectAsState()
    val isModemStandbyDetected by viewModel.isModemStandbyDetected.collectAsState()

    val urlInput by viewModel.urlInput.collectAsState()
    val clipboardSuggestionState by viewModel.clipboardSuggestionState.collectAsState()
    val sequentialStreamMode by viewModel.sequentialStreamMode.collectAsState()
    val uiMessage by viewModel.uiMessage.collectAsState()

    LaunchedEffect(uiMessage) {
        val msg = uiMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeUiMessage()
        }
    }

    // Live dual-channel speed graph buffer (reset on file change or non-downloading state)
    val speedHistoryBuffer = remember { ThroughputHistoryBuffer(maxSamples = 30) }
    var speedHistoryFileKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(downloadState) {
        when (val s = downloadState) {
            is DownloadState.Downloading -> {
                if (speedHistoryFileKey != s.fileName) {
                    speedHistoryBuffer.reset()
                    speedHistoryFileKey = s.fileName
                }
                speedHistoryBuffer.record(s.wifiSpeedMBps, s.cellularSpeedMBps)
            }
            is DownloadState.Completed -> {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                speedHistoryBuffer.reset()
                speedHistoryFileKey = null
            }
            is DownloadState.Idle, is DownloadState.Failed, is DownloadState.ThreatDetected -> {
                speedHistoryBuffer.reset()
                speedHistoryFileKey = null
            }
            else -> Unit
        }
    }

    val isDark = isSystemInDarkTheme()
    val currentPalette by viewModel.streamPalette.collectAsState()
    val materialPrimary = MaterialTheme.colorScheme.primary
    val materialTertiary = MaterialTheme.colorScheme.tertiary
    val isDynamicPalette = currentPalette == com.dualboost.downloader.data.StreamPalette.DYNAMIC_MATERIAL_YOU
    val wifiColor = currentPalette.resolveWifiColor(isDark, materialPrimary)
    val cellularColor = currentPalette.resolveCellularColor(isDark, materialTertiary)
    val brandColors = resolveBrandMarkColors(
        isDark = isDark,
        isDynamicPalette = isDynamicPalette,
        wifiColor = wifiColor,
        cellularColor = cellularColor
    )
    val canvasColor = DualBoostSurfaces.canvas()
    val cardColor = DualBoostSurfaces.card()
    val insetWellColor = DualBoostSurfaces.insetWell()
    val wifiStyle = resolveHeroTileStyle(
        isDark = isDark,
        isDynamicPalette = isDynamicPalette,
        containerToken = MaterialTheme.colorScheme.primaryContainer,
        accentToken = wifiColor,
        onAccentToken = MaterialTheme.colorScheme.onPrimary,
        onContainerToken = MaterialTheme.colorScheme.onPrimaryContainer,
        cardColor = cardColor,
        onSurfaceColor = MaterialTheme.colorScheme.onSurface,
        fallbackIconFg = if (isDark) Color(0xFF0A1014) else Color.White
    )
    val cellStyle = resolveHeroTileStyle(
        isDark = isDark,
        isDynamicPalette = isDynamicPalette,
        containerToken = MaterialTheme.colorScheme.tertiaryContainer,
        accentToken = cellularColor,
        onAccentToken = MaterialTheme.colorScheme.onTertiary,
        onContainerToken = MaterialTheme.colorScheme.onTertiaryContainer,
        cardColor = cardColor,
        onSurfaceColor = MaterialTheme.colorScheme.onSurface,
        fallbackIconFg = if (isDark) Color(0xFF0F0A1A) else Color.White
    )

    val topAppBarScrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(topAppBarScrollBehavior.nestedScrollConnection),
        containerColor = canvasColor,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DualBoostBrandMark(
                            wifiColor = brandColors.wifiColor,
                            cellularColor = brandColors.cellularColor,
                            accentShaftColor = brandColors.shaftColor,
                            overlapLensColor = brandColors.overlapLensColor,
                            modifier = Modifier.size(34.dp)
                        )
                        Text(
                            text = "DualBoost",
                            style = MaterialTheme.typography.titleLargeEmphasized,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = canvasColor,
                    scrolledContainerColor = cardColor
                ),
                scrollBehavior = topAppBarScrollBehavior
            )
        }
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val isTwoPane = DualBoostLayoutRules.useTwoPaneLayout(maxWidth.value.toInt())
            val statusPane: @Composable () -> Unit = {
                AnimatedContent(
                    targetState = downloadState,
                    contentKey = { it::class },
                    transitionSpec = {
                        fadeIn(animationSpec = tween(150, delayMillis = 50)) togetherWith fadeOut(animationSpec = tween(100))
                    },
                    label = "DownloadStateAnimation"
                ) { state ->
                    when (state) {
                        is DownloadState.Idle -> {
                            Text(
                                text = "Wi-Fi + mobile data acceleration for HTTPS",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.62f),
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp)
                            )
                        }

                        is DownloadState.Probing -> {
                            Surface(
                                shape = MaterialTheme.shapes.extraLarge,
                                color = cardColor,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(20.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        LoadingIndicator(
                                            modifier = Modifier.size(30.dp),
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Spacer(modifier = Modifier.width(14.dp))
                                        Text(
                                            text = state.message,
                                            style = MaterialTheme.typography.titleMediumEmphasized,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(14.dp))
                                    LinearWavyProgressIndicator(
                                        modifier = Modifier.fillMaxWidth(),
                                        color = MaterialTheme.colorScheme.primary,
                                        trackColor = DualBoostSurfaces.pill()
                                    )
                                }
                            }
                        }

                        is DownloadState.Downloading -> {
                            val clampedProgress = state.progressPercentage.coerceIn(0f, 1f)
                            val animatedProgress by animateFloatAsState(
                                targetValue = clampedProgress,
                                animationSpec = tween(150),
                                label = "ProgressAnimation"
                            )
                            val sparkSamples = speedHistoryBuffer.samples()
                            val sparkPeak = speedHistoryBuffer.peakSpeedMBps()

                            Surface(
                                shape = MaterialTheme.shapes.extraLarge,
                                color = cardColor,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(20.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.Top
                                    ) {
                                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                            Text(
                                                text = cleanDisplayName(state.fileName),
                                                style = MaterialTheme.typography.titleMediumEmphasized,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            val remainingBytes = kotlin.math.max(0L, state.totalBytes - state.downloadedBytes)
                                            val etaSubText = state.estimatedSecondsRemaining?.let {
                                                "${com.dualboost.downloader.data.formatEta(it)} left • ${formatBytes(remainingBytes)} remaining"
                                            } ?: if (remainingBytes > 0 && state.totalBytes > 0) "${formatBytes(remainingBytes)} remaining" else if (state.totalBytes <= 0) "Unknown file size" else "Finishing..."

                                            Spacer(modifier = Modifier.height(2.dp))
                                            Text(
                                                text = etaSubText,
                                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Badge(
                                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                                        ) {
                                            Text(
                                                text = "${(clampedProgress * 100).toInt()}%",
                                                style = MaterialTheme.typography.labelLargeEmphasized.copy(fontFeatureSettings = "tnum"),
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }

                                    val streamReadiness = state.streamReadiness
                                    val channelMode = state.channelMode
                                    val hasBadges = state.isCloudSlicerActive ||
                                        state.isDesktopSpoofed ||
                                        streamReadiness != StreamReadiness.DISABLED ||
                                        state.timeoutBadge.isNotBlank() ||
                                        !channelMode.isDualChannel

                                    if (hasBadges) {
                                        Spacer(modifier = Modifier.height(10.dp))
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            if (state.isCloudSlicerActive) {
                                                StatusPillBadge(
                                                    label = "Cloud Slicer Active",
                                                    iconRes = DualBoostIcons.Bolt,
                                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                                                )
                                            } else if (state.isDesktopSpoofed) {
                                                StatusPillBadge(
                                                    label = "Desktop Mode Active",
                                                    iconRes = DualBoostIcons.Bolt,
                                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                                                )
                                            }

                                            if (streamReadiness != StreamReadiness.DISABLED) {
                                                val isReady = streamReadiness == StreamReadiness.READY
                                                val bufferTargetBytes = if (state.supportsRanges) {
                                                    minOf(24 * 1024 * 1024L, state.totalBytes.coerceAtLeast(1L))
                                                } else {
                                                    minOf(24 * 1024 * 1024L, maxOf(1024 * 1024L, (state.totalBytes.coerceAtLeast(0L) * 0.02).toLong()))
                                                }
                                                StatusPillBadge(
                                                    label = if (isReady) "Stream Ready • ${formatBytes(state.contiguousPlayableBytes)} buffered"
                                                    else "Buffering Stream • ${formatBytes(state.contiguousPlayableBytes)} / ${formatBytes(bufferTargetBytes)}",
                                                    iconRes = if (isReady) DualBoostIcons.PlayCircleFilled else DualBoostIcons.PlayArrow,
                                                    containerColor = if (isReady) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer,
                                                    contentColor = if (isReady) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSecondaryContainer
                                                )
                                            }

                                            if (state.timeoutBadge.isNotBlank()) {
                                                StatusPillBadge(
                                                    label = state.timeoutBadge,
                                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                                                )
                                            }

                                            if (!channelMode.isDualChannel) {
                                                val singleStreamText = if (channelMode == DownloadChannelMode.SINGLE_STREAM_CELLULAR) {
                                                    "Single-Stream • ${cellularGeneration.detailLabel}"
                                                } else {
                                                    channelMode.displayLabel
                                                }
                                                StatusPillBadge(
                                                    label = singleStreamText,
                                                    iconRes = DualBoostIcons.Info,
                                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.8f),
                                                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                                                )
                                            }
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(16.dp))

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.Bottom
                                    ) {
                                        HeroSpeedReadout(speedMBps = state.totalSpeedMBps)
                                        Text(
                                            text = "${formatBytes(state.downloadedBytes)} of ${formatBytes(state.totalBytes)}",
                                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(bottom = 5.dp)
                                        )
                                    }

                                    if (sparkSamples.size >= 2) {
                                        Spacer(modifier = Modifier.height(10.dp))
                                        DualChannelSparkline(
                                            samples = sparkSamples,
                                            peakSpeedMBps = sparkPeak,
                                            wifiColor = brandColors.wifiColor,
                                            cellularColor = brandColors.cellularColor
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(12.dp))

                                    val sessionBytes = (state.wifiDownloadedBytes + state.cellularDownloadedBytes).coerceAtLeast(1L).toFloat()
                                    val wifiRatio = (state.wifiDownloadedBytes / sessionBytes).coerceIn(0f, 1f)
                                    val cellularRatio = (state.cellularDownloadedBytes / sessionBytes).coerceIn(0f, 1f)

                                    DualChannelProgressTrack(
                                        progress = animatedProgress,
                                        wifiRatio = wifiRatio,
                                        cellularRatio = cellularRatio,
                                        wifiColor = wifiColor,
                                        cellularColor = cellularColor,
                                        trackColor = DualBoostSurfaces.pill(),
                                        height = 16.dp
                                    )

                                    Spacer(modifier = Modifier.height(12.dp))

                                    val activeChannelMode = state.channelMode
                                    val isWifiInactiveInSingleStream = activeChannelMode == DownloadChannelMode.SINGLE_STREAM_CELLULAR
                                    val isCellularInactiveInSingleStream = activeChannelMode == DownloadChannelMode.SINGLE_STREAM_WIFI
                                    val cellTypeLabel = cellularGeneration.fullDisplayName

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        ChannelTelemetryPill(
                                            label = if (isWifiInactiveInSingleStream) "${wifiDetails.shortLabel} (Inactive)" else "${wifiDetails.shortLabel} • ${com.dualboost.downloader.data.formatSpeed(state.wifiSpeedMBps)}",
                                            iconRes = DualBoostIcons.Wifi,
                                            dotColor = wifiColor,
                                            isActive = !isWifiInactiveInSingleStream,
                                            activeContainerColor = if (isDynamicPalette && !wifiStyle.isMutedFallback) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f) else lerp(insetWellColor, wifiColor, 0.18f),
                                            activeContentColor = if (isDynamicPalette && !wifiStyle.isMutedFallback) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.weight(1f)
                                        )
                                        ChannelTelemetryPill(
                                            label = if (isCellularInactiveInSingleStream) "$cellTypeLabel (Inactive)" else "$cellTypeLabel • ${com.dualboost.downloader.data.formatSpeed(state.cellularSpeedMBps)}",
                                            iconRes = DualBoostIcons.SignalCellularAlt,
                                            dotColor = cellularColor,
                                            isActive = !isCellularInactiveInSingleStream,
                                            activeContainerColor = if (isDynamicPalette && !cellStyle.isMutedFallback) MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.72f) else lerp(insetWellColor, cellularColor, 0.18f),
                                            activeContentColor = if (isDynamicPalette && !cellStyle.isMutedFallback) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }

                                    val mobileDataLabel = formatMobileDataUsage(state.cellularDownloadedBytes)
                                    if (mobileDataLabel != null) {
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Text(
                                            text = mobileDataLabel,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(16.dp))

                                    val previewInteraction = remember { MutableInteractionSource() }
                                    val pauseInteraction = remember { MutableInteractionSource() }
                                    val cancelInteraction = remember { MutableInteractionSource() }
                                    ButtonGroup(
                                        overflowIndicator = { menuState -> ButtonGroupDefaults.OverflowIndicator(menuState) },
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (state.isPlayable) {
                                            customItem(
                                                buttonGroupContent = {
                                                    Button(
                                                        onClick = {
                                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                            onOpenFile(state.filePath, state.contentUriString)
                                                        },
                                                        shapes = ButtonDefaults.shapes(),
                                                        interactionSource = previewInteraction,
                                                        modifier = Modifier
                                                            .weight(1.25f)
                                                            .animateWidth(previewInteraction, compressionLimit = 8.dp)
                                                            .height(48.dp),
                                                        colors = ButtonDefaults.buttonColors(
                                                            containerColor = MaterialTheme.colorScheme.primary,
                                                            contentColor = MaterialTheme.colorScheme.onPrimary
                                                        ),
                                                        contentPadding = PaddingValues(horizontal = 8.dp)
                                                    ) {
                                                        Icon(
                                                            painter = painterResource(DualBoostIcons.PlayArrow),
                                                            contentDescription = null,
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                        Spacer(modifier = Modifier.width(4.dp))
                                                        Text(
                                                            text = "Preview",
                                                            style = MaterialTheme.typography.labelLargeEmphasized,
                                                            maxLines = 1,
                                                            softWrap = false,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    }
                                                },
                                                menuContent = { menuState ->
                                                    DropdownMenuItem(
                                                        text = { Text("Preview") },
                                                        leadingIcon = { Icon(painter = painterResource(DualBoostIcons.PlayArrow), contentDescription = null) },
                                                        onClick = {
                                                            menuState.dismiss()
                                                            onOpenFile(state.filePath, state.contentUriString)
                                                        }
                                                    )
                                                }
                                            )
                                        }

                                        customItem(
                                            buttonGroupContent = {
                                                FilledTonalButton(
                                                    onClick = {
                                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        viewModel.pauseDownload()
                                                    },
                                                    shapes = ButtonDefaults.shapes(),
                                                    interactionSource = pauseInteraction,
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .animateWidth(pauseInteraction, compressionLimit = 8.dp)
                                                        .height(48.dp),
                                                    colors = ButtonDefaults.filledTonalButtonColors(
                                                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                                                    ),
                                                    contentPadding = PaddingValues(horizontal = 8.dp)
                                                ) {
                                                    Icon(painter = painterResource(DualBoostIcons.Pause), contentDescription = null, modifier = Modifier.size(18.dp))
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                    Text("Pause", style = MaterialTheme.typography.labelLargeEmphasized, maxLines = 1, softWrap = false)
                                                }
                                            },
                                            menuContent = { menuState ->
                                                DropdownMenuItem(
                                                    text = { Text("Pause") },
                                                    leadingIcon = { Icon(painter = painterResource(DualBoostIcons.Pause), contentDescription = null) },
                                                    onClick = {
                                                        menuState.dismiss()
                                                        viewModel.pauseDownload()
                                                    }
                                                )
                                            }
                                        )

                                        customItem(
                                            buttonGroupContent = {
                                                FilledTonalButton(
                                                    onClick = {
                                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        viewModel.openCancelOrDiscardDialog(fileName = state.fileName, isPaused = false)
                                                    },
                                                    shapes = ButtonDefaults.shapes(),
                                                    interactionSource = cancelInteraction,
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .animateWidth(cancelInteraction, compressionLimit = 8.dp)
                                                        .height(48.dp),
                                                    colors = ButtonDefaults.filledTonalButtonColors(
                                                        containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f),
                                                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                                                    ),
                                                    contentPadding = PaddingValues(horizontal = 8.dp)
                                                ) {
                                                    Icon(painter = painterResource(DualBoostIcons.Close), contentDescription = null, modifier = Modifier.size(18.dp))
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                    Text("Cancel", style = MaterialTheme.typography.labelLargeEmphasized, maxLines = 1, softWrap = false)
                                                }
                                            },
                                            menuContent = { menuState ->
                                                DropdownMenuItem(
                                                    text = { Text("Cancel") },
                                                    leadingIcon = { Icon(painter = painterResource(DualBoostIcons.Close), contentDescription = null) },
                                                    onClick = {
                                                        menuState.dismiss()
                                                        viewModel.openCancelOrDiscardDialog(fileName = state.fileName, isPaused = false)
                                                    }
                                                )
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        is DownloadState.AutoRecovering -> {
                            Surface(
                                shape = MaterialTheme.shapes.extraLarge,
                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(20.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        LoadingIndicator(
                                            modifier = Modifier.size(30.dp),
                                            color = MaterialTheme.colorScheme.onTertiaryContainer
                                        )
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Text(
                                            text = "Auto-Recovering Network",
                                            style = MaterialTheme.typography.titleMediumEmphasized,
                                            color = MaterialTheme.colorScheme.onTertiaryContainer
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = "${state.message} (Retry attempt #${state.retryAttempt})",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.9f)
                                    )
                                    Spacer(modifier = Modifier.height(14.dp))
                                    LinearWavyProgressIndicator(
                                        modifier = Modifier.fillMaxWidth(),
                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                        trackColor = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.22f)
                                    )
                                }
                            }
                        }

                        is DownloadState.Completed -> {
                            Surface(
                                shape = MaterialTheme.shapes.extraLarge,
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(20.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Surface(
                                            shape = MaterialShapes.Cookie9Sided.toShape(),
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(48.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    painter = painterResource(DualBoostIcons.Check),
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.onPrimary,
                                                    modifier = Modifier.size(24.dp)
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(14.dp))
                                        Column {
                                            Text(
                                                text = "Download Complete!",
                                                style = MaterialTheme.typography.titleMediumEmphasized,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer
                                            )
                                            val avgSpeedText = if (state.averageSpeedMBps > 0.0) " at ${com.dualboost.downloader.data.formatSpeed(state.averageSpeedMBps)} avg" else ""
                                            val dualChannelText = if (state.isDualChannel) " • ${wifiDetails.shortLabel} + ${cellularGeneration.shortLabel}" else ""
                                            Text(
                                                text = "${formatBytes(state.totalBytes)} in ${formatDuration(state.durationSeconds)}$avgSpeedText$dualChannelText",
                                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                                            )
                                            val mobileUsageCompleted = formatMobileDataUsage(state.cellularDownloadedBytes)
                                            if (mobileUsageCompleted != null) {
                                                Text(
                                                    text = mobileUsageCompleted,
                                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f)
                                                )
                                            }
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(16.dp))
                                    Surface(
                                        shape = MaterialTheme.shapes.large,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.07f),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                                            Text(
                                                text = cleanDisplayName(state.fileName),
                                                style = MaterialTheme.typography.titleSmallEmphasized,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Spacer(modifier = Modifier.height(4.dp))
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(
                                                    painter = painterResource(DualBoostIcons.Folder),
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f),
                                                    modifier = Modifier.size(14.dp)
                                                )
                                                Spacer(modifier = Modifier.width(5.dp))
                                                val savedLabel = remember(state.filePath, state.contentUriString) {
                                                    val parent = File(state.filePath).parentFile?.name
                                                    when {
                                                        !state.contentUriString.isNullOrBlank() -> "Saved to Downloads"
                                                        !parent.isNullOrBlank() && parent.equals("Download", ignoreCase = true) -> "Saved to Downloads"
                                                        !parent.isNullOrBlank() -> "Saved to $parent"
                                                        else -> "Saved to device storage"
                                                    }
                                                }
                                                Text(
                                                    text = savedLabel,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f)
                                                )
                                            }
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(16.dp))

                                    DownloadCompletedActions(
                                        filePath = state.filePath,
                                        contentUriString = state.contentUriString,
                                        onOpenFile = onOpenFile,
                                        onOpenFileLocation = onOpenFileLocation,
                                        onShareFile = onShareFile
                                    )
                                }
                            }
                        }

                        is DownloadState.ThreatDetected -> {
                            Surface(
                                shape = MaterialTheme.shapes.extraLarge,
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(18.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        painter = painterResource(DualBoostIcons.Security),
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.size(24.dp)
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Text(
                                        text = "Download blocked — review security alert to discard or override.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                            }
                        }

                        is DownloadState.Failed -> {
                            Surface(
                                shape = MaterialTheme.shapes.extraLarge,
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(20.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Surface(
                                            shape = CircleShape,
                                            color = MaterialTheme.colorScheme.error.copy(alpha = 0.16f),
                                            modifier = Modifier.size(40.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    painter = painterResource(DualBoostIcons.Error),
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                                    modifier = Modifier.size(22.dp)
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Text(
                                            text = "Download Interrupted",
                                            style = MaterialTheme.typography.titleMediumEmphasized,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(10.dp))
                                    Text(
                                        text = FriendlyErrorFormatter.format(state.error),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.9f)
                                    )
                                    Spacer(modifier = Modifier.height(16.dp))
                                    val retryInteraction = remember { MutableInteractionSource() }
                                    val dismissInteraction = remember { MutableInteractionSource() }
                                    ButtonGroup(
                                        overflowIndicator = { menuState -> ButtonGroupDefaults.OverflowIndicator(menuState) },
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        customItem(
                                            buttonGroupContent = {
                                                Button(
                                                    onClick = {
                                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        viewModel.retryDownload()
                                                    },
                                                    shapes = ButtonDefaults.shapes(),
                                                    interactionSource = retryInteraction,
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .animateWidth(retryInteraction, compressionLimit = 8.dp),
                                                    colors = ButtonDefaults.buttonColors(
                                                        containerColor = MaterialTheme.colorScheme.error,
                                                        contentColor = MaterialTheme.colorScheme.onError
                                                    )
                                                ) {
                                                    Icon(painter = painterResource(DualBoostIcons.Refresh), contentDescription = null, modifier = Modifier.size(18.dp))
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text("Retry", style = MaterialTheme.typography.labelLargeEmphasized, maxLines = 1)
                                                }
                                            },
                                            menuContent = { menuState ->
                                                DropdownMenuItem(
                                                    text = { Text("Retry") },
                                                    leadingIcon = { Icon(painter = painterResource(DualBoostIcons.Refresh), contentDescription = null) },
                                                    onClick = {
                                                        menuState.dismiss()
                                                        viewModel.retryDownload()
                                                    }
                                                )
                                            }
                                        )

                                        customItem(
                                            buttonGroupContent = {
                                                FilledTonalButton(
                                                    onClick = {
                                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        viewModel.resetToIdle()
                                                    },
                                                    shapes = ButtonDefaults.shapes(),
                                                    interactionSource = dismissInteraction,
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .animateWidth(dismissInteraction, compressionLimit = 8.dp),
                                                    colors = ButtonDefaults.filledTonalButtonColors(
                                                        containerColor = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.12f),
                                                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                                                    )
                                                ) {
                                                    Icon(painter = painterResource(DualBoostIcons.Close), contentDescription = null, modifier = Modifier.size(18.dp))
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text("Dismiss", style = MaterialTheme.typography.labelLargeEmphasized, maxLines = 1)
                                                }
                                            },
                                            menuContent = { menuState ->
                                                DropdownMenuItem(
                                                    text = { Text("Dismiss") },
                                                    leadingIcon = { Icon(painter = painterResource(DualBoostIcons.Close), contentDescription = null) },
                                                    onClick = {
                                                        menuState.dismiss()
                                                        viewModel.resetToIdle()
                                                    }
                                                )
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        is DownloadState.Paused -> {
                            Surface(
                                shape = MaterialTheme.shapes.extraLarge,
                                color = cardColor,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(20.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.weight(1f).padding(end = 10.dp)
                                        ) {
                                            Surface(
                                                shape = CircleShape,
                                                color = MaterialTheme.colorScheme.secondaryContainer,
                                                modifier = Modifier.size(42.dp)
                                            ) {
                                                Box(contentAlignment = Alignment.Center) {
                                                    Icon(
                                                        painter = painterResource(DualBoostIcons.Pause),
                                                        contentDescription = "Paused",
                                                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                                        modifier = Modifier.size(20.dp)
                                                    )
                                                }
                                            }
                                            Spacer(modifier = Modifier.width(12.dp))
                                            Column {
                                                Text(
                                                    text = "Download Paused",
                                                    style = MaterialTheme.typography.titleMediumEmphasized,
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                                if (state.fileName.isNotBlank()) {
                                                    Text(
                                                        text = cleanDisplayName(state.fileName),
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                        }
                                        Badge(
                                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                                        ) {
                                            Text(
                                                text = "${(state.progressPercentage.coerceIn(0f, 1f) * 100).toInt()}%",
                                                style = MaterialTheme.typography.labelLargeEmphasized.copy(fontFeatureSettings = "tnum"),
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }

                                    if (state.isCloudSlicerActive || state.isDesktopSpoofed || state.timeoutBadge.isNotBlank()) {
                                        Spacer(modifier = Modifier.height(10.dp))
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            if (state.isCloudSlicerActive) {
                                                StatusPillBadge(
                                                    label = "Cloud Slicer",
                                                    iconRes = DualBoostIcons.Bolt,
                                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                                                )
                                            } else if (state.isDesktopSpoofed) {
                                                StatusPillBadge(
                                                    label = "Desktop Mode",
                                                    iconRes = DualBoostIcons.Bolt,
                                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                                                )
                                            }
                                            if (state.timeoutBadge.isNotBlank()) {
                                                StatusPillBadge(
                                                    label = state.timeoutBadge,
                                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                                                )
                                            }
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(14.dp))

                                    LinearWavyProgressIndicator(
                                        progress = { state.progressPercentage.coerceIn(0f, 1f) },
                                        amplitude = { 0f },
                                        modifier = Modifier.fillMaxWidth(),
                                        color = MaterialTheme.colorScheme.primary,
                                        trackColor = DualBoostSurfaces.pill()
                                    )

                                    Spacer(modifier = Modifier.height(8.dp))

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = if (state.totalBytes > 0) "${formatBytes(state.downloadedBytes)} of ${formatBytes(state.totalBytes)}" else "Chunks saved on disk",
                                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = "Saved on disk",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(18.dp))

                                    val resumeInteraction = remember { MutableInteractionSource() }
                                    val discardInteraction = remember { MutableInteractionSource() }
                                    ButtonGroup(
                                        overflowIndicator = { menuState -> ButtonGroupDefaults.OverflowIndicator(menuState) },
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        customItem(
                                            buttonGroupContent = {
                                                Button(
                                                    onClick = {
                                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        viewModel.startDownload(if (state.url.isNotBlank()) state.url else viewModel.urlInput.value)
                                                    },
                                                    shapes = ButtonDefaults.shapes(),
                                                    interactionSource = resumeInteraction,
                                                    modifier = Modifier
                                                        .weight(1.15f)
                                                        .animateWidth(resumeInteraction, compressionLimit = 8.dp)
                                                        .height(48.dp)
                                                ) {
                                                    Icon(painter = painterResource(DualBoostIcons.PlayArrow), contentDescription = null, modifier = Modifier.size(18.dp))
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text("Resume", style = MaterialTheme.typography.labelLargeEmphasized, maxLines = 1)
                                                }
                                            },
                                            menuContent = { menuState ->
                                                DropdownMenuItem(
                                                    text = { Text("Resume") },
                                                    leadingIcon = { Icon(painter = painterResource(DualBoostIcons.PlayArrow), contentDescription = null) },
                                                    onClick = {
                                                        menuState.dismiss()
                                                        viewModel.startDownload(if (state.url.isNotBlank()) state.url else viewModel.urlInput.value)
                                                    }
                                                )
                                            }
                                        )

                                        customItem(
                                            buttonGroupContent = {
                                                FilledTonalButton(
                                                    onClick = {
                                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        viewModel.openCancelOrDiscardDialog(fileName = state.fileName, isPaused = true)
                                                    },
                                                    shapes = ButtonDefaults.shapes(),
                                                    interactionSource = discardInteraction,
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .animateWidth(discardInteraction, compressionLimit = 8.dp)
                                                        .height(48.dp),
                                                    colors = ButtonDefaults.filledTonalButtonColors(
                                                        containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f),
                                                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                                                    )
                                                ) {
                                                    Icon(painter = painterResource(DualBoostIcons.Delete), contentDescription = null, modifier = Modifier.size(18.dp))
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text("Discard", style = MaterialTheme.typography.labelLargeEmphasized, maxLines = 1)
                                                }
                                            },
                                            menuContent = { menuState ->
                                                DropdownMenuItem(
                                                    text = { Text("Discard") },
                                                    leadingIcon = { Icon(painter = painterResource(DualBoostIcons.Delete), contentDescription = null) },
                                                    onClick = {
                                                        menuState.dismiss()
                                                        viewModel.openCancelOrDiscardDialog(fileName = state.fileName, isPaused = true)
                                                    }
                                                )
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val bannersAndTilesPane: @Composable () -> Unit = {
                Column(modifier = Modifier.fillMaxWidth()) {

            // Advisory Root & Tamper Awareness Banner (SEC-AUDIT-11)
            if (viewModel.isDeviceRooted) {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = if (isDark) 0.55f else 0.85f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            painter = painterResource(DualBoostIcons.Security),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = "Root environment detected: OS sandboxing may be bypassed by privileged root processes.",
                            style = MaterialTheme.typography.labelMediumEmphasized,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }

            // OEM Battery Optimization Guidance Banner (Slice 3)
            AnimatedVisibility(
                visible = batteryGuidanceState.shouldShowBanner,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = if (isDark) 0.72f else 0.92f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                painter = painterResource(DualBoostIcons.BatteryAlert),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "Battery Optimization Warning",
                                style = MaterialTheme.typography.titleSmallEmphasized,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Background restrictions may stop downloads when your screen turns off. Exempt DualBoost for uninterrupted multi-channel transfers.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.88f)
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        val openBatterySettings: () -> Unit = {
                            try {
                                val intent = Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                    data = Uri.parse("package:${context.packageName}")
                                }
                                context.startActivity(intent)
                            } catch (_: Exception) {
                                try {
                                    context.startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                                } catch (_: Exception) {}
                            }
                        }
                        val dismissBatteryInteraction = remember { MutableInteractionSource() }
                        val exemptBatteryInteraction = remember { MutableInteractionSource() }
                        ButtonGroup(
                            overflowIndicator = { menuState -> ButtonGroupDefaults.OverflowIndicator(menuState) },
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            customItem(
                                buttonGroupContent = {
                                    TextButton(
                                        onClick = { viewModel.dismissBatteryGuidance() },
                                        shapes = ButtonDefaults.shapes(),
                                        interactionSource = dismissBatteryInteraction,
                                        modifier = Modifier.animateWidth(dismissBatteryInteraction, compressionLimit = 6.dp),
                                        contentPadding = ButtonDefaults.ExtraSmallContentPadding
                                    ) {
                                        Text(
                                            text = "Dismiss",
                                            color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.8f),
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                    }
                                },
                                menuContent = { menuState ->
                                    DropdownMenuItem(
                                        text = { Text("Dismiss") },
                                        leadingIcon = { Icon(painter = painterResource(DualBoostIcons.Close), contentDescription = null) },
                                        onClick = {
                                            menuState.dismiss()
                                            viewModel.dismissBatteryGuidance()
                                        }
                                    )
                                }
                            )
                            customItem(
                                buttonGroupContent = {
                                    FilledTonalButton(
                                        onClick = openBatterySettings,
                                        shapes = ButtonDefaults.shapes(),
                                        interactionSource = exemptBatteryInteraction,
                                        modifier = Modifier.animateWidth(exemptBatteryInteraction, compressionLimit = 6.dp),
                                        contentPadding = ButtonDefaults.ExtraSmallContentPadding
                                    ) {
                                        Text(
                                            text = "Exempt App",
                                            style = MaterialTheme.typography.labelMediumEmphasized
                                        )
                                    }
                                },
                                menuContent = { menuState ->
                                    DropdownMenuItem(
                                        text = { Text("Exempt App") },
                                        leadingIcon = { Icon(painter = painterResource(DualBoostIcons.BatteryAlert), contentDescription = null) },
                                        onClick = {
                                            menuState.dismiss()
                                            openBatterySettings()
                                        }
                                    )
                                }
                            )
                        }
                    }
                }
            }

            // VPN Active Status Banner (driven by NetworkTopology)
            AnimatedVisibility(
                visible = networkTopology.showsVpnBanner || isVpnActive,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = if (isDark) 0.72f else 0.9f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            painter = painterResource(DualBoostIcons.VpnKey),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "VPN Active: Secure Multi-Stream Mode",
                                style = MaterialTheme.typography.labelMediumEmphasized,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                text = "Downloads route through your encrypted VPN tunnel to preserve privacy.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
                            )
                        }
                    }
                }
            }

            // Data Roaming Guard Banner (driven by NetworkTopology + safety guard)
            AnimatedVisibility(
                visible = networkTopology.showsRoamingBanner || isRoamingActive,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = if (isDark) 0.75f else 0.92f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            painter = painterResource(DualBoostIcons.Warning),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "Data Roaming Active: Mobile Data Paused",
                                style = MaterialTheme.typography.labelMediumEmphasized,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                text = "Cellular aggregation paused to safeguard against roaming charges.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.9f)
                            )
                        }
                    }
                }
            }

            // Expressive Network Readiness Pill
            val readinessLabel: String
            val readinessIcon: Int
            val readinessBg: Color
            val readinessFg: Color
            when {
                isRoamingActive -> {
                    readinessLabel = "Roaming guard active"
                    readinessIcon = DualBoostIcons.Warning
                    readinessBg = MaterialTheme.colorScheme.errorContainer
                    readinessFg = MaterialTheme.colorScheme.onErrorContainer
                }
                isVpnActive && wifiAvailable && cellularAvailable -> {
                    readinessLabel = "VPN dual-stream ready"
                    readinessIcon = DualBoostIcons.VpnKey
                    readinessBg = MaterialTheme.colorScheme.secondaryContainer
                    readinessFg = MaterialTheme.colorScheme.onSecondaryContainer
                }
                wifiAvailable && cellularAvailable -> {
                    readinessLabel = "Dual-channel ready"
                    readinessIcon = DualBoostIcons.Bolt
                    readinessBg = MaterialTheme.colorScheme.secondaryContainer
                    readinessFg = MaterialTheme.colorScheme.onSecondaryContainer
                }
                wifiAvailable -> {
                    readinessLabel = "Wi-Fi only"
                    readinessIcon = DualBoostIcons.Wifi
                    readinessBg = DualBoostSurfaces.pill()
                    readinessFg = MaterialTheme.colorScheme.onSurfaceVariant
                }
                cellularAvailable -> {
                    readinessLabel = "${cellularGeneration.shortLabel} only"
                    readinessIcon = DualBoostIcons.SignalCellularAlt
                    readinessBg = DualBoostSurfaces.pill()
                    readinessFg = MaterialTheme.colorScheme.onSurfaceVariant
                }
                else -> {
                    readinessLabel = "No network connected"
                    readinessIcon = DualBoostIcons.WifiOff
                    readinessBg = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.85f)
                    readinessFg = MaterialTheme.colorScheme.onErrorContainer
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp),
                contentAlignment = Alignment.Center
            ) {
                StatusPillBadge(
                    label = readinessLabel,
                    iconRes = readinessIcon,
                    containerColor = readinessBg,
                    contentColor = readinessFg
                )
            }

            // Network Aggregation Hero Tiles (Rich Color-Blocked Monet Containers)
            val wifiTitle = if (wifiAvailable) wifiDetails.shortLabel else "Wi-Fi"
            val wifiSubtitle = if (wifiAvailable) {
                val band = wifiDetails.frequencyBandLabel
                val speed = wifiDetails.linkSpeedMbps.takeIf { it > 0 }
                when {
                    band != null && speed != null -> "$band • $speed Mbps"
                    band != null -> "$band • ${signalQualityWord(wifiSignalLevel)}"
                    speed != null -> "$speed Mbps • ${signalQualityWord(wifiSignalLevel)}"
                    else -> signalQualityWord(wifiSignalLevel)
                }
            } else {
                "Disconnected"
            }
            val cellularTitle = cellularGeneration.detailLabel
            val cellularSubtitle = when {
                isRoamingActive -> "Roaming (Paused)"
                cellularAvailable -> {
                    val carrier = cellularCarrierName?.takeIf { it.isNotBlank() }
                    if (carrier != null) "$carrier • ${signalQualityWord(cellularSignalLevel)}"
                    else signalQualityWord(cellularSignalLevel)
                }
                isModemStandbyDetected -> "Modem standby"
                else -> "Standby"
            }

            if (isTwoPane) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    NetworkCard(
                        modifier = Modifier.fillMaxWidth(),
                        title = wifiTitle,
                        subtitle = wifiSubtitle,
                        iconRes = if (wifiAvailable) DualBoostIcons.Wifi else DualBoostIcons.WifiOff,
                        isActive = wifiAvailable,
                        activeColor = wifiStyle.iconBg,
                        signalLevel = wifiSignalLevel,
                        activeContainerColor = wifiStyle.containerColor,
                        activeIconContentColor = wifiStyle.iconFg,
                        activeContentColor = wifiStyle.contentColor,
                        compact = true
                    )
                    NetworkCard(
                        modifier = Modifier.fillMaxWidth(),
                        title = cellularTitle,
                        subtitle = cellularSubtitle,
                        iconRes = if (cellularAvailable) DualBoostIcons.SignalCellularAlt else DualBoostIcons.SignalCellularOff,
                        isActive = cellularAvailable,
                        activeColor = cellStyle.iconBg,
                        signalLevel = cellularSignalLevel,
                        badgeText = if (cellularAvailable) cellularGeneration.shortLabel.takeIf { it.length <= 2 } else null,
                        activeContainerColor = cellStyle.containerColor,
                        activeIconContentColor = cellStyle.iconFg,
                        activeContentColor = cellStyle.contentColor,
                        compact = true
                    )
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    NetworkCard(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        title = wifiTitle,
                        subtitle = wifiSubtitle,
                        iconRes = if (wifiAvailable) DualBoostIcons.Wifi else DualBoostIcons.WifiOff,
                        isActive = wifiAvailable,
                        activeColor = wifiStyle.iconBg,
                        signalLevel = wifiSignalLevel,
                        activeContainerColor = wifiStyle.containerColor,
                        activeIconContentColor = wifiStyle.iconFg,
                        activeContentColor = wifiStyle.contentColor
                    )
                    NetworkCard(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        title = cellularTitle,
                        subtitle = cellularSubtitle,
                        iconRes = if (cellularAvailable) DualBoostIcons.SignalCellularAlt else DualBoostIcons.SignalCellularOff,
                        isActive = cellularAvailable,
                        activeColor = cellStyle.iconBg,
                        signalLevel = cellularSignalLevel,
                        badgeText = if (cellularAvailable) cellularGeneration.shortLabel.takeIf { it.length <= 2 } else null,
                        activeContainerColor = cellStyle.containerColor,
                        activeIconContentColor = cellStyle.iconFg,
                        activeContentColor = cellStyle.contentColor
                    )
                }
            }

                }
            }

            val composerPane: @Composable () -> Unit = {
            val composerPad = if (isTwoPane) 16.dp else 20.dp
            val composerGap = if (isTwoPane) 10.dp else 14.dp
            // Download Composer Card
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = cardColor,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = composerPad)) {
                    Text(
                        text = "New Download",
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(composerGap))

                    // SEC-AUDIT-02: Smart Context Pill Banner (Privacy-Conscious Clipboard Suggestion)
                    AnimatedVisibility(
                        visible = clipboardSuggestionState.isVisible && urlInput.isBlank(),
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut()
                    ) {
                        val clipboardUrl = (clipboardSuggestionState as? ClipboardSuggestionState.UrlDetected)?.url
                        Surface(
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = if (isDark) 0.78f else 0.92f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 12.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Surface(
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f),
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                painter = painterResource(if (clipboardUrl != null) DualBoostIcons.Link else DualBoostIcons.ContentPaste),
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                                modifier = Modifier.size(17.dp)
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column {
                                        Text(
                                            text = if (clipboardUrl != null) "Link in clipboard" else "Clipboard link ready",
                                            style = MaterialTheme.typography.labelMediumEmphasized,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer
                                        )
                                        Text(
                                            text = clipboardUrl ?: "Tap Paste to import",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.78f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Button(
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            if (clipboardUrl != null) {
                                                viewModel.acceptClipboardUrl()
                                            } else {
                                                onPasteFromClipboard()
                                            }
                                        },
                                        shapes = ButtonDefaults.shapesFor(ButtonDefaults.ExtraSmallContainerHeight),
                                        contentPadding = ButtonDefaults.ExtraSmallContentPadding,
                                        modifier = Modifier.heightIn(min = ButtonDefaults.ExtraSmallContainerHeight),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = MaterialTheme.colorScheme.secondary,
                                            contentColor = MaterialTheme.colorScheme.onSecondary
                                        )
                                    ) {
                                        Text("Paste", style = MaterialTheme.typography.labelMediumEmphasized)
                                    }
                                    ExpressiveTooltipIconButton(
                                        tooltip = "Dismiss",
                                        onClick = { viewModel.dismissClipboardSuggestion() }
                                    ) {
                                        Icon(
                                            painter = painterResource(DualBoostIcons.Close),
                                            contentDescription = "Dismiss",
                                            tint = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.72f),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    TextField(
                        value = urlInput,
                        onValueChange = { viewModel.onUrlChanged(it) },
                        label = { Text("Download Link") },
                        placeholder = { Text("https://example.com/largefile.zip") },
                        leadingIcon = {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier
                                    .padding(start = 4.dp)
                                    .size(34.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        painter = painterResource(DualBoostIcons.Link),
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        },
                        trailingIcon = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(end = 6.dp)
                            ) {
                                if (urlInput.isNotBlank()) {
                                    ExpressiveTooltipIconButton(
                                        tooltip = "Clear link",
                                        onClick = { viewModel.clearUrl() }
                                    ) {
                                        Icon(
                                            painter = painterResource(DualBoostIcons.Close),
                                            contentDescription = "Clear",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                                Box(
                                    modifier = Modifier.size(48.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Surface(
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.secondaryContainer,
                                        modifier = Modifier.size(40.dp)
                                    ) {}
                                    ExpressiveTooltipIconButton(
                                        tooltip = "Paste from clipboard",
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onPasteFromClipboard()
                                        },
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            painter = painterResource(DualBoostIcons.ContentPaste),
                                            contentDescription = "Paste from clipboard",
                                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        },
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = insetWellColor,
                            unfocusedContainerColor = insetWellColor,
                            disabledContainerColor = insetWellColor.copy(alpha = 0.6f),
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            disabledIndicatorColor = Color.Transparent,
                            errorIndicatorColor = Color.Transparent
                        ),
                        shape = CircleShape,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )

                    val urlHint = UrlInputValidation.resolve(urlInput)
                    AnimatedVisibility(
                        visible = urlHint != null,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut()
                    ) {
                        if (urlHint != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(start = 14.dp, top = 6.dp)
                            ) {
                                Icon(
                                    painter = painterResource(DualBoostIcons.Info),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = urlHint,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Watch While Downloading (Expressive Monet ListItem)
                    val seqUi = SequentialStreamUiState.resolve(sequentialStreamMode, urlInput)
                    val isSequentialActive = seqUi.isEffectiveSequential

                    ListItem(
                        checked = isSequentialActive,
                        onCheckedChange = { isChecked ->
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.setSequentialStreamMode(isChecked)
                        },
                        shapes = ListItemDefaults.shapes(
                            shape = MaterialTheme.shapes.largeIncreased,
                            selectedShape = MaterialTheme.shapes.largeIncreased
                        ),
                        colors = ListItemDefaults.colors(
                            containerColor = insetWellColor,
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer
                        ),
                        leadingContent = {
                            Surface(
                                shape = CircleShape,
                                color = if (isSequentialActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
                                modifier = Modifier.size(40.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        painter = painterResource(if (isSequentialActive) DualBoostIcons.PlayCircleFilled else DualBoostIcons.PlayCircle),
                                        contentDescription = null,
                                        tint = if (isSequentialActive) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.size(21.dp)
                                    )
                                }
                            }
                        },
                        supportingContent = {
                            Column {
                                Text(
                                    text = seqUi.statusText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isSequentialActive) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f) else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (seqUi.isManualOverride) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    AssistChip(
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            viewModel.resetSequentialStreamToAuto()
                                        },
                                        label = {
                                            Text(
                                                text = "Reset to Auto",
                                                style = MaterialTheme.typography.labelSmallEmphasized
                                            )
                                        },
                                        shape = CircleShape,
                                        colors = AssistChipDefaults.assistChipColors(
                                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                            labelColor = MaterialTheme.colorScheme.onSecondaryContainer
                                        ),
                                        border = null
                                    )
                                }
                            }
                        },
                        trailingContent = {
                            Switch(
                                checked = isSequentialActive,
                                onCheckedChange = null,
                                thumbContent = {
                                    if (isSequentialActive) {
                                        Icon(
                                            painter = painterResource(DualBoostIcons.Check),
                                            contentDescription = null,
                                            modifier = Modifier.size(SwitchDefaults.IconSize)
                                        )
                                    }
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                                    checkedTrackColor = MaterialTheme.colorScheme.primary,
                                    checkedIconColor = MaterialTheme.colorScheme.primary
                                )
                            )
                        },
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Watch While Downloading",
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            color = if (isSequentialActive) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                        )
                    }

                    Spacer(modifier = Modifier.height(if (isTwoPane) 12.dp else 18.dp))

                    // Action Button
                    val primaryAction = PrimaryActionUiState.resolve(downloadState, urlInput)
                    Button(
                        onClick = {
                            if (urlInput.isNotBlank()) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                viewModel.startDownload()
                            }
                        },
                        shapes = ButtonDefaults.shapesFor(ButtonDefaults.MediumContainerHeight),
                        contentPadding = ButtonDefaults.MediumContentPadding,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 58.dp),
                        enabled = primaryAction.isEnabled,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            disabledContainerColor = DualBoostSurfaces.pill(),
                            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                        )
                    ) {
                        Icon(
                            painter = painterResource(if (primaryAction.isResumeStyle) DualBoostIcons.PlayArrow else DualBoostIcons.Bolt),
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = primaryAction.label,
                            style = MaterialTheme.typography.titleMediumEmphasized
                        )
                    }
                }
            }
            }

            if (isTwoPane && downloadState is DownloadState.Idle) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 24.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier
                            .weight(0.82f)
                            .verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        bannersAndTilesPane()
                        Spacer(modifier = Modifier.height(10.dp))
                        statusPane()
                    }
                    Column(
                        modifier = Modifier
                            .weight(1.18f)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.Center
                    ) {
                        composerPane()
                    }
                }
            } else if (isTwoPane) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                    ) {
                        bannersAndTilesPane()
                        Spacer(modifier = Modifier.height(16.dp))
                        composerPane()
                        Spacer(modifier = Modifier.height(24.dp))
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                    ) {
                        statusPane()
                        Spacer(modifier = Modifier.height(24.dp))
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 6.dp)
                ) {
                    bannersAndTilesPane()
                    Spacer(modifier = Modifier.height(16.dp))
                    composerPane()
                    Spacer(modifier = Modifier.height(20.dp))
                    statusPane()
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
        }
    }

    when (val activeDialog = dialogState) {
        MainDialogState.None -> Unit
        is MainDialogState.ConfirmCancelOrDiscard -> {
            val isPausedDialog = activeDialog.isPaused
            AlertDialog(
                onDismissRequest = { viewModel.dismissDialog() },
                icon = {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                painter = painterResource(DualBoostIcons.Warning),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                },
                title = {
                    Text(
                        text = if (isPausedDialog) "Discard Paused Download?" else "Cancel Download?",
                        style = MaterialTheme.typography.titleLargeEmphasized,
                        textAlign = TextAlign.Center
                    )
                },
                text = {
                    Text(
                        text = if (isPausedDialog) {
                            "Are you sure you want to discard this paused download? All partial data on disk will be deleted."
                        } else {
                            "Are you sure you want to cancel and delete this download? All downloaded data will be removed."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            viewModel.confirmCancelOrDiscard()
                        },
                        shapes = ButtonDefaults.shapes(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        )
                    ) {
                        Text(
                            text = if (isPausedDialog) "Yes, Discard" else "Yes, Cancel",
                            style = MaterialTheme.typography.labelLargeEmphasized
                        )
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { viewModel.dismissDialog() },
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(
                            text = if (isPausedDialog) "Keep Paused" else "Keep Downloading",
                            style = MaterialTheme.typography.labelLargeEmphasized
                        )
                    }
                },
                containerColor = DualBoostSurfaces.dialog(),
                shape = MaterialTheme.shapes.extraLarge
            )
        }
        MainDialogState.ConfirmBackgroundExit -> {
            AlertDialog(
                onDismissRequest = { viewModel.dismissDialog() },
                icon = {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                painter = painterResource(DualBoostIcons.Download),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                },
                title = {
                    Text(
                        text = "Download In Progress",
                        style = MaterialTheme.typography.titleLargeEmphasized,
                        textAlign = TextAlign.Center
                    )
                },
                text = {
                    Text(
                        text = "A transfer is actively downloading in the foreground. Would you like to minimize to background and keep downloading, or cancel the transfer?",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            viewModel.dismissDialog()
                            (context as? android.app.Activity)?.moveTaskToBack(true)
                        },
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text("Minimize to Background", style = MaterialTheme.typography.labelLargeEmphasized)
                    }
                },
                dismissButton = {
                    OutlinedButton(
                        onClick = {
                            viewModel.dismissDialog()
                            viewModel.discardDownload()
                        },
                        shapes = ButtonDefaults.shapes(),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f))
                    ) {
                        Text("Cancel Download", style = MaterialTheme.typography.labelLargeEmphasized)
                    }
                },
                containerColor = DualBoostSurfaces.dialog(),
                shape = MaterialTheme.shapes.extraLarge
            )
        }
    }

    val currentThreatState = downloadState as? DownloadState.ThreatDetected
    if (currentThreatState != null) {
        SecurityThreatDialog(
            threatState = currentThreatState,
            onSafeDiscard = { viewModel.resetToIdle() },
            onOverrideDownload = { url -> viewModel.startDownloadWithBypass(url) },
            onDismiss = { viewModel.resetToIdle() }
        )
    }

    if (socialIntakeState !is com.dualboost.downloader.social.SocialIntakeState.Idle) {
        SocialMediaModalSheet(
            state = socialIntakeState,
            cellularGeneration = cellularGeneration,
            wifiDetails = wifiDetails,
            onDismiss = { viewModel.dismissSocialIntake() },
            onDownload = { url, quality -> viewModel.startSocialDownload(url, quality) },
            onEnqueue = { url, quality -> viewModel.enqueueSocialDownload(url, quality) },
            onRetry = { url, quality -> viewModel.retrySocialResolution(url, quality) }
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun NetworkCard(
    modifier: Modifier = Modifier,
    title: String,
    subtitle: String,
    @DrawableRes iconRes: Int,
    isActive: Boolean,
    activeColor: Color,
    signalLevel: Int = 4,
    badgeText: String? = null,
    activeContainerColor: Color? = null,
    activeIconContentColor: Color = Color.White,
    activeContentColor: Color = MaterialTheme.colorScheme.onSurface,
    compact: Boolean = false
) {
    val isDark = isSystemInDarkTheme()
    val baseCard = DualBoostSurfaces.card()
    val resolvedActiveBg = activeContainerColor ?: lerp(baseCard, activeColor, if (isDark) 0.22f else 0.16f)
    val tileContainerColor by animateColorAsState(
        targetValue = if (isActive) resolvedActiveBg else DualBoostSurfaces.standbyTile(),
        animationSpec = tween(250),
        label = "NetworkCardTint"
    )
    val iconContainerColor by animateColorAsState(
        targetValue = if (isActive) activeColor else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
        animationSpec = tween(250),
        label = "NetworkIconBg"
    )
    val foregroundColor = if (isActive) activeContentColor else MaterialTheme.colorScheme.onSurfaceVariant

    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        color = tileContainerColor
    ) {
        if (compact) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = iconContainerColor,
                    modifier = Modifier.size(40.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (!badgeText.isNullOrBlank()) {
                            Text(
                                text = badgeText,
                                style = MaterialTheme.typography.titleSmallEmphasized,
                                color = activeIconContentColor,
                                maxLines = 1
                            )
                        } else {
                            Icon(
                                painter = painterResource(iconRes),
                                contentDescription = null,
                                tint = if (isActive) activeIconContentColor else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmallEmphasized,
                        color = foregroundColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = foregroundColor.copy(alpha = if (isActive) 0.80f else 0.65f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                SignalBarsIndicator(
                    level = signalLevel,
                    isActive = isActive,
                    activeColor = foregroundColor,
                    inactiveColor = foregroundColor.copy(alpha = 0.22f)
                )
            }
        } else {
            Column(modifier = Modifier.padding(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = iconContainerColor,
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (!badgeText.isNullOrBlank()) {
                            Text(
                                text = badgeText,
                                style = MaterialTheme.typography.titleSmallEmphasized,
                                color = activeIconContentColor,
                                maxLines = 1
                            )
                        } else {
                            Icon(
                                painter = painterResource(iconRes),
                                contentDescription = null,
                                tint = if (isActive) activeIconContentColor else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
                SignalBarsIndicator(
                    level = signalLevel,
                    isActive = isActive,
                    activeColor = foregroundColor,
                    inactiveColor = foregroundColor.copy(alpha = 0.22f)
                )
            }
            Spacer(modifier = Modifier.height(18.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMediumEmphasized,
                color = foregroundColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = foregroundColor.copy(alpha = if (isActive) 0.80f else 0.65f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DownloadCompletedActions(
    filePath: String,
    contentUriString: String?,
    onOpenFile: (String, String?) -> Unit,
    onOpenFileLocation: (String, String?) -> Unit,
    onShareFile: (String, String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Hero Primary CTA: Full-width Open File button
        Button(
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onOpenFile(filePath, contentUriString)
            },
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .semantics(mergeDescendants = true) {},
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            )
        ) {
            Icon(painter = painterResource(DualBoostIcons.PlayArrow), contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Open File",
                style = MaterialTheme.typography.labelLargeEmphasized
            )
        }

        // Split Secondary Action ButtonGroup: Show in Files & Share side-by-side
        val filesInteraction = remember { MutableInteractionSource() }
        val shareInteraction = remember { MutableInteractionSource() }
        ButtonGroup(
            overflowIndicator = { menuState -> ButtonGroupDefaults.OverflowIndicator(menuState) },
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            customItem(
                buttonGroupContent = {
                    FilledTonalButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onOpenFileLocation(filePath, contentUriString)
                        },
                        shapes = ButtonDefaults.shapes(),
                        interactionSource = filesInteraction,
                        modifier = Modifier
                            .weight(1f)
                            .animateWidth(filesInteraction, compressionLimit = 8.dp)
                            .height(44.dp)
                            .semantics(mergeDescendants = true) {},
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.11f),
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp)
                    ) {
                        Icon(painter = painterResource(DualBoostIcons.FolderOpen), contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Show in Files",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMediumEmphasized
                        )
                    }
                },
                menuContent = { menuState ->
                    DropdownMenuItem(
                        text = { Text("Show in Files") },
                        leadingIcon = { Icon(painter = painterResource(DualBoostIcons.FolderOpen), contentDescription = null) },
                        onClick = {
                            menuState.dismiss()
                            onOpenFileLocation(filePath, contentUriString)
                        }
                    )
                }
            )

            customItem(
                buttonGroupContent = {
                    FilledTonalButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onShareFile(filePath, contentUriString)
                        },
                        shapes = ButtonDefaults.shapes(),
                        interactionSource = shareInteraction,
                        modifier = Modifier
                            .weight(1f)
                            .animateWidth(shareInteraction, compressionLimit = 8.dp)
                            .height(44.dp)
                            .semantics(mergeDescendants = true) {},
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.11f),
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp)
                    ) {
                        Icon(painter = painterResource(DualBoostIcons.Share), contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Share",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMediumEmphasized
                        )
                    }
                },
                menuContent = { menuState ->
                    DropdownMenuItem(
                        text = { Text("Share") },
                        leadingIcon = { Icon(painter = painterResource(DualBoostIcons.Share), contentDescription = null) },
                        onClick = {
                            menuState.dismiss()
                            onShareFile(filePath, contentUriString)
                        }
                    )
                }
            )
        }
    }
}

fun formatBytes(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1000) {
        String.format(Locale.US, "%.2f GB", mb / 1024.0)
    } else {
        String.format(Locale.US, "%.1f MB", mb)
    }
}

fun formatDuration(seconds: Long): String {
    if (seconds <= 0) return "0s"
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    val secs = seconds % 60
    return when {
        hours > 0 -> "${hours}h ${minutes}m"
        minutes > 0 -> "${minutes}m ${secs}s"
        else -> "${secs}s"
    }
}

/**
 * Extracts and validates the first HTTP(S) URL from shared or pasted text,
 * trimming wrapping quotes, brackets, and trailing punctuation.
 */
internal fun extractHttpUrl(text: String): String {
    val parts = text.split("\\s+".toRegex())
    for (part in parts) {
        val cleaned = part
            .trimStart('"', '\'', '(', '[', '<', '{')
            .trimEnd('"', '\'', ')', ']', '>', '}', '.', ',', ';', '!', '?')
        if (cleaned.startsWith("https://", ignoreCase = true) || cleaned.startsWith("http://", ignoreCase = true)) {
            cleaned.toHttpUrlOrNull()?.let { return it.toString() }
        }
    }
    return ""
}

fun cleanDisplayName(name: String): String {
    val decoded = try {
        // Preserve literal '+' signs (URLDecoder converts '+' into spaces)
        java.net.URLDecoder.decode(name.replace("+", "%2B"), "UTF-8")
    } catch (_: Exception) {
        name
    }
    return decoded
        .replace("%20", " ")
        .replace("__", " ")
        .replace(Regex("\\s+"), " ")
        .trim()
}
