# Design System

## Design Philosophy
DualBoost Downloader embraces Material 3 Expressive ("Material You") design principles, tailored specifically for Android 17+ on Google Pixel devices and future-proofed for Android 18 and 19. The interface emphasizes functional clarity, physical network transparency, dynamic wallpaper harmonization, and tactile feedback.

## Visual Direction & Brand Identity
- **Pixel Native Material You**: Full dynamic color extraction (`dynamicDarkColorScheme` / `dynamicLightColorScheme`) that adapts in real-time to the user's Pixel wallpaper.
- **Adaptive App Icon (Google Material 3 Native — ADR-063)**:
  - Background: Clean, crisp pure white background (`#FFFFFF`) matching Google Pixel system apps (`res/drawable/ic_launcher_background.xml`).
  - Foreground: Mathematically symmetric 3-capsule vector mark (`res/drawable/ic_launcher_foreground.xml` using `aapt:attr` gradients) — left rounded diagonal capsule in Google Blue-to-Cyan (`#1A73E8` → `#00C2FF`) and right diagonal capsule in Royal Indigo-to-Violet (`#5E35B1` → `#926BFF`) converging into an exact Euclidean sapphire-iris teardrop overlap lens (`#312C94` → `#211D73`), paired with a centered vertical sky-cyan capsule shaft (`#2BD4EB` → `#00B4DC`). Strictly inside the safe circle (`26.25..81.75` x, `29.9..77.75` y).
  - Monochrome Layer: Minimal 2-path stroke silhouette (`res/drawable/ic_launcher_monochrome.xml`) for crisp Pixel Themed Icons in both dark and light launchers.
- **Edge-to-Edge System Integration & Native Splash Screen**: 100% transparent status bar and gesture navigation pill bar utilizing `enableEdgeToEdge(statusBarStyle = ..., navigationBarStyle = ...)` synced dynamically via `DisposableEffect(isDark)` + `WindowInsets.safeDrawing`. Android 12+ native splash screens (`res/values-v31/themes.xml`, `res/values-night-v31/themes.xml`) display the 3-capsule launcher icon seamlessly with zero extra dependency overhead.

## Colors & Themes
### Material You Dynamic Theming (Pixel Native Monet Engine)
The application uses Compose Material 3 `1.5.0` (`MaterialExpressiveTheme`, `MotionScheme.expressive()`, `DualBoostShapes` backed by `ShapeDefaults`, `DualBoostTypography` optical scale with `tnum` tabular numerals, and `DualBoostSurfaces` tonal helpers in `Theme.kt`, plus Material Symbols Rounded vector drawables in `DualBoostIcons.kt`) and fully embraces Material You dynamic color extraction (`dynamicColor = true`), harmonizing with the user's Pixel wallpaper and automatically switching between dynamic dark and dynamic light themes based on system Day/Night mode (with refined fallback `DarkColorScheme`/`LightColorScheme` including `surfaceBright`, `surfaceDim`, and `*Fixed` roles):
- **Canvas-to-Card Studio Hierarchy (`DualBoostSurfaces`, `resolveStudioSurfaceColors`, `DualBoostRadii` — ADR-065)**: Replaces flat matte borderless blobs and pastel full-tile blocks with calibrated architectural depth, concentric corner radii (`Card = 22.dp`, `CompactCard = 18.dp`, `Banner = 16.dp`, `Control = 14.dp`, `Inset = 12.dp`, `Chip = 10.dp`), and hairline edge definition:
  - *Dark Mode ("Obsidian Studio")*: Deep obsidian floor (`#0C1016` anchor, avoiding harsh `#000000`) → `#151A22` cards with top-lit specular hairline borders (`13% → 4%` white vertical gradient) → `#1C222D` inset wells → `#252D3B` tracks/pills; standby tiles recede quietly.
  - *Light Mode ("Porcelain Studio")*: Cool porcelain canvas (`#F1F4F9` anchor) → pure crisp white floating cards (`shadowElevation = 2.dp` + subtle `onSurface` hairline border) → `#F3F6FA` inset wells → `#E5EAF2` tracks/pills.
- **Precision Radio Tiles & Optically Balanced Accents (`NetworkCard`, `resolveChannelAccentPair`)**: Both active radio tiles sit on identical elevated card surfaces with a subtle top ambient accent wash (`10%` dark / `5.5%` light), hairline accent border, `40.dp` translucent `12.dp`-rounded icon well (`16% / 12%` wash + accent glyph or `4G`/`5G` monogram per the Universal Translucent Tint Pattern), live dot subtitle, and accent-matched `SignalBarsIndicator`. `resolveChannelAccentPair` blends dynamic Monet hues toward crisp cerulean (Wi-Fi) and royal iris-violet (Cellular) while leaving custom `StreamPalette` choices verbatim.
- **Signature Convergence Bridge, Twin-Dot Pill & De-Pilled Composer**:
  - `DualChannelStatusPill` displays twin luminous radio dots inside a crisp hairline capsule above the tiles.
  - `DualStreamConvergenceBridge` connects the left Wi-Fi tile and right Cellular tile via curved cubic-Bézier lanes into the composer card.
  - The `"New Download"` composer removes nested gray boxes: an `"HTTPS"` tag sits opposite the title, the URL input uses a `14.dp`-rounded `OutlinedTextField` (uniform `20.dp` link icon + `34.dp` paste chip inside a `48.dp` touch target), a `1.dp` hairline `HorizontalDivider` separates an open `"Watch While Downloading"` row, and the `54.dp` `"Boost Download"` CTA matches `14.dp` concentric corners (luminous accent when ready, crisp hairline-bordered dormant surface when empty).
  - Portrait `Idle` grounds the bottom of tall 20:9 displays with a quiet, borderless `TrustCapabilitiesFooter` (`Threat Guard`, `Resume-safe`, `HTTPS only`).
- **Responsive Two-Pane Landscape / Foldable Layout (`>= 600dp`)**: `DualBoostLayoutRules.useTwoPaneLayout(...)` splits wide screens into balanced columns (`0.84f` left / `1.16f` right when `Idle` with `bannersAndTilesPane` + `statusPane` + `TrustCapabilitiesFooter` left and `composerPane` right; `1f` / `1f` during active transfers). Stacked compact `NetworkCard(compact = true)` strips use `18.dp` `CompactCard` corners matching the composer card.
- **Live Smooth-Curve Speed Sparkline & Mobile Data Readout**: Active `Downloading` cards render a cubic-Bézier `DualChannelSparkline` with dashed mid-line and live endpoint dots backed by a bounded 30-sample `ThroughputHistoryBuffer`, `11.dp` `DualChannelProgressTrack`, `12.dp` translucent `ChannelTelemetryPill`s, and `formatMobileDataUsage(...)` on both `Downloading` and `Completed`. `FriendlyErrorFormatter` maps raw errors to plain-English copy.
- **Background Notification (`ic_stat_dualboost.xml`)**: Custom 24dp monochrome 3-capsule small icon, rich speed/ETA/mobile-data content (`formatRichNotificationContent`), and state-aware `Preview` / `Pause` / `Resume` / `Cancel` labels (`buildNotificationActionLabels`).
- **Minimalist Idle Layout**: Shows the bespoke dual-stream header, readiness pill, twin colorful hero radio tiles, floating "New Download" composer card, and a quiet single-line idle caption (`"Wi-Fi + mobile data acceleration for HTTPS"`). No placeholder card, drawer, or preset benchmark chips (ADR-050 / ADR-051).
- **Pause / Cancel / Discard Controls**: Harmonious `FilledTonalButton` controls (`secondaryContainer` for Pause and `Add to Queue`, soft `errorContainer.copy(alpha = 0.72f)` / `onErrorContainer` for Cancel/Discard).

### Functional Network Clarity Accents
To ensure physical network transparency across any wallpaper palette:
- **Wi-Fi Stream**: Electric Cyan (`#00E5FF` in Dark Mode, `#00838F` in Light Mode) applied to status dot, icon, and speed progress segment. Displays `Icons.Rounded.WifiOff` when disconnected.
- **Cellular (5G/LTE) Stream**: Neon Violet (`#B388FF` in Dark Mode, `#651FFF` in Light Mode) applied to status dot, icon, and speed progress segment. Displays `Icons.Rounded.SignalCellularOff` when disconnected.

## Typography & Motion
- **Signature Typeface (`Plus Jakarta Sans`) & Optical `Typography` Scale**: `DualBoostTypography` uses the bundled SIL OFL **Plus Jakarta Sans** variable font (`res/font/plus_jakarta_sans.ttf`, `FontVariation.weight(400..700)`) with explicit sizes, tighter negative tracking (`-1.0.sp` to `-0.1.sp`), balanced line heights, and weight hierarchy across `displaySmall` through `labelSmall` and `*Emphasized` styles. Tabular numerals (`fontFeatureSettings = "tnum"`) are applied to live speeds, ETA, byte counters, and percentages to prevent horizontal layout jitter.
- **Bespoke Brand Mark & Restrained Geometry (`DualBoostDesignComponents.kt`, ADR-062 / ADR-063)**:
  - `DualBoostBrandMark`: Exact Compose Canvas counterpart to `ic_launcher_foreground.xml`, rendering the two rounded converging capsule streams, exact teardrop overlap lens, and centered vertical shaft in live Monet `primary` / `tertiary` / blended accents.
  - `CircleShape` Icon Wells & Earned Completion Seal: Uses clean `CircleShape` tonal wells across tiles, toggles, URL controls, dialogs, and sheets (with a crisp `4G`/`5G`/`3G` monogram inside the active cellular circle), reserving `MaterialShapes.Cookie9Sided.toShape()` solely for the celebratory `Completed` checkmark seal.
  - `SignalBarsIndicator`: Hardware-style 4-bar capsule signal strength meter harmonized with each tile's `on*Container` foreground color, paired with concise single-word quality labels (`signalQualityWord`).
  - `HeroSpeedReadout` & `DualChannelProgressTrack`: `38.sp` bold tabular speed figure paired with a `15.sp` unit in one `Text` (`AnnotatedString`), above a sculpted `16.dp` capsule progress bar with a `3.dp` optical seam separating Wi-Fi and Cellular byte segments and color-matched `ChannelTelemetryPill`s.
- **Material Symbols Rounded Icons**: 33 bundled Android Vector Drawables (`res/drawable/ms_*.xml` mapped in `DualBoostIcons.kt`) rendered via `painterResource(...)`, replacing legacy `Icons.Rounded.*` and raw Unicode lightning emojis in status badges.
- **`MotionScheme.expressive()`**: Configured via `MaterialExpressiveTheme` in `Theme.kt` for spring-physics-based transitions across sheets, buttons, and controls (ADR-058 / ADR-060).
- **Shape-Morphing Buttons & Icon Buttons**: `ButtonDefaults.shapes()` and `ButtonDefaults.shapesFor(...)` (`ExtraSmallContainerHeight` / `MediumContainerHeight`) morph button corner radii smoothly on press; `ExpressiveTooltipIconButton` pairs `IconButtonDefaults.shapes()` with `TooltipBox` + `PlainTooltip` (`TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above)`).
- **Top Bar & Scroll/Toast Hygiene**: `CenterAlignedTopAppBar` uses `TopAppBarDefaults.pinnedScrollBehavior()` (`containerColor = DualBoostSurfaces.canvas()`, `scrolledContainerColor = DualBoostSurfaces.card()`), and in-app errors/notices route through Material 3 `SnackbarHost` instead of system `Toast`s.
- Smooth `animateFloatAsState` transitions on progress and `animateColorAsState` transitions on signal bars and active tile tints.
- Expressive state changes utilizing `AnimatedContent` cross-fades.
- Haptic tactile feedback (`HapticFeedbackType.LongPress` and `TextHandleMove`) on actions and completion.

## Layout & Components
- **Top Bar**: Pure Minimalist `CenterAlignedTopAppBar` displaying only `DualBoostBrandMark` + `"DualBoost"` with zero navigation icons and zero action buttons (ADR-051 / ADR-062).
- **Zero-Drawer Navigation**: Entire navigation drawer, hamburger menu, Settings/History/SpeedTest/Queue sheets, and preset chips remain removed in favor of single-screen direct interaction (ADR-050 / ADR-051).
- **Hero Network Tiles (`NetworkCard`)**: Equal-height borderless tonal tiles (`MaterialTheme.shapes.extraLarge`) with `CircleShape` icon wells, 4-bar capsule `SignalBarsIndicator`, concise single-line titles (`wifiDetails.shortLabel` / `cellularGeneration.detailLabel`), and single-line metadata subtitles (`6 GHz • 2400 Mbps`, `Carrier • Excellent`, `Roaming (Paused)`, `Modem standby`, or `Standby`).
- **Download Composer Card**: Floating borderless `MaterialTheme.shapes.extraLarge` tonal card containing the privacy-conscious clipboard suggestion pill, borderless filled `TextField` (`DualBoostSurfaces.insetWell()`), borderless `"Watch While Downloading"` checkable `ListItem` (with `CircleShape` icon well, `Switch` check thumb, and `"Reset to Auto"` `AssistChip`), and `56.dp` `"Boost Download"` / `"Resume Download"` CTA.
- **Smart URL Input, Calm Footer & Unified Cards (`ADR-066`)**:
  - `resolveUrlTrailingAction(...)` shows `Paste` when blank and swaps cleanly to `Clear (×)` when text is entered, reclaiming ~`48.dp` for long URLs.
  - `OutlinedTextField` configures `KeyboardType.Uri`, `ImeAction.Go`, `autoCorrectEnabled = false`, haptic error hint feedback, and auto-dismisses the keyboard on `Go` or `"Boost Download"`. `Scaffold(contentWindowInsets = WindowInsets.safeDrawing)` handles IME insets directly without duplicate `.imePadding()`.
  - `DualBoostTheme` provides `LocalIsDarkTheme` via `CompositionLocalProvider` so `DualBoostSurfaces`, `NetworkCard`, `DualStreamConvergenceBridge`, `DualChannelStatusPill`, `ChannelTelemetryPill`, and `SocialMediaModalSheet` always honor the active app theme rather than calling `isSystemInDarkTheme()` directly.
  - `Completed`, `AutoRecovering`, `Paused`, `Downloading`, and `Failed` cards share the unified `22.dp` card + top accent wash / hairline border language with `14.dp` button corners (`Preview` / `Resume` / `Open File` / `Boost Download` all share the primary accent color).
  - `DualStreamConvergenceBridge` animates a subtle reduced-motion-safe pulse (`ValueAnimator.areAnimatorsEnabled()`) along active legs only while transferring, and `DualChannelSparkline` adds color-dot legend labels + `"Peak X.X MB/s"` readout.
  - `buildNetworkCardAccessibilityLabel`, `buildSparklineAccessibilityLabel`, and `buildProgressAccessibilityLabel` supply plain-English TalkBack descriptions.
  - Removed the redundant `"Wi-Fi + mobile data acceleration for HTTPS"` line above `TrustCapabilitiesFooter`.
- **Completed / Paused / Failed / Threat Cards**: Unified borderless tonal cards matching `DualBoostSurfaces`; `Completed` groups file name and saved folder inside a subtle `onPrimaryContainer.copy(alpha = 0.07f)` inset and tints `"Show in Files"` / `"Share"` buttons inside `DownloadCompletedActions` to `onPrimaryContainer.copy(alpha = 0.11f)` for safe Monet contrast.

## Responsive Breakpoints
- Standard Phone Portrait (<600dp width): Single-column vertical layout.
- Landscape / Foldable (>600dp width): Dual-pane (Controls on left, active download meters on right).

## Component Patterns

### Buttons
- **Interactive `ButtonGroup` Rows**: Horizontal control rows (`Battery Warning`, `Preview / Pause / Cancel`, `Safe Discard / Override`, `Retry / Dismiss`, `Resume / Discard`, `Show in Files / Share`, and `SocialMediaModalSheet` actions) use Material 3 `1.5.0` `ButtonGroup` (`ButtonGroupDefaults.OverflowIndicator` with `leadingIcon`s in overflow `DropdownMenuItem`s, `customItem`, and `Modifier.animateWidth(...)`) paired with `ButtonDefaults.shapes()`.
- **Primary Action ("Boost Download")**: Full-width filled `Button` sized with `ButtonDefaults.MediumContainerHeight` / `ButtonDefaults.shapesFor(ButtonDefaults.MediumContainerHeight)`, primary container color.
- **Secondary / Control Action ("Pause", "Resume", Clipboard "Paste")**: `OutlinedButton` with `ButtonDefaults.shapes()` and compact actions sized with `ButtonDefaults.ExtraSmallContainerHeight` / `ButtonDefaults.shapesFor(...)`.

### Forms & Suggestions
- **Smart Context Pill Banner**: Expressive Material 3 `OutlinedCard` (`secondaryContainer`) displaying detected clipboard download URLs with an extra-small "Paste" `Button` and tooltip dismiss icon button.
- **URL Input Field**: Full-width `OutlinedTextField` using `OutlinedTextFieldDefaults.tonalColors()` and `OutlinedTextFieldDefaults.roundedShape`, single line, with explicit placeholder and `ExpressiveTooltipIconButton` paste/clear trailing controls.
- **Sequential Stream Toggle**: Checkable Material 3 `ListItem` with a `MaterialShapes.Cookie9Sided` icon badge, unscaled native `Switch` using `thumbContent` (`DualBoostIcons.Check`), and an `AssistChip` for "Reset to Auto".

### Cards
- **Download Input Card**: 24dp rounded container (`surfaceContainer`) containing the URL input field, optional privacy-conscious clipboard suggestion pill, Sequential Video Stream Mode toggle, and the primary "Boost Download" button. Developer preset benchmark buttons have been pruned for a clean consumer-first layout (ADR-050).
- **Download Telemetry Card**: High-contrast card with 4dp elevation containing sanitized filename (humanized, free of `%20`/`_20` encoding), real-time ETA countdown (`• 45s left (35.2 MB left)`), clean progress metric (`X of Y`), functional status badges (`⚡ Desktop Mode Active`, `⚡ Cloud Slicer Active`, or dynamic `⚡ Stream Ready • X MB buffered` / `⚡ Buffering Stream • X / 24 MB` styled in cohesive primary cyan), sleek 12dp dual-color contribution progress bar (Cyan for Wi-Fi, Violet for Mobile Data), real-time "Download Speed" hero display, individual Wi-Fi and Mobile Data telemetry tags in a single horizontal row, compact inline chip for single-stream mode, and an integrated single-row action layout with a solid primary Pixel cyan `[ ▶ Preview ]` CTA (`height = 48dp`, `RoundedCornerShape(14.dp)`, `primary` fill `#64D2FF` with `onPrimary` deep navy text `#003549`, `weight = 1.3f`) paired side-by-side with `[ || Pause ]` and `[ ✕ Cancel ]` in a unified horizontal control bar (ADR-053 & ADR-054). Internal developer debug telemetry badges (`4 MB Chunks`, `Balanced Timeout`, `Auto 5G`, `Custom UA`) have been removed for an uncluttered visual hierarchy (ADR-050).
- **Download Paused Card**: Elevated card (2dp elevation) displaying sanitized filename, frozen progress percentage, progress bar, preserved byte count, primary filled "Resume" button with Play icon, and error-tinted outlined "Discard" button with trash icon and safety confirmation.
- **Download Completed Card**: Container card (`primaryContainer`) displaying celebratory transfer summary (`⚡ 29.61 GB completed in 55m 55s at 9.0 MB/s avg • Aggregated Wi-Fi + 5G Boost ⚡`), formatted elapsed time, sanitized file name, clean folder indicator ("Saved to Downloads folder"), and a dedicated 2-tier action layout (`DownloadCompletedActions`):
  - **Hero Primary Action**: Full-width filled "Open File" button (`height = 48dp`, `RoundedCornerShape(14.dp)`, Play icon, semi-bold typography) optimized for thumb-reachability as the primary post-download intent (`ACTION_VIEW`).
  - **Split Secondary Action Row**: 50/50 balanced row (`height = 44dp`, `Modifier.weight(1f)`, 8dp gap) containing tonal filled "Show in Files" (`ACTION_VIEW_DOWNLOADS` / Google Files integration) and tonal filled "Share" button (`ACTION_SEND`, with icon + text label). Enforces strict single-line text constraints (`maxLines = 1`, `softWrap = false`, `overflow = TextOverflow.Ellipsis`, compact 12dp horizontal padding) and merged semantics, completely eliminating awkward multi-line wrapping and height misalignment across any device width.
- **System Tip Banner**: Flat card with `tertiaryContainer` background highlighting required OS settings (Developer Options).


### Navigation
- Pure Minimalist `CenterAlignedTopAppBar` featuring exclusively the centered brand mark (`[⚡] DualBoost`) with zero navigation drawer triggers and zero top-right button clutter, providing pristine symmetry and maximum focus on the download experience (ADR-051).
- Zero-Drawer Architecture: The legacy `ModalNavigationDrawer` has been eliminated. The app operates as an ultra-fast, single-surface utility where completed downloads are managed directly on the finished card via "Open File" and "Share" (ADR-051).

### Hero Network Cards
- **Symmetrical Equal-Height Grid**: Side-by-side cards in `Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min))` ensuring 100% equal height across both cards.
- **Single Icon + Pulsing Status Dot**: Clean visual hierarchy with exactly 1 interface icon in a tinted circle on the left, an animated pulsing connection dot on the top right, and qualitative signal metrics in the subtitle (`Excellent • 4/4 bars`). Redundant stacked text banner below the cards removed to let the glowing cards communicate status directly (ADR-050).

### Modals & Bottom Sheets
- **Speed Test Bottom Sheet (`ModalBottomSheet`)**: Rounded 28dp surface container modal delivering an interactive 3-phase automated benchmark (Wi-Fi 3s -> 5G 3s -> DualBoost 4s) with real-time animated speedometer digits, dynamic progress indicator, comparative cards, and celebratory Boost Gain summary banner.
- Android system dialogs for runtime permissions (`POST_NOTIFICATIONS`).

### Tables
- Not used. Structured key-value telemetry presented via `SpeedRow` components with horizontal space-between arrangement.

### Loading States
- **Server Probing & Auto-Recovery**: Expressive Material 3 `1.5.0` `LoadingIndicator` + `LinearWavyProgressIndicator` with explanatory text ("Connecting and probing server capabilities..." / recovery attempt details).
- **Social Media Stream Extraction**: Indeterminate `CircularWavyProgressIndicator` inside `SocialMediaModalSheet` using deterministic `rememberBottomSheetState`.
- **Segmented Transfer / Paused**: Dual-color proportional transfer bar during active downloads (with `Badge` percentage indicator) and flattened determinate `LinearWavyProgressIndicator(progress = ..., amplitude = { 0f })` when paused ($0.0 \dots 1.0$).

### Empty States
- **Minimalist Idle Screen**: When no download is running, the app maintains an uncluttered, distraction-free layout showing only the hero network cards and the "New Download" card (the redundant "Ready to Download" empty placeholder card is removed per ADR-050).

### Error States
- Red container card (`errorContainer`) containing explicit error messages (e.g., DNS failure, timeout, HTTP 404).
- **Actionable Error Recovery (`ADR-032`)**: Elevated failure card includes side-by-side `ButtonGroup` actions:
  - **Retry**: High-contrast filled `Button` with `ButtonDefaults.shapes()`, error container tint, and `DualBoostIcons.Refresh` to restart or re-attempt the transfer using the preserved URL.
  - **Dismiss**: Outlined `Button` with `ButtonDefaults.shapes()`, error border, and `DualBoostIcons.Close` to cleanly reset the UI state to `Idle`.

### Back Navigation & System Dialogs (`ADR-032`)
- **Smart Back Handling**: System back gestures first dismiss open modals, sheets, and drawers sequentially.
- **Active Download Interception Dialog**: When back is triggered while a download is running, an alert dialog appears with `DualBoostIcons.Download` icon:
  - "Minimize to Background" (`moveTaskToBack(true)`) allowing uninterrupted transfer while freeing the user to use other applications.
  - "Cancel Download" safely discarding the transfer and returning to `Idle`.
  - Outside tap / dismiss retains the user in the active transfer view.

### Animations
- Smooth linear progress transitions.
- Speed gauges dynamically update every 300-500ms without abrupt layout jumps.
- Zero-Flicker State Transitions: `AnimatedContent` uses `contentKey = { it::class }` so animations only fire when transitioning between major lifecycle states (`Idle`, `Probing`, `Downloading`, `Completed`), maintaining 100% solid opacity during active byte-stream updates.


### Badges & Status Indicators
- **Desktop Mode Active**: `primaryContainer` with 8.dp rounded corners, `1.dp` border at `primary.copy(alpha = 0.35f)`, displaying `⚡ Desktop Mode Active`.
- **Cloud Slicer Active**: `tertiaryContainer.copy(alpha = 0.85f)` with 8.dp rounded corners, `1.dp` border at `tertiary.copy(alpha = 0.35f)`, displaying `⚡ Cloud Slicer Active`. Rendered in both Downloading and Paused cards when stage 3 cloud stream slicing is engaged.
- **Battery Optimization Warning Banner (`ADR-033`)**: High-visibility `tertiaryContainer` card with `DualBoostIcons.BatteryAlert` warning users on aggressive OEM devices (Samsung, Xiaomi, Oppo, etc.) when battery optimization is unexempted, providing one-tap "Exempt App" navigation (`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`) and "Dismiss" actions.
- **VPN Active Status Banner (`ADR-033`)**: `secondaryContainer` card with `DualBoostIcons.VpnKey` informing users when an active VPN tunnel is detected and multi-stream acceleration is safely routed through the encrypted tunnel.
- **Data Roaming Guard Banner (`ADR-033`)**: High-contrast `errorContainer` warning banner with `DualBoostIcons.Warning` alerting users when cellular data is paused to prevent unexpected international or partner roaming fees.
- **Cellular Carrier Transparency & Modem Standby Diagnostics (`ADR-033`)**: Hero cellular card dynamically displays carrier name (`5G Cellular (Verizon)`). Subtitle indicates `Roaming (Paused)` or `Modem Standby`. When Wi-Fi is active and cellular drops into standby, the context banner provides clear guidance to toggle "Mobile data always active" in Android Developer Options.

### Top App Bar & Navigation
- Material 3 `CenterAlignedTopAppBar` with dynamic surface tint.
- Navigation icon: `Icons.Rounded.Menu` (hamburger ☰) on the top left opening the left navigation drawer.
- Action icons: None on top bar (clean header maintaining visual focus).
- Left Navigation Drawer: Displays app branding, Android 15 SDK 35 badge, "Settings" (`Icons.Rounded.Settings`), and "Speed Test Benchmark" items.

### Settings Modal Sheet (`SettingsBottomSheet` - ADR-049 Option 2)
- Material 3 `ModalBottomSheet` with `RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)`.
- **Header**: Centered 54dp circular hero badge (`CircleShape`) with 12% translucent brand tint, crisp `Icons.Rounded.VerifiedUser` icon (28dp), Title "Protection & Settings", and subtitle "All optimizations & security shields are active on auto-pilot".
- **Zero-Touch Architecture**: Removed all manual toggles and input fields. Converted from a configuration sheet into a reassuring, live **Protection & Automation Dashboard**.
- **Card 1: Antivirus & Threat Guard**: Displays green shield icon, `ACTIVE` status badge, "Always On • Blocking disguised malware & fake APKs", and technical description of 3-stage heuristic protection.
- **Card 2: Browser Identity & Adaptive Escalation**: Displays language icon, `AUTO` status badge, "Smart Auto • Phone with Desktop Chrome Failover", and explanation of automated Stage 2 Windows 11 Chrome spoofing whenever servers restrict mobile links.
- **Card 3: Automated Zero-Touch Engines**: Clean summary rows for Multi-Thread Concurrency (Auto), Chunk Slicing (Auto 1 MB–64 MB), Cellular Detection (Auto 5G/LTE), Network Timeout (Balanced), Cloud Slicer (Pre-configured), and Storage (Public Downloads).
- **Action Button**: Full-width "Done" button (`Icons.Rounded.Check`) dismissing modal.

### Security Threat UI Components (`ADR-038`, `ADR-060`)
- **SecurityThreatDialog**: Dedicated Material 3 `AlertDialog` (`MaterialTheme.shapes.largeIncreased`) presenting a prominent `MaterialShapes.Cookie9Sided` red shield badge (`errorContainer`), severity classification chip (`CRITICAL RISK • DOUBLE_EXTENSION`, `MaterialTheme.shapes.small`), original requested filename vs. actual disguised target payload in high-contrast monospace typography (`labelMediumEmphasized`), explanatory copy, and `ButtonDefaults.shapes()` actions (`[ 🛡️ Safe Discard (Recommended) ]` and `[ ⚠️ Download Anyway (At your own risk) ]`).
- **Threat Detected Inline Card**: Rendered in `MainActivity` during `DownloadState.ThreatDetected` with `1.5.dp` error border, red shield header, threat description, and `ButtonGroup` actions ("Safe Discard" and "Override & Download").

### Social Media Intake & Quality Modal (`ADR-039`, `ADR-058`, `ADR-060`)
- **SocialMediaModalSheet**: Material 3 `1.5.0` `ModalBottomSheet` (`BottomSheetDefaults.ExpandedShape`) using deterministic `rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))`, triggered on social link paste or Share Sheet intake:
  - **Platform Hero Badge**: 56dp `MaterialShapes.Cookie9Sided.toShape()` container with theme-adapted platform tint (`SocialPlatform.resolveBrandColorHex(isDark)`) and Material Symbols Rounded platform icon.
  - **URL Monospace Preview**: Compact `surfaceContainerHighest` pill with `DualBoostIcons.Link` icon and single-line URL truncation.
  - **Segmented Quality List**: 1-tap `SegmentedListItem` rows (`ListItemDefaults.segmentedShapes`, `ListItemDefaults.segmentedColors`) for `MAX (4K / 1080p)`, `HD 720p`, and `Audio Only (MP3)`.
  - **`ButtonGroup` Action Bar**: Animated side-by-side `ButtonGroup` actions (`Add to Queue`, `Boost Download`, `Dismiss`, `Retry` with `ButtonDefaults.shapes()`, `labelLargeEmphasized`, and `leadingIcon` overflow items).
  - **Resolving & Error Overlays**: Centered 56dp `CircularWavyProgressIndicator` during stream extraction, and dedicated error state with dismiss/retry recovery.

### Accessibility
- Minimum touch targets of 48x48dp for all buttons.
- Contrast ratio exceeding 4.5:1 for all text against backgrounds.
- Explicit `contentDescription` on non-text visual icons.

### Do Not
- Do NOT use unbranded generic gray progress bars when both networks are active.
- Do NOT bury interface status inside nested menus; Wi-Fi and 5G indicators must remain permanently visible at the top of the main screen.
- Do NOT hide download error messages behind generic toasts; render explicit failure cards with actionable recovery steps.
- Do NOT use developer or networking jargon in any user-facing text, tooltip, notification, or error message (no HTTP codes, threads, chunks, protocols, MIME types, parsing, endpoints, or raw exception names). Always use short, friendly, plain-English, action-oriented copy (`ADR-067`).
- Do NOT pair container tokens with accent tints (e.g. `primary` inside `primaryContainer`, or `error` inside `errorContainer`); strictly use designated on-tokens (`onPrimaryContainer`, `onErrorContainer`) to prevent contrast inversions across dynamic color palettes.
- Do NOT use un-branched static hex colors across dark and light themes; always use theme tokens or branch on `LocalIsDarkTheme.current` (provided by `DualBoostTheme`).


