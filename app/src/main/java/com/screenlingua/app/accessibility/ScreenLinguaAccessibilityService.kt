package com.screenlingua.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.view.Display
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import com.screenlingua.app.data.model.ScreenTextNode
import com.screenlingua.app.data.model.TranslatedBlock
import com.screenlingua.app.overlay.TranslationOverlayView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Primary screen-reading & trusted-overlay AccessibilityService for ScreenLingua.
 *
 * Key responsibilities:
 * - Hosts [TranslationOverlayView] inside a trusted `TYPE_ACCESSIBILITY_OVERLAY` window,
 *   providing **100% opaque masks** with **full native touch & scroll pass-through** on Android 12–16.
 * - Streams real-time `TYPE_VIEW_SCROLLED` (including pixel scroll deltas on API 28+) and
 *   `TYPE_WINDOW_CONTENT_CHANGED` events so live doom-scroll translation stays locked to the feed.
 * - Tracks foreground package switches (for App Exclusions and Always-Translate-This-App)
 *   and system-wide soft keyboard (IME) visibility.
 */
class ScreenLinguaAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var settleDebounceJob: Job? = null

    private var accessibilityWindowManager: WindowManager? = null
    private var trustedOverlayView: TranslationOverlayView? = null
    private var isTrustedOverlayAttached: Boolean = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        accessibilityWindowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        AccessibilityBridge.attach(this)
        updateWindowStates()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val pkg = event.packageName?.toString()
                if (!pkg.isNullOrBlank() && !isIgnoredSystemPackage(pkg)) {
                    AccessibilityBridge.updateForegroundPackage(pkg)
                }
                updateImeVisibility()
                AccessibilityBridge.emitLiveEvent(LiveScreenEvent.ContentChanged)
                scheduleSettledEvent()
            }

            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                updateWindowStates()
            }

            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                val pkg = event.packageName?.toString()
                if (pkg != packageName) {
                    val dx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) event.scrollDeltaX else 0
                    val dy = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) event.scrollDeltaY else 0
                    val safeDx = if (dx == Int.MIN_VALUE) 0 else dx
                    val safeDy = if (dy == Int.MIN_VALUE) 0 else dy
                    if (safeDx != 0 || safeDy != 0) {
                        offsetTrustedOverlay(-safeDx, -safeDy)
                    }
                    AccessibilityBridge.emitLiveEvent(LiveScreenEvent.Scrolled(safeDx, safeDy))
                    scheduleSettledEvent()
                }
            }

            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                val pkg = event.packageName?.toString()
                if (pkg != null && pkg != packageName && !isIgnoredSystemPackage(pkg)) {
                    AccessibilityBridge.emitLiveEvent(LiveScreenEvent.ContentChanged)
                    scheduleSettledEvent()
                }
            }
        }
    }

    override fun onInterrupt() {
        settleDebounceJob?.cancel()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    private fun cleanup() {
        settleDebounceJob?.cancel()
        settleDebounceJob = null
        detachTrustedOverlay()
        AccessibilityBridge.detach(this)
        serviceScope.cancel()
    }

    private fun scheduleSettledEvent() {
        settleDebounceJob?.cancel()
        settleDebounceJob = serviceScope.launch {
            delay(SETTLE_DELAY_MS)
            AccessibilityBridge.emitLiveEvent(LiveScreenEvent.Settled)
        }
    }

    fun showTrustedOverlay(blocks: List<TranslatedBlock>, bilingualMode: Boolean): Boolean {
        val view = ensureTrustedOverlayAttached() ?: return false
        view.visibility = View.VISIBLE
        view.setTranslatedBlocks(blocks, bilingualMode = bilingualMode)
        return true
    }

    fun setTrustedOverlayVisible(visible: Boolean) {
        if (isTrustedOverlayAttached) {
            trustedOverlayView?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
        }
    }

    fun getTrustedOverlayMaskRects(): List<Rect> {
        val view = trustedOverlayView ?: return emptyList()
        if (!isTrustedOverlayAttached || view.visibility != View.VISIBLE) return emptyList()
        return view.getCurrentMaskRects()
    }

    fun offsetTrustedOverlay(dxPx: Int, dyPx: Int) {
        if (isTrustedOverlayAttached && trustedOverlayView?.visibility == View.VISIBLE) {
            trustedOverlayView?.offsetBlocksBy(dxPx, dyPx)
        }
    }

    fun clearTrustedOverlay() {
        trustedOverlayView?.clearBlocks()
        trustedOverlayView?.visibility = View.GONE
    }

    private fun ensureTrustedOverlayAttached(): TranslationOverlayView? {
        trustedOverlayView?.let { existing ->
            if (isTrustedOverlayAttached && existing.isAttachedToWindow) return existing
        }
        val wm = accessibilityWindowManager ?: return null
        val view = TranslationOverlayView(this)
        val primaryParams = TranslationOverlayView.createAccessibilityOverlayLayoutParams(
            allowNoLimits = true
        )
        return try {
            wm.addView(view, primaryParams)
            trustedOverlayView = view
            isTrustedOverlayAttached = true
            AccessibilityBridge.updateTrustedOverlayActive(true)
            view
        } catch (_: Throwable) {
            // Some strict OEM ROMs reject FLAG_LAYOUT_NO_LIMITS on TYPE_ACCESSIBILITY_OVERLAY.
            val fallbackParams = TranslationOverlayView.createAccessibilityOverlayLayoutParams(
                allowNoLimits = false
            )
            try {
                wm.addView(view, fallbackParams)
                trustedOverlayView = view
                isTrustedOverlayAttached = true
                AccessibilityBridge.updateTrustedOverlayActive(true)
                view
            } catch (_: Throwable) {
                AccessibilityBridge.updateTrustedOverlayActive(false)
                null
            }
        }
    }

    private fun detachTrustedOverlay() {
        val view = trustedOverlayView
        trustedOverlayView = null
        if (isTrustedOverlayAttached && view != null && view.isAttachedToWindow) {
            runCatching { accessibilityWindowManager?.removeViewImmediate(view) }
        }
        isTrustedOverlayAttached = false
        AccessibilityBridge.updateTrustedOverlayActive(false)
    }

    private fun updateWindowStates() {
        updateImeVisibility()
        val activeAppPackage = findTopApplicationPackage()
        if (!activeAppPackage.isNullOrBlank() && !isIgnoredSystemPackage(activeAppPackage)) {
            AccessibilityBridge.updateForegroundPackage(activeAppPackage)
        }
    }

    private fun updateImeVisibility() {
        val allWindows = runCatching { windows }.getOrNull().orEmpty()
        val imeOpen = allWindows.any { window ->
            if (window.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                false
            } else {
                val bounds = Rect()
                window.getBoundsInScreen(bounds)
                bounds.width() > 0 && bounds.height() > 80
            }
        }
        AccessibilityBridge.updateImeVisible(imeOpen)
    }

    private fun findTopApplicationPackage(): String? {
        val allWindows = runCatching { windows }.getOrNull().orEmpty()
        val appWindow = allWindows
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .sortedWith(
                compareByDescending<AccessibilityWindowInfo> { it.isActive }
                    .thenByDescending { it.layer }
            )
            .firstOrNull()

        if (appWindow != null) {
            val root = runCatching { appWindow.root }.getOrNull()
            if (root != null) {
                return try {
                    root.packageName?.toString()
                } finally {
                    ScreenNodeExtractor.safeRecycle(root)
                }
            }
        }

        val fallback = runCatching { rootInActiveWindow }.getOrNull() ?: return null
        return try {
            fallback.packageName?.toString()
        } finally {
            ScreenNodeExtractor.safeRecycle(fallback)
        }
    }

    fun extractVisibleTextNodes(
        ownPackageName: String,
        screenBounds: Rect,
        screenshotForColors: Bitmap?,
        fallbackDarkTheme: Boolean,
        skipNavigationChrome: Boolean,
        topChromeInsetPx: Int,
        bottomChromeInsetPx: Int
    ): List<ScreenTextNode> {
        val currentWindows = runCatching { windows }.getOrNull()
        val fallbackRoot = runCatching { rootInActiveWindow }.getOrNull()
        return ScreenNodeExtractor.extractFromWindows(
            windows = currentWindows,
            fallbackRoot = fallbackRoot,
            ownPackageName = ownPackageName,
            screenBounds = screenBounds,
            screenshotForColors = screenshotForColors,
            fallbackDarkTheme = fallbackDarkTheme,
            skipNavigationChrome = skipNavigationChrome,
            topChromeInsetPx = topChromeInsetPx,
            bottomChromeInsetPx = bottomChromeInsetPx
        )
    }

    suspend fun captureScreenshotBitmap(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null

        return withTimeoutOrNull(1_200L) {
            suspendCancellableCoroutine { continuation ->
                try {
                    takeScreenshot(
                        Display.DEFAULT_DISPLAY,
                        mainExecutor,
                        object : TakeScreenshotCallback {
                            override fun onSuccess(screenshot: ScreenshotResult) {
                                val buffer = screenshot.hardwareBuffer
                                val softwareCopy = try {
                                    val hwBitmap = Bitmap.wrapHardwareBuffer(
                                        buffer,
                                        screenshot.colorSpace
                                    )
                                    try {
                                        hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                                    } finally {
                                        hwBitmap?.recycle()
                                    }
                                } catch (_: Throwable) {
                                    null
                                } finally {
                                    runCatching { buffer.close() }
                                }
                                if (continuation.isActive) {
                                    continuation.resume(softwareCopy)
                                } else {
                                    softwareCopy?.recycle()
                                }
                            }

                            override fun onFailure(errorCode: Int) {
                                if (continuation.isActive) {
                                    continuation.resume(null)
                                }
                            }
                        }
                    )
                } catch (_: Throwable) {
                    if (continuation.isActive) {
                        continuation.resume(null)
                    }
                }
            }
        }
    }

    private fun isIgnoredSystemPackage(pkg: String): Boolean {
        return pkg == packageName ||
            pkg == "com.android.systemui" ||
            pkg == "android" ||
            pkg.contains("inputmethod", ignoreCase = true) ||
            pkg.contains("keyboard", ignoreCase = true)
    }

    companion object {
        private const val SETTLE_DELAY_MS = 180L
    }
}
