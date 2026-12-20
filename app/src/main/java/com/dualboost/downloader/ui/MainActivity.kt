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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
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
import com.dualboost.downloader.ui.theme.DualBoostRadii
import com.dualboost.downloader.ui.theme.DualBoostSurfaces
import com.dualboost.downloader.ui.theme.DualBoostTheme
import com.dualboost.downloader.ui.theme.ExpressiveTooltipIconButton
import com.dualboost.downloader.ui.theme.LocalIsDarkTheme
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
                onMessage("Nothing copied yet.")
                viewModel.onClipboardStateChanged(false)
                return
            }
            val extracted = extractHttpUrl(rawText)
            if (extracted.startsWith("https://", ignoreCase = true)) {
                viewModel.onLinkReceived(extracted)
                viewModel.onClipboardStateChanged(false)
            } else if (extracted.startsWith("http://", ignoreCase = true)) {
                onMessage("Use a secure link starting with https://.")
                viewModel.onClipboardStateChanged(false)
            } else {
                onMessage("That doesn't look like a web link. Copy a link starting with https://.")
                viewModel.onClipboardStateChanged(false)
            }
        } catch (e: Exception) {
            onMessage("Couldn't read what you copied. Try pasting it directly.")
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
                    onMessage("This file couldn't be found. It may have been moved or deleted.")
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
            onMessage("No app on your phone can open this file.")
        }
    }

    private fun shareDownloadedFile(filePath: String, contentUriString: String? = null, onMessage: (String) -> Unit = {}) {
        try {
            val uri = contentUriString?.let { Uri.parse(it) } ?: run {
                val file = File(filePath)
                if (!file.exists()) {
                    onMessage("This file couldn't be found. It may have been moved or deleted.")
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
            startActivity(Intent.createChooser(intent, "Share file"))
        } catch (e: Exception) {
            onMessage("Couldn't share this file right now. Please try again.")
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
                    onMessage("Couldn't find a Files app to open your Downloads folder.")
                }
            } catch (e: Exception) {
                onMessage("Couldn't open your Downloads folder right now.")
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
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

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

    val isDark = LocalIsDarkTheme.current
    val currentPalette by viewModel.streamPalette.collectAsState()
    val materialPrimary = MaterialTheme.colorScheme.primary
    val materialTertiary = MaterialTheme.colorScheme.tertiary
    val isDynamicPalette = currentPalette == com.dualboost.downloader.data.StreamPalette.DYNAMIC_MATERIAL_YOU
    val rawWifiColor = currentPalette.resolveWifiColor(isDark, materialPrimary)
    val rawCellularColor = currentPalette.resolveCellularColor(isDark, materialTertiary)
    val channelAccents = resolveChannelAccentPair(
        isDark = isDark,
        isDynamicPalette = isDynamicPalette,
        wifiToken = rawWifiColor,
        cellularToken = rawCellularColor
    )
    val wifiColor = channelAccents.wifiAccent
    val cellularColor = channelAccents.cellularAccent
    val canvasColor = DualBoostSurfaces.canvas()
    val cardColor = DualBoostSurfaces.card()
    val insetWellColor = DualBoostSurfaces.insetWell()
    val cardShadow = if (isDark) 0.dp else 2.dp
    val wifiBorder = if (wifiAvailable) DualBoostSurfaces.accentCardBorder(wifiColor) else DualBoostSurfaces.subtleControlBorder()
    val cellBorder = if (cellularAvailable) DualBoostSurfaces.accentCardBorder(cellularColor) else DualBoostSurfaces.subtleControlBorder()
    val primaryButtonFg = if (isDark) Color(0xFF002433) else Color.White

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
                            wifiColor = channelAccents.wifiAccent,
                            cellularColor = channelAccents.cellularAccent,
                            accentShaftColor = channelAccents.shaftAccent,
                            overlapLensColor = channelAccents.overlapLens,
                            modifier = Modifier.size(30.dp)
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
                            // Intentionally empty: TrustCapabilitiesFooter grounds Idle cleanly without repeating "HTTPS".
                        }

                        is DownloadState.Probing -> {
                            Surface(
                                shape = DualBoostRadii.Card,
                                color = cardColor,
                                border = DualBoostSurfaces.cardBorder(),
                                shadowElevation = cardShadow,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(20.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        LoadingIndicator(
                                            modifier = Modifier.size(30.dp),
                                            color = wifiColor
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
                                        color = wifiColor,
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
                                shape = DualBoostRadii.Card,
                                color = cardColor,
                                border = DualBoostSurfaces.cardBorder(),
                                shadowElevation = cardShadow,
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
                                            } ?: if (remainingBytes > 0 && state.totalBytes > 0) "${formatBytes(remainingBytes)} remaining" else if (state.totalBytes <= 0) "Size unknown" else "Finishing..."

                                            Spacer(modifier = Modifier.height(2.dp))
                                            Text(
                                                text = etaSubText,
                                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Badge(
                                            containerColor = wifiColor.copy(alpha = 0.14f),
                                            contentColor = wifiColor
                                        ) {
                                            Text(
                                                text = "${(clampedProgress * 100).toInt()}%",
                                                style = MaterialTheme.typography.labelLargeEmphasized.copy(fontFeatureSettings = "tnum"),
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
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
                                                    label = "Enhanced speed",
                                                    iconRes = DualBoostIcons.Bolt,
                                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                                                )
                                            } else if (state.isDesktopSpoofed) {
                                                StatusPillBadge(
                                                    label = "Compatibility mode",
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
                                                    label = if (isReady) "Ready to watch • ${formatBytes(state.contiguousPlayableBytes)} ready"
                                                    else "Preparing preview • ${formatBytes(state.contiguousPlayableBytes)} / ${formatBytes(bufferTargetBytes)}",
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
                                                    "${cellularGeneration.shortLabel} only • Single connection"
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
                                            wifiColor = wifiColor,
                                            cellularColor = cellularColor,
                                            wifiLabel = wifiDetails.shortLabel,
                                            cellularLabel = cellularGeneration.shortLabel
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
                                        height = 11.dp,
                                        wifiLabel = wifiDetails.shortLabel,
                                        cellularLabel = cellularGeneration.shortLabel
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
                                            label = if (isWifiInactiveInSingleStream) "${wifiDetails.shortLabel} • Off" else "${wifiDetails.shortLabel} • ${com.dualboost.downloader.data.formatSpeed(state.wifiSpeedMBps)}",
                                            iconRes = DualBoostIcons.Wifi,
                                            dotColor = wifiColor,
                                            isActive = !isWifiInactiveInSingleStream,
                                            activeContainerColor = wifiColor.copy(alpha = if (isDark) 0.13f else 0.08f),
                                            activeContentColor = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.weight(1f)
                                        )
                                        ChannelTelemetryPill(
                                            label = if (isCellularInactiveInSingleStream) "$cellTypeLabel • Off" else "$cellTypeLabel • ${com.dualboost.downloader.data.formatSpeed(state.cellularSpeedMBps)}",
                                            iconRes = DualBoostIcons.SignalCellularAlt,
                                            dotColor = cellularColor,
                                            isActive = !isCellularInactiveInSingleStream,
                                            activeContainerColor = cellularColor.copy(alpha = if (isDark) 0.13f else 0.08f),
                                            activeContentColor = MaterialTheme.colorScheme.onSurface,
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
                                                        shape = DualBoostRadii.Control,
                                                        interactionSource = previewInteraction,
                                                        modifier = Modifier
                                                            .weight(1.25f)
                                                            .animateWidth(previewInteraction, compressionLimit = 8.dp)
                                                            .height(48.dp),
                                                        colors = ButtonDefaults.buttonColors(
                                                            containerColor = wifiColor,
                                                            contentColor = primaryButtonFg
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
                                                    shape = DualBoostRadii.Control,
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
                                                    shape = DualBoostRadii.Control,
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
                                shape = DualBoostRadii.Card,
                                color = cardColor,
                                border = DualBoostSurfaces.accentCardBorder(cellularColor),
                                shadowElevation = cardShadow,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Box(
                                    modifier = Modifier.background(
                                        Brush.verticalGradient(
                                            listOf(cellularColor.copy(alpha = if (isDark) 0.12f else 0.06f), Color.Transparent)
                                        )
                                    )
                                ) {
                                    Column(modifier = Modifier.padding(20.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            LoadingIndicator(
                                                modifier = Modifier.size(30.dp),
                                                color = cellularColor
                                            )
                                            Spacer(modifier = Modifier.width(12.dp))
                                            Text(
                                                text = "Reconnecting...",
                                                style = MaterialTheme.typography.titleMediumEmphasized,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Text(
                                            text = "${state.message} (Try ${state.retryAttempt})",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Spacer(modifier = Modifier.height(14.dp))
                                        LinearWavyProgressIndicator(
                                            modifier = Modifier.fillMaxWidth(),
                                            color = cellularColor,
                                            trackColor = DualBoostSurfaces.pill()
                                        )
                                    }
                                }
                            }
                        }

                        is DownloadState.Completed -> {
                            Surface(
                                shape = DualBoostRadii.Card,
                                color = cardColor,
                                border = DualBoostSurfaces.accentCardBorder(wifiColor),
                                shadowElevation = cardShadow,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Box(
                                    modifier = Modifier.background(
                                        Brush.verticalGradient(
                                            listOf(wifiColor.copy(alpha = if (isDark) 0.13f else 0.065f), Color.Transparent)
                                        )
                                    )
                                ) {
                                    Column(modifier = Modifier.padding(20.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Surface(
                                                shape = MaterialShapes.Cookie9Sided.toShape(),
                                                color = wifiColor,
                                                modifier = Modifier.size(48.dp)
                                            ) {
                                                Box(contentAlignment = Alignment.Center) {
                                                    Icon(
                                                        painter = painterResource(DualBoostIcons.Check),
                                                        contentDescription = null,
                                                        tint = primaryButtonFg,
                                                        modifier = Modifier.size(24.dp)
                                                    )
                                                }
                                            }
                                            Spacer(modifier = Modifier.width(14.dp))
                                            Column {
                                                Text(
                                                    text = "Download complete",
                                                    style = MaterialTheme.typography.titleMediumEmphasized,
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                                val avgSpeedText = if (state.averageSpeedMBps > 0.0) " at ${com.dualboost.downloader.data.formatSpeed(state.averageSpeedMBps)} avg" else ""
                                                val dualChannelText = if (state.isDualChannel) " • ${wifiDetails.shortLabel} + ${cellularGeneration.shortLabel}" else ""
                                                Text(
                                                    text = "${formatBytes(state.totalBytes)} in ${formatDuration(state.durationSeconds)}$avgSpeedText$dualChannelText",
                                                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                val mobileUsageCompleted = formatMobileDataUsage(state.cellularDownloadedBytes)
                                                if (mobileUsageCompleted != null) {
                                                    Text(
                                                        text = mobileUsageCompleted,
                                                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f)
                                                    )
                                                }
                                            }
                                        }

                                        Spacer(modifier = Modifier.height(16.dp))
                                        Surface(
                                            shape = DualBoostRadii.Inset,
                                            color = insetWellColor,
                                            border = DualBoostSurfaces.subtleControlBorder(),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                                                Text(
                                                    text = cleanDisplayName(state.fileName),
                                                    style = MaterialTheme.typography.titleSmallEmphasized,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Spacer(modifier = Modifier.height(4.dp))
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Icon(
                                                        painter = painterResource(DualBoostIcons.Folder),
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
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
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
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
                                            onShareFile = onShareFile,
                                            primaryContainerColor = wifiColor,
                                            primaryContentColor = primaryButtonFg
                                        )
                                    }
                                }
                            }
                        }

                        is DownloadState.ThreatDetected -> {
                            Surface(
                                shape = DualBoostRadii.Card,
                                color = MaterialTheme.colorScheme.errorContainer,
                                border = DualBoostSurfaces.accentCardBorder(MaterialTheme.colorScheme.error),
                                shadowElevation = cardShadow,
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
                                        text = "Download blocked for your safety. Review the alert to remove or continue.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                            }
                        }

                        is DownloadState.Failed -> {
                            Surface(
                                shape = DualBoostRadii.Card,
                                color = MaterialTheme.colorScheme.errorContainer,
                                border = DualBoostSurfaces.accentCardBorder(MaterialTheme.colorScheme.error),
                                shadowElevation = cardShadow,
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
                                            text = "Download stopped",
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
                                                    shape = DualBoostRadii.Control,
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
                                                    shape = DualBoostRadii.Control,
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
                                shape = DualBoostRadii.Card,
                                color = cardColor,
                                border = DualBoostSurfaces.cardBorder(),
                                shadowElevation = cardShadow,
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
                                                    label = "Enhanced speed",
                                                    iconRes = DualBoostIcons.Bolt,
                                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                                                )
                                            } else if (state.isDesktopSpoofed) {
                                                StatusPillBadge(
                                                    label = "Compatibility mode",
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
                                            text = if (state.totalBytes > 0) "${formatBytes(state.downloadedBytes)} of ${formatBytes(state.totalBytes)}" else "Progress saved",
                                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = "Saved",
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
                                                    shape = DualBoostRadii.Control,
                                                    interactionSource = resumeInteraction,
                                                    colors = ButtonDefaults.buttonColors(
                                                        containerColor = wifiColor,
                                                        contentColor = primaryButtonFg
                                                    ),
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
                                                    shape = DualBoostRadii.Control,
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
                    shape = DualBoostRadii.Banner,
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = if (isDark) 0.55f else 0.88f),
                    border = DualBoostSurfaces.accentCardBorder(MaterialTheme.colorScheme.error),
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
                            text = "This phone appears modified, so normal Android app protections may be reduced.",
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
                    shape = DualBoostRadii.Banner,
                    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = if (isDark) 0.72f else 0.92f),
                    border = DualBoostSurfaces.accentCardBorder(cellularColor),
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
                                text = "Keep downloads running",
                                style = MaterialTheme.typography.titleSmallEmphasized,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Battery saver may pause downloads when your screen locks. Allow DualBoost to run in the background so large files finish smoothly.",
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
                                            text = "Allow",
                                            style = MaterialTheme.typography.labelMediumEmphasized
                                        )
                                    }
                                },
                                menuContent = { menuState ->
                                    DropdownMenuItem(
                                        text = { Text("Allow") },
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
                    shape = DualBoostRadii.Banner,
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = if (isDark) 0.72f else 0.92f),
                    border = DualBoostSurfaces.subtleControlBorder(),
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
                                text = "VPN is on",
                                style = MaterialTheme.typography.labelMediumEmphasized,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                text = "Your download stays inside your VPN connection to protect your privacy.",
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
                    shape = DualBoostRadii.Banner,
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = if (isDark) 0.75f else 0.92f),
                    border = DualBoostSurfaces.accentCardBorder(MaterialTheme.colorScheme.error),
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
                                text = "Mobile data paused (roaming)",
                                style = MaterialTheme.typography.labelMediumEmphasized,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                text = "We paused mobile data so you won't get roaming charges.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.9f)
                            )
                        }
                    }
                }
            }

            // Expressive Network Readiness Pill (twin luminous channel dots)
            val readinessLabel: String
            val readinessIsWarning: Boolean
            when {
                isRoamingActive -> {
                    readinessLabel = "Mobile data paused"
                    readinessIsWarning = true
                }
                isVpnActive && wifiAvailable && cellularAvailable -> {
                    readinessLabel = "Ready with VPN"
                    readinessIsWarning = false
                }
                wifiAvailable && cellularAvailable -> {
                    readinessLabel = "Ready to boost"
                    readinessIsWarning = false
                }
                wifiAvailable -> {
                    readinessLabel = "Wi-Fi only"
                    readinessIsWarning = false
                }
                cellularAvailable -> {
                    readinessLabel = "${cellularGeneration.shortLabel} only"
                    readinessIsWarning = false
                }
                else -> {
                    readinessLabel = "No internet connection"
                    readinessIsWarning = true
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp),
                contentAlignment = Alignment.Center
            ) {
                DualChannelStatusPill(
                    label = readinessLabel,
                    isWifiReady = wifiAvailable,
                    isCellularReady = cellularAvailable && !isRoamingActive,
                    wifiColor = wifiColor,
                    cellularColor = cellularColor,
                    isWarningOrError = readinessIsWarning
                )
            }

            // Network Aggregation Hero Tiles (Precision Instrument Cards)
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
                "Not connected"
            }
            val cellularTitle = cellularGeneration.detailLabel
            val cellularSubtitle = when {
                isRoamingActive -> "Paused while roaming"
                cellularAvailable -> {
                    val carrier = cellularCarrierName?.takeIf { it.isNotBlank() }
                    if (carrier != null) "$carrier • ${signalQualityWord(cellularSignalLevel)}"
                    else signalQualityWord(cellularSignalLevel)
                }
                isModemStandbyDetected -> "Mobile data sleeping"
                else -> "Ready when needed"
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
                        accentColor = wifiColor,
                        signalLevel = wifiSignalLevel,
                        borderStroke = wifiBorder,
                        shadowElevation = cardShadow,
                        compact = true
                    )
                    NetworkCard(
                        modifier = Modifier.fillMaxWidth(),
                        title = cellularTitle,
                        subtitle = cellularSubtitle,
                        iconRes = if (cellularAvailable) DualBoostIcons.SignalCellularAlt else DualBoostIcons.SignalCellularOff,
                        isActive = cellularAvailable && !isRoamingActive,
                        accentColor = cellularColor,
                        signalLevel = cellularSignalLevel,
                        badgeText = if (cellularAvailable) cellularGeneration.shortLabel.takeIf { it.length <= 2 } else null,
                        borderStroke = cellBorder,
                        shadowElevation = cardShadow,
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
                        accentColor = wifiColor,
                        signalLevel = wifiSignalLevel,
                        borderStroke = wifiBorder,
                        shadowElevation = cardShadow
                    )
                    NetworkCard(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        title = cellularTitle,
                        subtitle = cellularSubtitle,
                        iconRes = if (cellularAvailable) DualBoostIcons.SignalCellularAlt else DualBoostIcons.SignalCellularOff,
                        isActive = cellularAvailable && !isRoamingActive,
                        accentColor = cellularColor,
                        signalLevel = cellularSignalLevel,
                        badgeText = if (cellularAvailable) cellularGeneration.shortLabel.takeIf { it.length <= 2 } else null,
                        borderStroke = cellBorder,
                        shadowElevation = cardShadow
                    )
                }
            }

                }
            }

            val composerPane: @Composable () -> Unit = {
            val composerPad = if (isTwoPane) 16.dp else 20.dp
            val composerGap = if (isTwoPane) 10.dp else 14.dp
            // Download Composer Card (Architectural surface, aligned left rail, hairline preference row)
            Surface(
                shape = DualBoostRadii.Card,
                color = cardColor,
                border = DualBoostSurfaces.cardBorder(),
                shadowElevation = cardShadow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = composerPad)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "New Download",
                            style = MaterialTheme.typography.titleMediumEmphasized,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        StatusPillBadge(
                            label = "Secure",
                            containerColor = insetWellColor,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            border = DualBoostSurfaces.subtleControlBorder()
                        )
                    }
                    Spacer(modifier = Modifier.height(composerGap))

                    // SEC-AUDIT-02: Smart Context Pill Banner (Privacy-Conscious Clipboard Suggestion)
                    AnimatedVisibility(
                        visible = clipboardSuggestionState.isVisible && urlInput.isBlank(),
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut()
                    ) {
                        val clipboardUrl = (clipboardSuggestionState as? ClipboardSuggestionState.UrlDetected)?.url
                        Surface(
                            shape = DualBoostRadii.Control,
                            color = wifiColor.copy(alpha = if (isDark) 0.12f else 0.08f),
                            border = BorderStroke(1.dp, wifiColor.copy(alpha = if (isDark) 0.28f else 0.22f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 12.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        painter = painterResource(if (clipboardUrl != null) DualBoostIcons.Link else DualBoostIcons.ContentPaste),
                                        contentDescription = null,
                                        tint = wifiColor,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column {
                                        Text(
                                            text = if (clipboardUrl != null) "Link copied" else "Ready to paste",
                                            style = MaterialTheme.typography.labelMediumEmphasized,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = clipboardUrl ?: "Tap Paste to add your link",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(6.dp))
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
                                        shape = DualBoostRadii.Chip,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        modifier = Modifier.heightIn(min = 34.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = wifiColor,
                                            contentColor = primaryButtonFg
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
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    val urlHint = UrlInputValidation.resolve(urlInput)
                    val trailingAction = resolveUrlTrailingAction(urlInput)
                    LaunchedEffect(urlHint != null) {
                        if (urlHint != null) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }
                    val triggerKeyboardGo: () -> Unit = {
                        if (shouldTriggerKeyboardGo(downloadState, urlInput)) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            focusManager.clearFocus()
                            keyboardController?.hide()
                            viewModel.startDownload()
                        } else if (urlHint != null) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { viewModel.onUrlChanged(it) },
                        label = { Text("Download Link") },
                        placeholder = { Text("https://example.com/file.zip") },
                        isError = urlHint != null,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Go,
                            autoCorrectEnabled = false
                        ),
                        keyboardActions = KeyboardActions(
                            onGo = { triggerKeyboardGo() }
                        ),
                        leadingIcon = {
                            Icon(
                                painter = painterResource(DualBoostIcons.Link),
                                contentDescription = null,
                                tint = if (urlInput.isNotBlank()) wifiColor else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        },
                        trailingIcon = {
                            when (trailingAction) {
                                UrlTrailingAction.CLEAR -> {
                                    Box(
                                        modifier = Modifier
                                            .padding(end = 4.dp)
                                            .size(48.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        ExpressiveTooltipIconButton(
                                            tooltip = "Clear link",
                                            onClick = { viewModel.clearUrl() },
                                            modifier = Modifier.size(48.dp)
                                        ) {
                                            Icon(
                                                painter = painterResource(DualBoostIcons.Close),
                                                contentDescription = "Clear",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(19.dp)
                                            )
                                        }
                                    }
                                }
                                UrlTrailingAction.PASTE -> {
                                    Box(
                                        modifier = Modifier
                                            .padding(end = 4.dp)
                                            .size(48.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Surface(
                                            shape = DualBoostRadii.Chip,
                                            color = wifiColor.copy(alpha = if (isDark) 0.14f else 0.10f),
                                            border = BorderStroke(1.dp, wifiColor.copy(alpha = if (isDark) 0.24f else 0.18f)),
                                            modifier = Modifier.size(34.dp)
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
                                                tint = wifiColor,
                                                modifier = Modifier.size(17.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = cardColor,
                            unfocusedContainerColor = insetWellColor,
                            errorContainerColor = insetWellColor,
                            focusedBorderColor = wifiColor,
                            unfocusedBorderColor = if (isDark) Color.White.copy(alpha = 0.09f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
                            focusedLabelColor = wifiColor,
                            unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            cursorColor = wifiColor
                        ),
                        shape = DualBoostRadii.Control,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )

                    AnimatedVisibility(
                        visible = urlHint != null,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut()
                    ) {
                        if (urlHint != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(start = 6.dp, top = 6.dp)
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

                    Spacer(modifier = Modifier.height(if (isTwoPane) 10.dp else 14.dp))
                    HorizontalDivider(
                        thickness = 1.dp,
                        color = DualBoostSurfaces.divider()
                    )
                    Spacer(modifier = Modifier.height(if (isTwoPane) 4.dp else 6.dp))

                    // Watch While Downloading (clean open hairline-separated row, zero nested gray box)
                    val seqUi = SequentialStreamUiState.resolve(sequentialStreamMode, urlInput)
                    val isSequentialActive = seqUi.isEffectiveSequential

                    ListItem(
                        checked = isSequentialActive,
                        onCheckedChange = { isChecked ->
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.setSequentialStreamMode(isChecked)
                        },
                        shapes = ListItemDefaults.shapes(
                            shape = DualBoostRadii.Inset,
                            selectedShape = DualBoostRadii.Inset
                        ),
                        colors = ListItemDefaults.colors(
                            containerColor = Color.Transparent,
                            selectedContainerColor = wifiColor.copy(alpha = if (isDark) 0.08f else 0.06f)
                        ),
                        leadingContent = {
                            Surface(
                                shape = DualBoostRadii.Chip,
                                color = if (isSequentialActive) wifiColor.copy(alpha = 0.16f) else MaterialTheme.colorScheme.onSurface.copy(alpha = if (isDark) 0.07f else 0.05f),
                                modifier = Modifier.size(34.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        painter = painterResource(if (isSequentialActive) DualBoostIcons.PlayCircleFilled else DualBoostIcons.PlayCircle),
                                        contentDescription = null,
                                        tint = if (isSequentialActive) wifiColor else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                            }
                        },
                        supportingContent = {
                            Column {
                                Text(
                                    text = seqUi.statusText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isSequentialActive) wifiColor else MaterialTheme.colorScheme.onSurfaceVariant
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
                                        shape = DualBoostRadii.Chip,
                                        colors = AssistChipDefaults.assistChipColors(
                                            containerColor = insetWellColor,
                                            labelColor = MaterialTheme.colorScheme.onSurface
                                        ),
                                        border = DualBoostSurfaces.subtleControlBorder()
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
                                    checkedThumbColor = primaryButtonFg,
                                    checkedTrackColor = wifiColor,
                                    checkedIconColor = wifiColor,
                                    uncheckedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                                    uncheckedTrackColor = insetWellColor
                                )
                            )
                        },
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Watch While Downloading",
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    Spacer(modifier = Modifier.height(if (isTwoPane) 10.dp else 14.dp))

                    // Primary CTA (concentric 14.dp radius, crisp luminous active state & poised hairline dormant state)
                    val primaryAction = PrimaryActionUiState.resolve(downloadState, urlInput)
                    Button(
                        onClick = {
                            if (urlInput.isNotBlank()) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                focusManager.clearFocus()
                                keyboardController?.hide()
                                viewModel.startDownload()
                            }
                        },
                        shape = DualBoostRadii.Control,
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 54.dp),
                        enabled = primaryAction.isEnabled,
                        border = if (primaryAction.isEnabled) null else DualBoostSurfaces.subtleControlBorder(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = wifiColor,
                            contentColor = primaryButtonFg,
                            disabledContainerColor = insetWellColor,
                            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                        )
                    ) {
                        Icon(
                            painter = painterResource(if (primaryAction.isResumeStyle) DualBoostIcons.PlayArrow else DualBoostIcons.Bolt),
                            contentDescription = null,
                            modifier = Modifier.size(19.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = primaryAction.label,
                            style = MaterialTheme.typography.titleSmallEmphasized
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
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier
                            .weight(0.84f)
                            .verticalScroll(rememberScrollState())
                            .padding(4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        bannersAndTilesPane()
                        Spacer(modifier = Modifier.height(16.dp))
                        TrustCapabilitiesFooter()
                    }
                    Column(
                        modifier = Modifier
                            .weight(1.16f)
                            .verticalScroll(rememberScrollState())
                            .padding(4.dp),
                        verticalArrangement = Arrangement.Center
                    ) {
                        composerPane()
                    }
                }
            } else if (isTwoPane) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 24.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(4.dp)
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
                            .padding(4.dp)
                    ) {
                        statusPane()
                        Spacer(modifier = Modifier.height(24.dp))
                    }
                }
            } else if (downloadState is DownloadState.Idle) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp)
                        .padding(top = 12.dp, bottom = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    bannersAndTilesPane()
                    DualStreamConvergenceBridge(
                        isWifiActive = wifiAvailable,
                        isCellularActive = cellularAvailable && !isRoamingActive,
                        isTransferring = false,
                        wifiColor = wifiColor,
                        cellularColor = cellularColor,
                        modifier = Modifier.padding(horizontal = 2.dp)
                    )
                    composerPane()
                    Spacer(modifier = Modifier.weight(1f, fill = true))
                    Spacer(modifier = Modifier.height(24.dp))
                    TrustCapabilitiesFooter()
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp)
                        .padding(top = 8.dp, bottom = 24.dp)
                ) {
                    bannersAndTilesPane()
                    DualStreamConvergenceBridge(
                        isWifiActive = wifiAvailable,
                        isCellularActive = cellularAvailable && !isRoamingActive,
                        isTransferring = isDownloadRunning,
                        wifiColor = wifiColor,
                        cellularColor = cellularColor,
                        modifier = Modifier.padding(horizontal = 2.dp)
                    )
                    composerPane()
                    Spacer(modifier = Modifier.height(18.dp))
                    statusPane()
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
                        text = if (isPausedDialog) "Remove paused download?" else "Cancel this download?",
                        style = MaterialTheme.typography.titleLargeEmphasized,
                        textAlign = TextAlign.Center
                    )
                },
                text = {
                    Text(
                        text = if (isPausedDialog) {
                            "This removes the unfinished file and frees up space on your phone."
                        } else {
                            "This stops the download and deletes what has downloaded so far."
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
                            text = if (isPausedDialog) "Remove" else "Cancel download",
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
                            text = if (isPausedDialog) "Keep" else "Keep going",
                            style = MaterialTheme.typography.labelLargeEmphasized
                        )
                    }
                },
                containerColor = DualBoostSurfaces.dialog(),
                shape = DualBoostRadii.Card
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
                        text = "Keep downloading?",
                        style = MaterialTheme.typography.titleLargeEmphasized,
                        textAlign = TextAlign.Center
                    )
                },
                text = {
                    Text(
                        text = "Your file is still downloading. You can keep it running in the background or cancel it now.",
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
                        Text("Keep in background", style = MaterialTheme.typography.labelLargeEmphasized)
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
                        Text("Cancel download", style = MaterialTheme.typography.labelLargeEmphasized)
                    }
                },
                containerColor = DualBoostSurfaces.dialog(),
                shape = DualBoostRadii.Card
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
    accentColor: Color,
    signalLevel: Int = 4,
    badgeText: String? = null,
    borderStroke: BorderStroke? = null,
    shadowElevation: androidx.compose.ui.unit.Dp = 0.dp,
    compact: Boolean = false
) {
    val isDark = LocalIsDarkTheme.current
    val baseCard = if (isActive) DualBoostSurfaces.card() else DualBoostSurfaces.standbyTile()
    val tileContainerColor by animateColorAsState(
        targetValue = baseCard,
        animationSpec = tween(240),
        label = "NetworkCardTint"
    )
    val iconContainerColor by animateColorAsState(
        targetValue = if (isActive) accentColor.copy(alpha = if (isDark) 0.16f else 0.12f) else MaterialTheme.colorScheme.onSurface.copy(alpha = if (isDark) 0.07f else 0.05f),
        animationSpec = tween(240),
        label = "NetworkIconBg"
    )
    val titleColor = if (isActive) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    val subtitleColor = if (isActive) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.68f)
    val washTopColor = if (isActive) accentColor.copy(alpha = if (isDark) 0.10f else 0.055f) else Color.Transparent
    val cardShape = if (compact) DualBoostRadii.CompactCard else DualBoostRadii.Card

    val a11yLabel = buildNetworkCardAccessibilityLabel(
        title = title,
        subtitle = subtitle,
        isActive = isActive,
        signalLevel = signalLevel
    )

    Surface(
        modifier = modifier.semantics(mergeDescendants = true) { contentDescription = a11yLabel },
        shape = cardShape,
        color = tileContainerColor,
        border = borderStroke ?: DualBoostSurfaces.subtleControlBorder(),
        shadowElevation = if (isActive) shadowElevation else 0.dp
    ) {
        Box(
            modifier = Modifier.background(
                Brush.verticalGradient(listOf(washTopColor, Color.Transparent))
            )
        ) {
            if (compact) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = DualBoostRadii.Inset,
                        color = iconContainerColor,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (!badgeText.isNullOrBlank()) {
                                Text(
                                    text = badgeText,
                                    style = MaterialTheme.typography.titleSmallEmphasized,
                                    color = accentColor,
                                    maxLines = 1
                                )
                            } else {
                                Icon(
                                    painter = painterResource(iconRes),
                                    contentDescription = null,
                                    tint = if (isActive) accentColor else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.52f),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            color = titleColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(if (isActive) accentColor else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.30f))
                            )
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = subtitleColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    SignalBarsIndicator(
                        level = signalLevel,
                        isActive = isActive,
                        activeColor = accentColor,
                        inactiveColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (isDark) 0.22f else 0.16f)
                    )
                }
            } else {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = DualBoostRadii.Inset,
                            color = iconContainerColor,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                if (!badgeText.isNullOrBlank()) {
                                    Text(
                                        text = badgeText,
                                        style = MaterialTheme.typography.titleSmallEmphasized,
                                        color = accentColor,
                                        maxLines = 1
                                    )
                                } else {
                                    Icon(
                                        painter = painterResource(iconRes),
                                        contentDescription = null,
                                        tint = if (isActive) accentColor else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.52f),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                        SignalBarsIndicator(
                            level = signalLevel,
                            isActive = isActive,
                            activeColor = accentColor,
                            inactiveColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (isDark) 0.22f else 0.16f)
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmallEmphasized,
                        color = titleColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(if (isActive) accentColor else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.30f))
                        )
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                            color = subtitleColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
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
    modifier: Modifier = Modifier,
    primaryContainerColor: Color = MaterialTheme.colorScheme.primary,
    primaryContentColor: Color = MaterialTheme.colorScheme.onPrimary
) {
    val haptic = LocalHapticFeedback.current
    val secondaryBg = DualBoostSurfaces.insetWell()
    val secondaryBorder = DualBoostSurfaces.subtleControlBorder()
    val secondaryFg = MaterialTheme.colorScheme.onSurface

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
            shape = DualBoostRadii.Control,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .semantics(mergeDescendants = true) {},
            colors = ButtonDefaults.buttonColors(
                containerColor = primaryContainerColor,
                contentColor = primaryContentColor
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
                        shape = DualBoostRadii.Control,
                        border = secondaryBorder,
                        interactionSource = filesInteraction,
                        modifier = Modifier
                            .weight(1f)
                            .animateWidth(filesInteraction, compressionLimit = 8.dp)
                            .height(44.dp)
                            .semantics(mergeDescendants = true) {},
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = secondaryBg,
                            contentColor = secondaryFg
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
                        shape = DualBoostRadii.Control,
                        border = secondaryBorder,
                        interactionSource = shareInteraction,
                        modifier = Modifier
                            .weight(1f)
                            .animateWidth(shareInteraction, compressionLimit = 8.dp)
                            .height(44.dp)
                            .semantics(mergeDescendants = true) {},
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = secondaryBg,
                            contentColor = secondaryFg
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
