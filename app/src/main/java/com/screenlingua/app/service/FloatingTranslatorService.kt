package com.screenlingua.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.View
import android.view.WindowManager
import androidx.collection.LruCache
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import com.screenlingua.app.MainActivity
import com.screenlingua.app.R
import com.screenlingua.app.ScreenLinguaApp
import com.screenlingua.app.accessibility.AccessibilityBridge
import com.screenlingua.app.accessibility.LiveScreenEvent
import com.screenlingua.app.capture.ColorSampler
import com.screenlingua.app.capture.FrameGrid
import com.screenlingua.app.capture.FrameMotionResult
import com.screenlingua.app.capture.FrameScrollTracker
import com.screenlingua.app.capture.MaskRect
import com.screenlingua.app.capture.OcrRecognizer
import com.screenlingua.app.capture.SampledColors
import com.screenlingua.app.capture.ScreenCaptureManager
import com.screenlingua.app.capture.ScreenCapturePermissionActivity
import com.screenlingua.app.data.model.CaptureEngineMode
import com.screenlingua.app.data.model.ScreenTextNode
import com.screenlingua.app.data.model.SupportedLanguages
import com.screenlingua.app.data.model.TranslatedBlock
import com.screenlingua.app.data.model.UserSettings
import com.screenlingua.app.overlay.BubbleVisualState
import com.screenlingua.app.overlay.FloatingBubbleController
import com.screenlingua.app.overlay.QuickMenuController
import com.screenlingua.app.overlay.TranslationOverlayView
import com.screenlingua.app.translation.TranslationCache
import com.screenlingua.app.util.ScreenSpeaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Persistent Foreground Service powering ScreenLingua's Dual-Engine Live Doom-Scroll Translator:
 *
 * 1. **Live Accessibility Engine**: ~18Hz zero-flicker live text replacement on native apps
 *    using trusted 100% opaque `TYPE_ACCESSIBILITY_OVERLAY`, pixel-delta shifting, and O(1) cache.
 * 2. **Live Scrolling OCR Engine**: continuous live translation for comics, memes, images, games,
 *    and custom-canvas apps (e.g. Facebook Lite). Tracks scroll motion in real time via
 *    [FrameScrollTracker] + Accessibility events, immediately shifts or clears stale boxes on
 *    scroll, and automatically re-translates settled frames with fresh-frame buffer draining.
 * 3. **Slide-Out Edge Side Bar (default)** + optional Floating Bubble + Quick Settings Tile.
 */
class FloatingTranslatorService : Service() {

    private val app by lazy { application as ScreenLinguaApp }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var windowManager: WindowManager
    private lateinit var notificationManager: NotificationManager
    private lateinit var bubbleController: FloatingBubbleController
    private lateinit var quickMenuController: QuickMenuController
    private lateinit var screenCaptureManager: ScreenCaptureManager
    private lateinit var screenSpeaker: ScreenSpeaker
    private val ocrRecognizer = OcrRecognizer()

    // Fallback overlay used ONLY if AccessibilityService is disconnected.
    private var fallbackOverlayView: TranslationOverlayView? = null
    private var isFallbackOverlayAttached: Boolean = false

    private var currentSettings: UserSettings = UserSettings()
    private var currentForegroundPackage: String? = null
    private var currentDominantSourceLang: String? = null

    private var isOverlayShowing: Boolean = false
    private var isLiveModeActive: Boolean = false
    private var isLiveOcrModeActive: Boolean = false
    private var isPaused: Boolean = false
    private var isScanning: Boolean = false
    private var isHiddenByAppOrKeyboard: Boolean = false

    private var lastRenderedBlocks: List<TranslatedBlock> = emptyList()
    private var lastRelayoutTimestampMs: Long = 0L
    private var lastAccessibilityScreenshotMs: Long = 0L

    private var initialScanJob: Job? = null
    private var liveRelayoutJob: Job? = null
    private var liveTranslateJob: Job? = null
    private var liveHeartbeatJob: Job? = null
    private var liveOcrSettleJob: Job? = null
    private var liveOcrRescanJob: Job? = null
    private var autoAppSwitchJob: Job? = null

    // Thread-safe state shared between main thread and MediaProjection capture thread for Live OCR.
    private val lastTrackedGridRef = AtomicReference<FrameGrid?>(null)
    private val activeMaskRectsRef = AtomicReference<List<MaskRect>>(emptyList())
    private val isCapturingCleanFrame = AtomicBoolean(false)
    @Volatile
    private var suppressVisualMotionUntilMs: Long = 0L
    @Volatile
    private var cumulativeVisualScrollY: Int = 0

    // Per-app sampled canvas background colors & per-block color cache so doom-scrolling
    // never flashes or needs repeated screenshots.
    private val appSurfaceColors = ConcurrentHashMap<String, SampledColors>()
    private val blockColorCache = LruCache<String, SampledColors>(1000)

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        createNotificationChannel()
        startForegroundWithType(includeMediaProjection = false)

        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        screenSpeaker = ScreenSpeaker(this)
        screenCaptureManager = ScreenCaptureManager(
            context = this,
            onProjectionStopped = {
                serviceScope.launch {
                    ServiceRuntimeState.update { it.copy(isMediaProjectionReady = false) }
                    startForegroundWithType(includeMediaProjection = false)
                    if (isLiveOcrModeActive && !AccessibilityBridge.isConnected.value) {
                        stopLiveSessionInternal()
                    }
                }
            }
        )

        quickMenuController = QuickMenuController(this, windowManager)
        bubbleController = FloatingBubbleController(
            context = this,
            windowManager = windowManager,
            onTapBubble = ::handleTriggerTap,
            onOpenQuickPanel = ::handleOpenQuickPanel,
            onRestoreTapped = ::stopTranslationAndRestore
        )

        ServiceRuntimeState.update { it.copy(isServiceRunning = true) }
        bubbleController.show()

        observeSettingsAndContext()
        observeLiveScreenEvents()
        observeSpeakerState()

        serviceScope.launch {
            app.modelManager.refreshDownloadedModels()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_STOP -> {
                serviceScope.launch {
                    app.settingsRepository.setFloatingServiceEnabled(false)
                    stopSelf()
                }
                return START_NOT_STICKY
            }

            ACTION_START_AND_TRANSLATE -> {
                bubbleController.show()
                serviceScope.launch {
                    delay(350L)
                    if (!isLiveModeActive && !isOverlayShowing) {
                        startTranslationSession(showInitialToast = true)
                    }
                }
            }

            ACTION_TOGGLE_TRANSLATE -> {
                handleTriggerTap()
            }

            ACTION_TOGGLE_PAUSE -> {
                togglePaused()
            }

            ACTION_SET_MEDIA_PROJECTION -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Int.MIN_VALUE)
                val projectionData = IntentCompat.getParcelableExtra(
                    intent,
                    EXTRA_PROJECTION_DATA,
                    Intent::class.java
                )
                val scanImmediately = intent.getBooleanExtra(EXTRA_SCAN_IMMEDIATELY, false)
                if (projectionData != null && resultCode != Int.MIN_VALUE) {
                    startForegroundWithType(includeMediaProjection = true)
                    val started = screenCaptureManager.start(resultCode, projectionData)
                    ServiceRuntimeState.update { it.copy(isMediaProjectionReady = started) }
                    if (started) {
                        bubbleController.showStatusToast("Live OCR screen capture ready")
                        if (scanImmediately) {
                            serviceScope.launch {
                                delay(320L)
                                if (currentSettings.liveScrollTranslation) {
                                    startLiveOcrSession(showInitialToast = true)
                                } else {
                                    triggerOcrSnapshotScan()
                                }
                            }
                        }
                    } else {
                        startForegroundWithType(includeMediaProjection = false)
                        bubbleController.showStatusToast("Could not start screen capture")
                    }
                }
            }

            ACTION_MEDIA_PROJECTION_DENIED -> {
                bubbleController.showStatusToast("OCR capture permission declined")
            }

            ACTION_REQUEST_OCR_CAPTURE -> {
                if (screenCaptureManager.isActive) {
                    if (currentSettings.liveScrollTranslation) {
                        startLiveOcrSession(showInitialToast = true)
                    } else {
                        triggerOcrSnapshotScan()
                    }
                } else {
                    startActivity(
                        ScreenCapturePermissionActivity.createIntent(
                            context = this,
                            scanImmediately = true
                        )
                    )
                }
            }

            else -> {
                bubbleController.show()
            }
        }

        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        appSurfaceColors.clear()
        clearOverlayVisualsOnly()
        quickMenuController.dismiss()
        if (::bubbleController.isInitialized) {
            bubbleController.onConfigurationChanged()
        }
        if (isLiveModeActive && !isPaused && !isHiddenByAppOrKeyboard) {
            if (isLiveOcrModeActive) {
                scheduleLiveOcrRescan(delayMs = 260L)
            } else {
                scheduleLiveRelayout(immediate = true)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopLiveOcrMotionTracking()
        cancelAllTranslationJobs()
        serviceScope.cancel()

        if (::screenSpeaker.isInitialized) {
            screenSpeaker.shutdown()
        }
        if (::quickMenuController.isInitialized) {
            quickMenuController.dismiss()
        }
        AccessibilityBridge.clearTrustedOverlay()
        detachFallbackOverlayView()
        if (::bubbleController.isInitialized) {
            bubbleController.destroy()
        }
        if (::screenCaptureManager.isInitialized) {
            screenCaptureManager.release()
        }
        ocrRecognizer.close()
        app.translationEngine.releaseTranslators()

        ServiceRuntimeState.reset()
        super.onDestroy()
    }

    private fun observeSpeakerState() {
        serviceScope.launch {
            screenSpeaker.isSpeaking.collect { speaking ->
                ServiceRuntimeState.update { it.copy(isSpeaking = speaking) }
            }
        }
    }

    private fun observeSettingsAndContext() {
        serviceScope.launch {
            combine(
                app.settingsRepository.settingsFlow,
                AccessibilityBridge.foregroundPackage,
                AccessibilityBridge.isImeVisible
            ) { settings, foregroundPkg, imeVisible ->
                Triple(settings, foregroundPkg, imeVisible)
            }.collect { (settings, foregroundPkg, imeVisible) ->
                val languageChanged = currentSettings.targetLanguageCode != settings.targetLanguageCode
                val bilingualChanged = currentSettings.bilingualMode != settings.bilingualMode
                val chromeFilterChanged = currentSettings.skipNavigationChrome != settings.skipNavigationChrome
                val engineModeChanged = currentSettings.captureEngineMode != settings.captureEngineMode

                currentSettings = settings
                currentForegroundPackage = foregroundPkg

                bubbleController.updateAppearance(
                    style = settings.controlStyle,
                    size = settings.bubbleSize,
                    opacity = settings.bubbleOpacity
                )

                val isExcludedApp = foregroundPkg != null && foregroundPkg in settings.excludedPackages
                val hiddenByIme = settings.autoHideOnKeyboard && imeVisible
                val shouldHide = isExcludedApp || hiddenByIme

                if (shouldHide != isHiddenByAppOrKeyboard) {
                    isHiddenByAppOrKeyboard = shouldHide
                    if (shouldHide) {
                        stopLiveOcrMotionTracking()
                        clearOverlayVisualsOnly()
                        quickMenuController.dismiss()
                        if (isExcludedApp) {
                            stopLiveSessionInternal()
                        }
                    } else if (isLiveModeActive && !isPaused) {
                        if (isLiveOcrModeActive) {
                            scheduleLiveOcrRescan(delayMs = 200L)
                        } else {
                            scheduleLiveRelayout(immediate = true)
                        }
                    }
                    bubbleController.setTemporarilyHidden(shouldHide)
                }

                if (languageChanged || engineModeChanged) {
                    updateNotification()
                    if ((isLiveModeActive || isOverlayShowing) && !isPaused && !shouldHide) {
                        startTranslationSession(showInitialToast = false)
                    }
                } else if (bilingualChanged && isOverlayShowing && lastRenderedBlocks.isNotEmpty()) {
                    renderBlocks(lastRenderedBlocks)
                } else if (chromeFilterChanged && isLiveModeActive && !isPaused && !shouldHide) {
                    if (isLiveOcrModeActive) {
                        scheduleLiveOcrRescan(delayMs = 120L)
                    } else {
                        scheduleLiveRelayout(immediate = true)
                    }
                }
            }
        }
    }

    private fun observeLiveScreenEvents() {
        serviceScope.launch {
            AccessibilityBridge.liveEvents.collect { event ->
                when (event) {
                    is LiveScreenEvent.Scrolled -> {
                        if (isPaused || isHiddenByAppOrKeyboard) return@collect
                        if (isLiveModeActive && isLiveOcrModeActive) {
                            // Live OCR + Accessibility connected: shift immediately if pixel delta exists,
                            // otherwise clear stale boxes right away so nothing floats over wrong content!
                            if (event.deltaX != 0 || event.deltaY != 0) {
                                offsetActiveOverlay(-event.deltaX, -event.deltaY)
                            } else if (isOverlayShowing) {
                                clearOverlayVisualsOnly()
                            }
                            scheduleLiveOcrRescan(delayMs = LIVE_OCR_SETTLE_DELAY_MS)
                        } else if (isLiveModeActive) {
                            scheduleLiveRelayout(immediate = false)
                        } else if (isOverlayShowing) {
                            stopTranslationAndRestore()
                        }
                    }

                    LiveScreenEvent.ContentChanged -> {
                        if (isPaused || isHiddenByAppOrKeyboard) return@collect
                        if (isLiveModeActive && !isLiveOcrModeActive) {
                            scheduleLiveRelayout(immediate = false)
                        } else if (isLiveModeActive && isLiveOcrModeActive && !screenCaptureManager.isActive) {
                            // Accessibility-only OCR mode: wait for scroll settle before re-capturing.
                            scheduleLiveOcrRescan(delayMs = ACCESSIBILITY_OCR_SETTLE_DELAY_MS)
                        }
                    }

                    LiveScreenEvent.Settled -> {
                        if (isPaused || isHiddenByAppOrKeyboard) return@collect
                        if (isLiveModeActive && isLiveOcrModeActive) {
                            scheduleLiveOcrRescan(delayMs = 100L)
                        } else if (isLiveModeActive) {
                            scheduleLiveRelayout(immediate = true)
                        }
                    }

                    is LiveScreenEvent.AppSwitched -> {
                        handleAppSwitch(event.packageName)
                    }
                }
            }
        }
    }

    private fun handleAppSwitch(newPackage: String) {
        currentDominantSourceLang = null
        autoAppSwitchJob?.cancel()

        // Always clear previous app's blocks immediately so nothing bleeds onto the new app.
        clearOverlayVisualsOnly()

        if (isPaused || newPackage in currentSettings.excludedPackages) {
            stopLiveSessionInternal()
            return
        }

        val shouldAutoTranslateApp = newPackage in currentSettings.autoTranslatePackages
        if (shouldAutoTranslateApp) {
            autoAppSwitchJob = serviceScope.launch {
                delay(280L)
                if (!isPaused && !isHiddenByAppOrKeyboard &&
                    AccessibilityBridge.foregroundPackage.value == newPackage
                ) {
                    startTranslationSession(showInitialToast = false)
                }
            }
        } else {
            stopLiveSessionInternal()
        }
    }

    private fun handleTriggerTap() {
        quickMenuController.dismiss()
        if (isPaused) {
            isPaused = false
            ServiceRuntimeState.update { it.copy(isPaused = false) }
            syncBubbleState()
            updateNotification()
            bubbleController.showStatusToast("ScreenLingua resumed")
            return
        }

        if (isLiveModeActive || isOverlayShowing) {
            stopTranslationAndRestore()
        } else {
            startTranslationSession(showInitialToast = true)
        }
    }

    private fun handleOpenQuickPanel(
        anchorX: Int,
        anchorY: Int,
        anchorWidthPx: Int,
        snappedLeft: Boolean,
        slideFromEdge: Boolean
    ) {
        val fgPkg = currentForegroundPackage
        val fgAppName = fgPkg?.let { resolveAppLabel(it) }
        val isAutoApp = fgPkg != null && fgPkg in currentSettings.autoTranslatePackages

        quickMenuController.show(
            anchorX = anchorX,
            anchorY = anchorY,
            anchorWidthPx = anchorWidthPx,
            snappedLeft = snappedLeft,
            slideFromEdge = slideFromEdge,
            state = QuickMenuController.MenuState(
                currentTargetCode = currentSettings.targetLanguageCode,
                downloadedLanguageCodes = app.modelManager.downloadedLanguages.value,
                captureEngineMode = currentSettings.captureEngineMode,
                isAccessibilityLive = AccessibilityBridge.isConnected.value,
                isOverlayActive = isOverlayShowing,
                isLiveModeActive = isLiveModeActive,
                isLiveOcrActive = isLiveOcrModeActive,
                isBilingualMode = currentSettings.bilingualMode,
                isPaused = isPaused,
                isSpeaking = screenSpeaker.isSpeaking.value,
                hasTranslatedBlocks = lastRenderedBlocks.isNotEmpty(),
                foregroundAppName = fgAppName,
                isCurrentAppAutoTranslated = isAutoApp
            ),
            listener = object : QuickMenuController.Listener {
                override fun onTranslateOrRestore() {
                    handleTriggerTap()
                }

                override fun onSelectCaptureEngine(mode: CaptureEngineMode) {
                    serviceScope.launch {
                        app.settingsRepository.setCaptureEngineMode(mode)
                        bubbleController.showStatusToast("Engine: ${mode.shortLabel}")
                        if (!isPaused && !isHiddenByAppOrKeyboard) {
                            if (mode == CaptureEngineMode.LIVE_OCR_COMICS && !isLiveModeActive) {
                                startLiveOcrSession(showInitialToast = true)
                            }
                        }
                    }
                }

                override fun onTriggerOcrScan() {
                    if (isPaused) {
                        isPaused = false
                        ServiceRuntimeState.update { it.copy(isPaused = false) }
                    }
                    stopLiveSessionInternal()
                    if (screenCaptureManager.isActive ||
                        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && AccessibilityBridge.isConnected.value)
                    ) {
                        triggerOcrSnapshotScan()
                    } else {
                        startActivity(
                            ScreenCapturePermissionActivity.createIntent(
                                context = this@FloatingTranslatorService,
                                scanImmediately = true
                            )
                        )
                    }
                }

                override fun onSelectTargetLanguage(languageCode: String) {
                    serviceScope.launch {
                        app.settingsRepository.setTargetLanguageCode(languageCode)
                        val name = SupportedLanguages.displayNameFor(languageCode)
                        bubbleController.showStatusToast("Target: $name")
                    }
                }

                override fun onToggleBilingualMode() {
                    serviceScope.launch {
                        val next = !currentSettings.bilingualMode
                        app.settingsRepository.setBilingualMode(next)
                        bubbleController.showStatusToast(
                            if (next) "Bilingual Compare ON" else "Native Replace ON"
                        )
                    }
                }

                override fun onToggleAlwaysTranslateCurrentApp() {
                    val pkg = currentForegroundPackage ?: return
                    serviceScope.launch {
                        val wasEnabled = pkg in currentSettings.autoTranslatePackages
                        app.settingsRepository.toggleAutoTranslatePackage(pkg)
                        val label = resolveAppLabel(pkg)
                        if (!wasEnabled) {
                            bubbleController.showStatusToast("Always translating $label")
                            if (!isLiveModeActive && !isPaused) {
                                startTranslationSession(showInitialToast = false)
                            }
                        } else {
                            bubbleController.showStatusToast("Removed $label auto-translate")
                        }
                    }
                }

                override fun onCopyTranslatedText() {
                    copyCurrentTranslationsToClipboard()
                }

                override fun onToggleReadAloud() {
                    if (screenSpeaker.isSpeaking.value) {
                        screenSpeaker.stop()
                        bubbleController.showStatusToast("Stopped reading")
                    } else {
                        val text = lastRenderedBlocks.joinToString("\n\n") { it.translatedText }.trim()
                        if (text.isNotEmpty()) {
                            screenSpeaker.speak(text, currentSettings.targetLanguageCode)
                            bubbleController.showStatusToast("Reading screen aloud…")
                        }
                    }
                }

                override fun onTogglePause() {
                    togglePaused()
                }

                override fun onOpenSettings() {
                    val intent = Intent(this@FloatingTranslatorService, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                    startActivity(intent)
                }

                override fun onStopService() {
                    serviceScope.launch {
                        app.settingsRepository.setFloatingServiceEnabled(false)
                        stopSelf()
                    }
                }
            }
        )
    }

    private fun copyCurrentTranslationsToClipboard() {
        val text = lastRenderedBlocks.joinToString("\n\n") { it.translatedText }.trim()
        if (text.isEmpty()) {
            bubbleController.showStatusToast("Nothing translated to copy")
            return
        }
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("ScreenLingua Translation", text))
        bubbleController.showStatusToast("Copied ${lastRenderedBlocks.size} blocks")
    }

    private fun togglePaused() {
        isPaused = !isPaused
        if (isPaused) {
            stopTranslationAndRestore()
            bubbleController.showStatusToast("Translator paused")
        } else {
            bubbleController.showStatusToast("Translator active")
        }
        ServiceRuntimeState.update { it.copy(isPaused = isPaused) }
        syncBubbleState()
        updateNotification()
    }

    /**
     * Entry point for starting live translation. Routes cleanly to:
     * - **Live Scrolling OCR Engine** when user chose `LIVE_OCR_COMICS`, OR when Accessibility
     *   is disconnected, OR when Accessibility finds 0 readable text nodes (e.g. comic/game/Facebook Lite).
     * - **Live Accessibility Engine** when Accessibility is connected and readable text nodes exist.
     */
    private fun startTranslationSession(showInitialToast: Boolean) {
        if (isPaused || isHiddenByAppOrKeyboard) return

        val accessibilityReady = AccessibilityBridge.isConnected.value
        val preferComicsOcr = currentSettings.captureEngineMode == CaptureEngineMode.LIVE_OCR_COMICS

        if (preferComicsOcr || !accessibilityReady) {
            startLiveOcrSession(showInitialToast = showInitialToast)
            return
        }

        stopLiveOcrMotionTracking()
        cancelAllTranslationJobs()
        val enableLive = currentSettings.liveScrollTranslation

        initialScanJob = serviceScope.launch {
            isScanning = true
            ServiceRuntimeState.update { it.copy(isScanning = true) }
            syncBubbleState()

            var sampledBitmap: Bitmap? = null
            try {
                clearOverlayVisualsOnly()
                val screenBounds = getScreenBounds()
                val isDark = isSystemDarkMode()
                val pkg = currentForegroundPackage ?: "default"

                // Sample exact background palette ONCE before showing the overlay.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    bubbleController.setTemporarilyHidden(true)
                    delay(45L)
                    sampledBitmap = AccessibilityBridge.takeAccessibilityScreenshot()
                    lastAccessibilityScreenshotMs = SystemClock.uptimeMillis()
                    if (!isHiddenByAppOrKeyboard) {
                        bubbleController.setTemporarilyHidden(false)
                    }
                    if (sampledBitmap != null) {
                        appSurfaceColors[pkg] = ColorSampler.sampleAppSurfaceColor(sampledBitmap, isDark)
                    }
                } else if (screenCaptureManager.isActive) {
                    bubbleController.setTemporarilyHidden(true)
                    delay(45L)
                    sampledBitmap = screenCaptureManager.captureSingleFrame(requireFreshFrame = true)
                    if (!isHiddenByAppOrKeyboard) {
                        bubbleController.setTemporarilyHidden(false)
                    }
                    if (sampledBitmap != null) {
                        appSurfaceColors[pkg] = ColorSampler.sampleAppSurfaceColor(sampledBitmap, isDark)
                    }
                }

                val appSurface = appSurfaceColors[pkg] ?: ColorSampler.defaultColors(isDark)
                val (topChrome, bottomChrome) = computeChromeInsetsPx()

                val extractedNodes = withContext(Dispatchers.Default) {
                    AccessibilityBridge.captureVisibleTextNodes(
                        ownPackageName = packageName,
                        screenBounds = screenBounds,
                        screenshotForColors = sampledBitmap,
                        fallbackDarkTheme = isDark,
                        skipNavigationChrome = currentSettings.skipNavigationChrome,
                        topChromeInsetPx = topChrome,
                        bottomChromeInsetPx = bottomChrome
                    )
                }

                // Store sampled per-block colors for instant reuse during scrolling.
                for (node in extractedNodes) {
                    val bg = node.sampledBackgroundColor
                    val fg = node.sampledTextColor
                    if (bg != null && fg != null) {
                        blockColorCache.put(
                            colorCacheKey(pkg, node.originalText),
                            SampledColors(bg, fg, isFallback = false)
                        )
                    }
                }

                // If Accessibility found NO text nodes (e.g. comic image / game / Facebook Lite canvas),
                // automatically promote to Live Scrolling OCR Mode instead of failing or freezing!
                if (extractedNodes.isEmpty() && currentSettings.ocrFallbackEnabled) {
                    if (sampledBitmap != null && !sampledBitmap.isRecycled) {
                        sampledBitmap.recycle()
                        sampledBitmap = null
                    }
                    isScanning = false
                    startLiveOcrSession(showInitialToast = showInitialToast)
                    return@launch
                }

                if (extractedNodes.isEmpty()) {
                    bubbleController.showStatusToast("No readable text found • Try Comics/OCR mode")
                    return@launch
                }

                val result = withContext(Dispatchers.Default) {
                    app.translationEngine.translateScreenNodes(
                        nodes = extractedNodes,
                        targetLanguageCode = currentSettings.targetLanguageCode,
                        requireWifiForMissingModels = currentSettings.wifiOnlyModelDownloads,
                        isDarkThemeFallback = isDark,
                        appSurfaceColors = appSurface,
                        hintDominantSourceLang = currentDominantSourceLang,
                        onProgressMessage = { msg ->
                            serviceScope.launch(Dispatchers.Main.immediate) {
                                bubbleController.showStatusToast(msg, durationMs = 3500L)
                            }
                        }
                    )
                }

                if (result.errorMessage != null) {
                    bubbleController.showStatusToast(result.errorMessage, durationMs = 3500L)
                    return@launch
                }

                if (result.detectedSourceLanguage != null) {
                    currentDominantSourceLang = result.detectedSourceLanguage
                }

                if (result.blocks.isEmpty()) {
                    if (enableLive) {
                        activateLiveAccessibilityMode()
                        if (showInitialToast) {
                            val targetName = SupportedLanguages.displayNameFor(currentSettings.targetLanguageCode)
                            bubbleController.showStatusToast("Live Mode ON • Scroll for non-$targetName posts")
                        }
                    } else if (showInitialToast) {
                        val targetName = SupportedLanguages.displayNameFor(currentSettings.targetLanguageCode)
                        bubbleController.showStatusToast("Screen already appears to be in $targetName")
                    }
                    return@launch
                }

                if (enableLive) {
                    activateLiveAccessibilityMode()
                    performInstantLiveRelayout(triggerBackgroundTranslate = false)
                    if (showInitialToast) {
                        bubbleController.showStatusToast(
                            "Live Translate ON (${result.blocks.size} blocks)"
                        )
                    }
                } else {
                    renderBlocks(result.blocks)
                    if (showInitialToast) {
                        bubbleController.showStatusToast("Translated ${result.blocks.size} blocks")
                    }
                }
            } finally {
                if (sampledBitmap != null && !sampledBitmap.isRecycled) {
                    sampledBitmap.recycle()
                }
                if (!isHiddenByAppOrKeyboard) {
                    bubbleController.setTemporarilyHidden(false)
                }
                isScanning = false
                ServiceRuntimeState.update {
                    it.copy(
                        isScanning = false,
                        isOverlayActive = isOverlayShowing,
                        isLiveModeActive = isLiveModeActive,
                        isLiveOcrActive = isLiveOcrModeActive
                    )
                }
                syncBubbleState()
                updateNotification()
            }
        }
    }

    // -------------------------------------------------------------------------
    // Engine 1: Live Accessibility Mode (~18Hz zero-flicker DOM tracking)
    // -------------------------------------------------------------------------

    private fun activateLiveAccessibilityMode() {
        stopLiveOcrMotionTracking()
        isLiveModeActive = true
        isLiveOcrModeActive = false
        ServiceRuntimeState.update {
            it.copy(isLiveModeActive = true, isLiveOcrActive = false)
        }
        syncBubbleState()
        startLiveHeartbeatLoop()
    }

    private fun startLiveHeartbeatLoop() {
        liveHeartbeatJob?.cancel()
        liveHeartbeatJob = serviceScope.launch {
            while (isActive && isLiveModeActive && !isLiveOcrModeActive) {
                delay(LIVE_HEARTBEAT_MS)
                if (!isPaused && !isHiddenByAppOrKeyboard && !quickMenuController.isShowing()) {
                    val elapsed = SystemClock.uptimeMillis() - lastRelayoutTimestampMs
                    if (elapsed >= LIVE_HEARTBEAT_MS) {
                        performInstantLiveRelayout(triggerBackgroundTranslate = true)
                    }
                }
            }
        }
    }

    private fun scheduleLiveRelayout(immediate: Boolean) {
        if (!isLiveModeActive || isLiveOcrModeActive || isPaused || isHiddenByAppOrKeyboard) return
        val now = SystemClock.uptimeMillis()
        val elapsed = now - lastRelayoutTimestampMs

        if (immediate || elapsed >= LIVE_RELAYOUT_MIN_INTERVAL_MS) {
            liveRelayoutJob?.cancel()
            liveRelayoutJob = serviceScope.launch {
                performInstantLiveRelayout(triggerBackgroundTranslate = true)
            }
        } else if (liveRelayoutJob?.isActive != true) {
            val waitMs = (LIVE_RELAYOUT_MIN_INTERVAL_MS - elapsed).coerceAtLeast(10L)
            liveRelayoutJob = serviceScope.launch {
                delay(waitMs)
                performInstantLiveRelayout(triggerBackgroundTranslate = true)
            }
        }
    }

    private suspend fun performInstantLiveRelayout(triggerBackgroundTranslate: Boolean) {
        if (!isLiveModeActive || isLiveOcrModeActive || isPaused || isHiddenByAppOrKeyboard) return
        lastRelayoutTimestampMs = SystemClock.uptimeMillis()

        val screenBounds = getScreenBounds()
        val isDark = isSystemDarkMode()
        val pkg = currentForegroundPackage ?: "default"
        val appSurface = appSurfaceColors[pkg] ?: ColorSampler.defaultColors(isDark)
        val (topChrome, bottomChrome) = computeChromeInsetsPx()

        val rawNodes = withContext(Dispatchers.Default) {
            AccessibilityBridge.captureVisibleTextNodes(
                ownPackageName = packageName,
                screenBounds = screenBounds,
                screenshotForColors = null,
                fallbackDarkTheme = isDark,
                skipNavigationChrome = currentSettings.skipNavigationChrome,
                topChromeInsetPx = topChrome,
                bottomChromeInsetPx = bottomChrome
            )
        }

        if (!isLiveModeActive || isLiveOcrModeActive || isPaused || isHiddenByAppOrKeyboard) return

        val coloredNodes = rawNodes.map { node ->
            val cachedColor = blockColorCache[colorCacheKey(pkg, node.originalText)]
            if (cachedColor != null) {
                node.copy(
                    sampledBackgroundColor = cachedColor.backgroundColor,
                    sampledTextColor = cachedColor.textColor
                )
            } else {
                node
            }
        }

        val partition = app.translationEngine.partitionCached(
            nodes = coloredNodes,
            targetLanguageCode = currentSettings.targetLanguageCode,
            appSurfaceColors = appSurface
        )

        if (partition.cachedBlocks.isNotEmpty()) {
            renderBlocks(partition.cachedBlocks)
        } else if (coloredNodes.isEmpty() || partition.uncachedNodes.isEmpty()) {
            clearOverlayVisualsOnly()
        }

        if (triggerBackgroundTranslate &&
            partition.uncachedNodes.isNotEmpty() &&
            liveTranslateJob?.isActive != true
        ) {
            val nodesToTranslate = partition.uncachedNodes
            val targetCode = currentSettings.targetLanguageCode
            liveTranslateJob = serviceScope.launch {
                val result = withContext(Dispatchers.Default) {
                    app.translationEngine.translateScreenNodes(
                        nodes = nodesToTranslate,
                        targetLanguageCode = targetCode,
                        requireWifiForMissingModels = currentSettings.wifiOnlyModelDownloads,
                        isDarkThemeFallback = isDark,
                        appSurfaceColors = appSurface,
                        hintDominantSourceLang = currentDominantSourceLang,
                        onProgressMessage = { msg ->
                            serviceScope.launch(Dispatchers.Main.immediate) {
                                bubbleController.showStatusToast(msg, durationMs = 3000L)
                            }
                        }
                    )
                }
                if (result.detectedSourceLanguage != null && currentDominantSourceLang == null) {
                    currentDominantSourceLang = result.detectedSourceLanguage
                }
                if (result.errorMessage != null) {
                    bubbleController.showStatusToast(result.errorMessage, durationMs = 3000L)
                } else if (isLiveModeActive && !isLiveOcrModeActive &&
                    !isPaused && !isHiddenByAppOrKeyboard && result.blocks.isNotEmpty()
                ) {
                    performInstantLiveRelayout(triggerBackgroundTranslate = false)
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Engine 2: Live Scrolling OCR Engine (Comics, Memes, Images, Facebook Lite)
    // -------------------------------------------------------------------------

    private fun startLiveOcrSession(showInitialToast: Boolean) {
        if (isPaused || isHiddenByAppOrKeyboard) return

        val canUseMediaProjection = screenCaptureManager.isActive
        val canUseAccessibilityShot =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && AccessibilityBridge.isConnected.value

        if (!canUseMediaProjection && !canUseAccessibilityShot) {
            startActivity(
                ScreenCapturePermissionActivity.createIntent(
                    context = this,
                    scanImmediately = true
                )
            )
            return
        }

        cancelAllTranslationJobs()
        stopLiveOcrMotionTracking()

        isLiveModeActive = currentSettings.liveScrollTranslation
        isLiveOcrModeActive = isLiveModeActive

        ServiceRuntimeState.update {
            it.copy(
                isLiveModeActive = isLiveModeActive,
                isLiveOcrActive = isLiveOcrModeActive
            )
        }
        syncBubbleState()
        updateNotification()

        liveOcrRescanJob = serviceScope.launch {
            runCleanOcrFramePass(showFeedbackToast = showInitialToast)
            if (isLiveModeActive && isLiveOcrModeActive && !isPaused && !isHiddenByAppOrKeyboard) {
                startLiveOcrMotionTracking()
            }
        }
    }

    private fun startLiveOcrMotionTracking() {
        if (!screenCaptureManager.isActive) return
        val topIgnore = getStatusBarHeightPx() + (10 * resources.displayMetrics.density).roundToInt()
        val bottomIgnore = getNavigationBarHeightPx() + (6 * resources.displayMetrics.density).roundToInt()

        screenCaptureManager.setLiveMotionObserver(
            topIgnorePx = topIgnore,
            bottomIgnorePx = bottomIgnore,
            minIntervalMs = LIVE_OCR_MOTION_INTERVAL_MS
        ) { currentGrid ->
            if (!isLiveModeActive || !isLiveOcrModeActive || isPaused || isHiddenByAppOrKeyboard) {
                return@setLiveMotionObserver
            }
            if (isCapturingCleanFrame.get()) return@setLiveMotionObserver
            val now = SystemClock.uptimeMillis()
            if (now < suppressVisualMotionUntilMs) return@setLiveMotionObserver

            val prevGrid = lastTrackedGridRef.get()
            if (prevGrid == null) {
                lastTrackedGridRef.set(currentGrid)
                return@setLiveMotionObserver
            }

            val masks = activeMaskRectsRef.get()
            when (val motion = FrameScrollTracker.detectMotion(prevGrid, currentGrid, masks)) {
                FrameMotionResult.Static -> {
                    // Underlying app is stationary — zero work, zero flicker.
                }

                is FrameMotionResult.Scrolled -> {
                    lastTrackedGridRef.set(currentGrid)
                    cumulativeVisualScrollY += motion.deltaYPx
                    // Prevent feedback loop from our own overlay shift frame.
                    suppressVisualMotionUntilMs = now + 50L
                    serviceScope.launch(Dispatchers.Main.immediate) {
                        if (!isLiveModeActive || !isLiveOcrModeActive) return@launch
                        // If scrolled far enough that new posts entered, keep tracking smoothly;
                        // shift existing boxes immediately so comic bubbles glide with your finger!
                        offsetActiveOverlay(0, motion.deltaYPx)
                        refreshActiveMaskRectsSnapshot()
                        // If scrolled more than ~60% of screen height without pausing, clear old boxes cleanly.
                        val screenH = getScreenBounds().height()
                        if (abs(cumulativeVisualScrollY) > (screenH * 0.65f)) {
                            clearOverlayVisualsOnly()
                        }
                        scheduleLiveOcrRescan(delayMs = LIVE_OCR_SETTLE_DELAY_MS)
                    }
                }

                is FrameMotionResult.SceneChanged -> {
                    lastTrackedGridRef.set(currentGrid)
                    suppressVisualMotionUntilMs = now + 80L
                    serviceScope.launch(Dispatchers.Main.immediate) {
                        if (!isLiveModeActive || !isLiveOcrModeActive) return@launch
                        // Immediately hide stale boxes so old translations NEVER float over wrong content!
                        clearOverlayVisualsOnly()
                        scheduleLiveOcrRescan(delayMs = LIVE_OCR_SETTLE_DELAY_MS)
                    }
                }
            }
        }
    }

    private fun stopLiveOcrMotionTracking() {
        if (::screenCaptureManager.isInitialized) {
            screenCaptureManager.setLiveMotionObserver(onFrameGrid = null)
        }
        lastTrackedGridRef.set(null)
        activeMaskRectsRef.set(emptyList())
        cumulativeVisualScrollY = 0
    }

    private fun scheduleLiveOcrRescan(delayMs: Long) {
        if (!isLiveModeActive || !isLiveOcrModeActive || isPaused || isHiddenByAppOrKeyboard) return
        liveOcrSettleJob?.cancel()
        liveOcrSettleJob = serviceScope.launch {
            delay(delayMs)
            if (!isLiveModeActive || !isLiveOcrModeActive || isPaused || isHiddenByAppOrKeyboard) return@launch
            if (quickMenuController.isShowing()) return@launch
            if (liveOcrRescanJob?.isActive == true) return@launch
            liveOcrRescanJob = serviceScope.launch {
                runCleanOcrFramePass(showFeedbackToast = false)
            }
        }
    }

    private suspend fun runCleanOcrFramePass(showFeedbackToast: Boolean) {
        if (isPaused || isHiddenByAppOrKeyboard) return

        isCapturingCleanFrame.set(true)
        isScanning = true
        ServiceRuntimeState.update { it.copy(isScanning = true) }
        syncBubbleState()

        var bitmap: Bitmap? = null
        try {
            // Hide overlay & handle briefly, drain any pre-hide buffer, and wait ~2 vsyncs so
            // SurfaceFlinger delivers a 100% clean frame without stalling on static screens.
            val hadVisibleOverlay = isOverlayShowing
            setOverlayTemporarilyInvisible(true)
            bubbleController.setTemporarilyHidden(true)
            if (screenCaptureManager.isActive) {
                screenCaptureManager.drainPendingFrames()
            }
            delay(if (hadVisibleOverlay) 65L else 45L)

            bitmap = captureCleanBitmapForOcr()

            if (!isHiddenByAppOrKeyboard) {
                bubbleController.setTemporarilyHidden(false)
            }

            if (bitmap == null) {
                setOverlayTemporarilyInvisible(false)
                if (showFeedbackToast) {
                    bubbleController.showStatusToast("Could not capture screen frame")
                }
                return
            }

            val topIgnore = getStatusBarHeightPx() + (10 * resources.displayMetrics.density).roundToInt()
            val bottomIgnore = getNavigationBarHeightPx() + (6 * resources.displayMetrics.density).roundToInt()
            val cleanGrid = withContext(Dispatchers.Default) {
                FrameScrollTracker.sampleFromBitmap(bitmap, topIgnore, bottomIgnore)
            }

            val isDark = isSystemDarkMode()
            val (topChrome, bottomChrome) = computeChromeInsetsPx()
            val ocrNodes = withContext(Dispatchers.Default) {
                ocrRecognizer.recognizeScreenText(
                    bitmap = bitmap,
                    script = currentSettings.ocrScript,
                    fallbackDarkTheme = isDark,
                    statusBarCutoutTopPx = getStatusBarHeightPx(),
                    skipNavigationChrome = currentSettings.skipNavigationChrome,
                    topChromeInsetPx = topChrome,
                    bottomChromeInsetPx = bottomChrome
                )
            }

            if (!isLiveModeActive && !showFeedbackToast) return

            if (ocrNodes.isEmpty()) {
                clearOverlayVisualsOnly()
                lastTrackedGridRef.set(cleanGrid)
                cumulativeVisualScrollY = 0
                suppressVisualMotionUntilMs = SystemClock.uptimeMillis() + 240L
                if (showFeedbackToast) {
                    bubbleController.showStatusToast("Live OCR ON • Scroll to foreign content")
                }
                return
            }

            val appSurface = ColorSampler.sampleAppSurfaceColor(bitmap, isDark)
            val result = withContext(Dispatchers.Default) {
                app.translationEngine.translateScreenNodes(
                    nodes = ocrNodes,
                    targetLanguageCode = currentSettings.targetLanguageCode,
                    requireWifiForMissingModels = currentSettings.wifiOnlyModelDownloads,
                    isDarkThemeFallback = isDark,
                    appSurfaceColors = appSurface,
                    hintDominantSourceLang = currentDominantSourceLang,
                    onProgressMessage = { msg ->
                        serviceScope.launch(Dispatchers.Main.immediate) {
                            bubbleController.showStatusToast(msg, durationMs = 3000L)
                        }
                    }
                )
            }

            if (result.detectedSourceLanguage != null) {
                currentDominantSourceLang = result.detectedSourceLanguage
            }

            if (result.errorMessage != null) {
                clearOverlayVisualsOnly()
                bubbleController.showStatusToast(result.errorMessage, durationMs = 3500L)
                return
            }

            if (result.blocks.isEmpty()) {
                clearOverlayVisualsOnly()
                lastTrackedGridRef.set(cleanGrid)
                cumulativeVisualScrollY = 0
                suppressVisualMotionUntilMs = SystemClock.uptimeMillis() + 240L
                if (showFeedbackToast) {
                    val targetName = SupportedLanguages.displayNameFor(currentSettings.targetLanguageCode)
                    bubbleController.showStatusToast("Live OCR ON • Scroll for non-$targetName content")
                }
                return
            }

            // Commit baseline grid + suppress self-triggering while our overlay renders.
            lastTrackedGridRef.set(cleanGrid)
            cumulativeVisualScrollY = 0
            suppressVisualMotionUntilMs = SystemClock.uptimeMillis() + 280L
            renderBlocks(result.blocks)
            refreshActiveMaskRectsSnapshot()

            if (showFeedbackToast) {
                val tip = if (!AccessibilityBridge.isConnected.value) {
                    "Live OCR ON (${result.blocks.size}) • Enable Accessibility for 100% opaque"
                } else {
                    "Live Comics/OCR ON (${result.blocks.size} blocks)"
                }
                bubbleController.showStatusToast(tip, durationMs = 2800L)
            }
        } finally {
            if (bitmap != null && !bitmap.isRecycled) {
                bitmap.recycle()
            }
            if (!isHiddenByAppOrKeyboard) {
                bubbleController.setTemporarilyHidden(false)
            }
            isCapturingCleanFrame.set(false)
            isScanning = false
            ServiceRuntimeState.update {
                it.copy(
                    isScanning = false,
                    isOverlayActive = isOverlayShowing,
                    isLiveModeActive = isLiveModeActive,
                    isLiveOcrActive = isLiveOcrModeActive
                )
            }
            syncBubbleState()
            updateNotification()
        }
    }

    private suspend fun captureCleanBitmapForOcr(): Bitmap? {
        if (screenCaptureManager.isActive) {
            return screenCaptureManager.captureSingleFrame(
                timeoutMs = 600L,
                requireFreshFrame = false
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && AccessibilityBridge.isConnected.value) {
            // Android 11+ rate-limits AccessibilityService.takeScreenshot to ~1/sec.
            val sinceLast = SystemClock.uptimeMillis() - lastAccessibilityScreenshotMs
            if (sinceLast < 1_050L) {
                delay(1_050L - sinceLast)
            }
            lastAccessibilityScreenshotMs = SystemClock.uptimeMillis()
            return AccessibilityBridge.takeAccessibilityScreenshot()
        }
        return null
    }

    private fun triggerOcrSnapshotScan() {
        if (isPaused || isHiddenByAppOrKeyboard) return
        stopLiveOcrMotionTracking()
        cancelAllTranslationJobs()
        isLiveModeActive = false
        isLiveOcrModeActive = false
        liveOcrRescanJob = serviceScope.launch {
            runCleanOcrFramePass(showFeedbackToast = true)
        }
    }

    // -------------------------------------------------------------------------
    // Overlay Rendering & Mask Synchronization
    // -------------------------------------------------------------------------

    private fun renderBlocks(blocks: List<TranslatedBlock>) {
        lastRenderedBlocks = blocks
        val bilingual = currentSettings.bilingualMode

        // Prefer trusted TYPE_ACCESSIBILITY_OVERLAY for 100% opaque masks + native touch pass-through!
        val renderedViaTrusted = AccessibilityBridge.showTrustedOverlay(blocks, bilingual)
        if (renderedViaTrusted) {
            if (isFallbackOverlayAttached) {
                fallbackOverlayView?.clearBlocks()
                fallbackOverlayView?.visibility = View.GONE
            }
        } else {
            val view = ensureFallbackOverlayAttached() ?: return
            view.visibility = View.VISIBLE
            view.setTranslatedBlocks(blocks, bilingualMode = bilingual)
        }

        val wasShowing = isOverlayShowing
        isOverlayShowing = true
        refreshActiveMaskRectsSnapshot()

        ServiceRuntimeState.update {
            it.copy(
                isOverlayActive = true,
                isLiveModeActive = isLiveModeActive,
                isLiveOcrActive = isLiveOcrModeActive,
                lastTranslatedCount = blocks.size
            )
        }
        if (!wasShowing) {
            syncBubbleState()
            updateNotification()
        }
    }

    private fun setOverlayTemporarilyInvisible(invisible: Boolean) {
        if (AccessibilityBridge.isConnected.value) {
            AccessibilityBridge.setTrustedOverlayVisible(!invisible)
        }
        if (isFallbackOverlayAttached) {
            fallbackOverlayView?.visibility = if (invisible) View.INVISIBLE else View.VISIBLE
        }
    }

    private fun offsetActiveOverlay(dxPx: Int, dyPx: Int) {
        if (!isOverlayShowing) return
        if (AccessibilityBridge.isConnected.value) {
            AccessibilityBridge.offsetTrustedOverlay(dxPx, dyPx)
        }
        if (isFallbackOverlayAttached && fallbackOverlayView?.visibility == View.VISIBLE) {
            fallbackOverlayView?.offsetBlocksBy(dxPx, dyPx)
        }
    }

    private fun refreshActiveMaskRectsSnapshot() {
        val rects = ArrayList<MaskRect>()
        val overlayRects = if (AccessibilityBridge.isConnected.value) {
            AccessibilityBridge.getTrustedOverlayMaskRects()
        } else {
            fallbackOverlayView?.getCurrentMaskRects().orEmpty()
        }
        for (r in overlayRects) {
            rects.add(MaskRect(r.left, r.top, r.right, r.bottom))
        }
        bubbleController.getTriggerScreenRect()?.let { handle ->
            rects.add(MaskRect(handle.left, handle.top, handle.right, handle.bottom))
        }
        activeMaskRectsRef.set(rects)
    }

    private fun clearOverlayVisualsOnly() {
        lastRenderedBlocks = emptyList()
        AccessibilityBridge.clearTrustedOverlay()
        fallbackOverlayView?.clearBlocks()
        fallbackOverlayView?.visibility = View.GONE
        isOverlayShowing = false
        activeMaskRectsRef.set(
            bubbleController.getTriggerScreenRect()?.let {
                listOf(MaskRect(it.left, it.top, it.right, it.bottom))
            }.orEmpty()
        )
        ServiceRuntimeState.update {
            it.copy(isOverlayActive = false, lastTranslatedCount = 0)
        }
    }

    private fun stopLiveSessionInternal() {
        isLiveModeActive = false
        isLiveOcrModeActive = false
        stopLiveOcrMotionTracking()
        cancelAllTranslationJobs()
        clearOverlayVisualsOnly()
        ServiceRuntimeState.update {
            it.copy(
                isLiveModeActive = false,
                isLiveOcrActive = false,
                isOverlayActive = false,
                isScanning = false
            )
        }
        syncBubbleState()
        updateNotification()
    }

    private fun stopTranslationAndRestore() {
        screenSpeaker.stop()
        stopLiveSessionInternal()
    }

    private fun cancelAllTranslationJobs() {
        initialScanJob?.cancel()
        initialScanJob = null
        liveRelayoutJob?.cancel()
        liveRelayoutJob = null
        liveTranslateJob?.cancel()
        liveTranslateJob = null
        liveHeartbeatJob?.cancel()
        liveHeartbeatJob = null
        liveOcrSettleJob?.cancel()
        liveOcrSettleJob = null
        liveOcrRescanJob?.cancel()
        liveOcrRescanJob = null
    }

    private fun ensureFallbackOverlayAttached(): TranslationOverlayView? {
        fallbackOverlayView?.let { existing ->
            if (isFallbackOverlayAttached && existing.isAttachedToWindow) return existing
        }
        val view = TranslationOverlayView(this)
        val params = TranslationOverlayView.createFallbackApplicationOverlayLayoutParams(this)
        return try {
            windowManager.addView(view, params)
            fallbackOverlayView = view
            isFallbackOverlayAttached = true
            view
        } catch (_: Throwable) {
            null
        }
    }

    private fun detachFallbackOverlayView() {
        val view = fallbackOverlayView
        fallbackOverlayView = null
        if (isFallbackOverlayAttached && view != null && view.isAttachedToWindow) {
            runCatching { windowManager.removeViewImmediate(view) }
        }
        isFallbackOverlayAttached = false
        isOverlayShowing = false
    }

    private fun syncBubbleState() {
        if (!::bubbleController.isInitialized) return
        val state = when {
            isPaused -> BubbleVisualState.PAUSED
            isScanning -> BubbleVisualState.SCANNING
            isLiveModeActive || isOverlayShowing -> BubbleVisualState.TRANSLATED
            else -> BubbleVisualState.IDLE
        }
        bubbleController.updateVisualState(state)
    }

    private fun colorCacheKey(pkg: String, text: String): String =
        "$pkg|${TranslationCache.normalize(text)}"

    private fun computeChromeInsetsPx(): Pair<Int, Int> {
        val density = resources.displayMetrics.density
        // Cover status bar + standard top app bar / Facebook Data Mode bar (~84dp below status bar)
        val top = getStatusBarHeightPx() + (76f * density).roundToInt()
        val bottom = getNavigationBarHeightPx() + (52f * density).roundToInt()
        return top to bottom
    }

    private fun resolveAppLabel(pkg: String): String {
        return runCatching {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(pkg.substringAfterLast('.'))
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_description)
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun startForegroundWithType(includeMediaProjection: Boolean) {
        val notification = buildNotification()
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (includeMediaProjection) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && includeMediaProjection) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            0
        }

        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            serviceType
        )
    }

    private fun updateNotification() {
        runCatching {
            notificationManager.notify(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun buildNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleTranslateIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, FloatingTranslatorService::class.java).apply {
                action = ACTION_TOGGLE_TRANSLATE
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val togglePauseIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, FloatingTranslatorService::class.java).apply {
                action = ACTION_TOGGLE_PAUSE
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            3,
            Intent(this, FloatingTranslatorService::class.java).apply {
                action = ACTION_STOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val targetName = SupportedLanguages.displayNameFor(currentSettings.targetLanguageCode)
        val title = when {
            isPaused -> getString(R.string.notification_title_paused)
            isLiveOcrModeActive -> "ScreenLingua Live OCR • $targetName"
            isLiveModeActive -> "ScreenLingua Live • $targetName"
            else -> getString(R.string.notification_title_active)
        }
        val content = if (isLiveModeActive || isOverlayShowing) {
            getString(
                R.string.notification_text_translated,
                ServiceRuntimeState.status.value.lastTranslatedCount
            )
        } else {
            getString(R.string.notification_text_target, targetName)
        }

        val primaryActionLabel = if (isLiveModeActive || isOverlayShowing) {
            getString(R.string.action_restore)
        } else {
            getString(R.string.action_translate)
        }
        val pauseActionLabel = if (isPaused) {
            getString(R.string.action_resume)
        } else {
            getString(R.string.action_pause)
        }

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_translate)
            .setContentTitle(title)
            .setContentText(content)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, primaryActionLabel, toggleTranslateIntent)
            .addAction(0, pauseActionLabel, togglePauseIntent)
            .addAction(0, getString(R.string.action_stop), stopIntent)
            .build()
    }

    private fun getScreenBounds(): Rect {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Rect(windowManager.maximumWindowMetrics.bounds)
        } else {
            @Suppress("DEPRECATION")
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        }
    }

    private fun getStatusBarHeightPx(): Int {
        val resourceId = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resourceId > 0) resources.getDimensionPixelSize(resourceId) else 0
    }

    private fun getNavigationBarHeightPx(): Int {
        val resourceId = resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (resourceId > 0) resources.getDimensionPixelSize(resourceId) else 0
    }

    private fun isSystemDarkMode(): Boolean {
        return (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    }

    companion object {
        private const val NOTIFICATION_CHANNEL_ID = "screenlingua_floating_service"
        private const val NOTIFICATION_ID = 4107

        private const val LIVE_RELAYOUT_MIN_INTERVAL_MS = 55L
        private const val LIVE_HEARTBEAT_MS = 280L
        private const val LIVE_OCR_MOTION_INTERVAL_MS = 55L
        private const val LIVE_OCR_SETTLE_DELAY_MS = 260L
        private const val ACCESSIBILITY_OCR_SETTLE_DELAY_MS = 380L

        const val ACTION_START = "com.screenlingua.app.action.START"
        const val ACTION_START_AND_TRANSLATE = "com.screenlingua.app.action.START_AND_TRANSLATE"
        const val ACTION_STOP = "com.screenlingua.app.action.STOP"
        const val ACTION_TOGGLE_TRANSLATE = "com.screenlingua.app.action.TOGGLE_TRANSLATE"
        const val ACTION_TOGGLE_PAUSE = "com.screenlingua.app.action.TOGGLE_PAUSE"
        const val ACTION_SET_MEDIA_PROJECTION = "com.screenlingua.app.action.SET_MEDIA_PROJECTION"
        const val ACTION_MEDIA_PROJECTION_DENIED = "com.screenlingua.app.action.MEDIA_PROJECTION_DENIED"
        const val ACTION_REQUEST_OCR_CAPTURE = "com.screenlingua.app.action.REQUEST_OCR_CAPTURE"

        private const val EXTRA_RESULT_CODE = "extra_result_code"
        private const val EXTRA_PROJECTION_DATA = "extra_projection_data"
        private const val EXTRA_SCAN_IMMEDIATELY = "extra_scan_immediately"

        fun createStartIntent(context: Context): Intent =
            Intent(context, FloatingTranslatorService::class.java).apply {
                action = ACTION_START
            }

        fun createStartAndTranslateIntent(context: Context): Intent =
            Intent(context, FloatingTranslatorService::class.java).apply {
                action = ACTION_START_AND_TRANSLATE
            }

        fun createStopIntent(context: Context): Intent =
            Intent(context, FloatingTranslatorService::class.java).apply {
                action = ACTION_STOP
            }

        fun createMediaProjectionIntent(
            context: Context,
            resultCode: Int,
            projectionData: Intent,
            scanImmediately: Boolean
        ): Intent = Intent(context, FloatingTranslatorService::class.java).apply {
            action = ACTION_SET_MEDIA_PROJECTION
            putExtra(EXTRA_RESULT_CODE, resultCode)
            putExtra(EXTRA_PROJECTION_DATA, projectionData)
            putExtra(EXTRA_SCAN_IMMEDIATELY, scanImmediately)
        }
    }
}
