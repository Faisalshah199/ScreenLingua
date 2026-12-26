package com.screenlingua.app.accessibility

import android.graphics.Bitmap
import android.graphics.Rect
import com.screenlingua.app.data.model.ScreenTextNode
import com.screenlingua.app.data.model.TranslatedBlock
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference

sealed interface LiveScreenEvent {
    data class Scrolled(val deltaX: Int, val deltaY: Int) : LiveScreenEvent
    data object ContentChanged : LiveScreenEvent
    data object Settled : LiveScreenEvent
    data class AppSwitched(val packageName: String) : LiveScreenEvent
}

/**
 * In-process bridge linking [ScreenLinguaAccessibilityService] to [FloatingTranslatorService]
 * and the Settings UI without leaking Activity or Service contexts.
 *
 * Also routes overlay rendering through the AccessibilityService's trusted
 * `TYPE_ACCESSIBILITY_OVERLAY` window for 100% opaque masks with native touch pass-through.
 */
object AccessibilityBridge {

    private var serviceRef: WeakReference<ScreenLinguaAccessibilityService>? = null

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _foregroundPackage = MutableStateFlow<String?>(null)
    val foregroundPackage: StateFlow<String?> = _foregroundPackage.asStateFlow()

    private val _isImeVisible = MutableStateFlow(false)
    val isImeVisible: StateFlow<Boolean> = _isImeVisible.asStateFlow()

    private val _liveEvents = MutableSharedFlow<LiveScreenEvent>(extraBufferCapacity = 32)
    val liveEvents: SharedFlow<LiveScreenEvent> = _liveEvents.asSharedFlow()

    private val _isTrustedOverlayActive = MutableStateFlow(false)
    val isTrustedOverlayActive: StateFlow<Boolean> = _isTrustedOverlayActive.asStateFlow()

    internal fun attach(service: ScreenLinguaAccessibilityService) {
        serviceRef = WeakReference(service)
        _isConnected.value = true
    }

    internal fun detach(service: ScreenLinguaAccessibilityService) {
        if (serviceRef?.get() === service) {
            serviceRef = null
            _isConnected.value = false
            _isImeVisible.value = false
            _isTrustedOverlayActive.value = false
        }
    }

    internal fun updateTrustedOverlayActive(active: Boolean) {
        _isTrustedOverlayActive.value = active
    }

    internal fun updateForegroundPackage(packageName: String?) {
        val previous = _foregroundPackage.value
        if (packageName != null && packageName != previous) {
            _foregroundPackage.value = packageName
            _liveEvents.tryEmit(LiveScreenEvent.AppSwitched(packageName))
        }
    }

    internal fun updateImeVisible(visible: Boolean) {
        if (_isImeVisible.value != visible) {
            _isImeVisible.value = visible
        }
    }

    internal fun emitLiveEvent(event: LiveScreenEvent) {
        _liveEvents.tryEmit(event)
    }

    fun captureVisibleTextNodes(
        ownPackageName: String,
        screenBounds: Rect,
        screenshotForColors: Bitmap?,
        fallbackDarkTheme: Boolean,
        skipNavigationChrome: Boolean,
        topChromeInsetPx: Int,
        bottomChromeInsetPx: Int
    ): List<ScreenTextNode> {
        val service = serviceRef?.get() ?: return emptyList()
        return service.extractVisibleTextNodes(
            ownPackageName = ownPackageName,
            screenBounds = screenBounds,
            screenshotForColors = screenshotForColors,
            fallbackDarkTheme = fallbackDarkTheme,
            skipNavigationChrome = skipNavigationChrome,
            topChromeInsetPx = topChromeInsetPx,
            bottomChromeInsetPx = bottomChromeInsetPx
        )
    }

    suspend fun takeAccessibilityScreenshot(): Bitmap? {
        val service = serviceRef?.get() ?: return null
        return service.captureScreenshotBitmap()
    }

    fun showTrustedOverlay(blocks: List<TranslatedBlock>, bilingualMode: Boolean): Boolean {
        val service = serviceRef?.get() ?: return false
        return service.showTrustedOverlay(blocks, bilingualMode)
    }

    fun setTrustedOverlayVisible(visible: Boolean) {
        serviceRef?.get()?.setTrustedOverlayVisible(visible)
    }

    fun getTrustedOverlayMaskRects(): List<Rect> {
        return serviceRef?.get()?.getTrustedOverlayMaskRects().orEmpty()
    }

    fun offsetTrustedOverlay(dxPx: Int, dyPx: Int) {
        serviceRef?.get()?.offsetTrustedOverlay(dxPx, dyPx)
    }

    fun clearTrustedOverlay() {
        serviceRef?.get()?.clearTrustedOverlay()
    }
}
