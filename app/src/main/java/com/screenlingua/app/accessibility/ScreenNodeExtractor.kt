package com.screenlingua.app.accessibility

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.screenlingua.app.capture.ColorSampler
import com.screenlingua.app.data.model.CaptureSource
import com.screenlingua.app.data.model.ScreenTextNode
import com.screenlingua.app.translation.TextFilter
import kotlin.math.max
import kotlin.math.min

/**
 * Pure bounding-box geometry utilities for deduplicating overlapping text regions.
 */
object BoxDeduplicator {

    data class BoxItem<T>(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val text: String,
        val payload: T
    ) {
        val area: Long
            get() = max(0, right - left).toLong() * max(0, bottom - top).toLong()
    }

    fun <T> deduplicate(items: List<BoxItem<T>>): List<T> {
        if (items.size <= 1) return items.map { it.payload }
        val kept = ArrayList<BoxItem<T>>(items.size)
        val sorted = items.sortedBy { it.area }

        for (candidate in sorted) {
            val isDuplicate = kept.any { existing ->
                val overlap = intersectionArea(existing, candidate)
                if (overlap <= 0L) {
                    false
                } else {
                    val minArea = min(existing.area, candidate.area).coerceAtLeast(1L)
                    val overlapRatio = overlap.toDouble() / minArea.toDouble()
                    overlapRatio >= 0.70
                }
            }
            if (!isDuplicate) {
                kept.add(candidate)
            }
        }
        return kept
            .sortedWith(compareBy<BoxItem<T>> { it.top / 24 }.thenBy { it.left })
            .map { it.payload }
    }

    private fun <T> intersectionArea(a: BoxItem<T>, b: BoxItem<T>): Long {
        val left = max(a.left, b.left)
        val top = max(a.top, b.top)
        val right = min(a.right, b.right)
        val bottom = min(a.bottom, b.bottom)
        if (right <= left || bottom <= top) return 0L
        return (right - left).toLong() * (bottom - top).toLong()
    }
}

/**
 * Traverses visible Android Accessibility trees and extracts leaf text nodes with exact
 * screen coordinates via [AccessibilityNodeInfo.getBoundsInScreen], skipping logos/icons
 * and optional app-bar chrome while recycling every [AccessibilityNodeInfo] on API < 33.
 */
object ScreenNodeExtractor {

    private const val MAX_TRAVERSAL_DEPTH = 48
    private const val MAX_NODES_PER_SCAN = 220

    fun extractFromWindows(
        windows: List<AccessibilityWindowInfo>?,
        fallbackRoot: AccessibilityNodeInfo?,
        ownPackageName: String,
        screenBounds: Rect,
        screenshotForColors: Bitmap?,
        fallbackDarkTheme: Boolean,
        skipNavigationChrome: Boolean = true,
        topChromeInsetPx: Int = 0,
        bottomChromeInsetPx: Int = 0
    ): List<ScreenTextNode> {
        val collected = ArrayList<ScreenTextNode>(64)

        val appWindows = windows
            ?.filter { window -> window.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            ?.sortedWith(
                compareByDescending<AccessibilityWindowInfo> { it.isActive }
                    .thenByDescending { it.layer }
            )
            .orEmpty()

        if (appWindows.isNotEmpty()) {
            for (window in appWindows) {
                val root = runCatching { window.root }.getOrNull() ?: continue
                try {
                    val pkg = root.packageName?.toString()
                    if (pkg == ownPackageName) continue
                    traverseNode(
                        node = root,
                        depth = 0,
                        ownPackageName = ownPackageName,
                        screenBounds = screenBounds,
                        screenshotForColors = screenshotForColors,
                        fallbackDarkTheme = fallbackDarkTheme,
                        skipNavigationChrome = skipNavigationChrome,
                        topChromeInsetPx = topChromeInsetPx,
                        bottomChromeInsetPx = bottomChromeInsetPx,
                        output = collected
                    )
                    if (collected.isNotEmpty() && window.isActive) {
                        break
                    }
                } finally {
                    safeRecycle(root)
                }
            }
        }

        if (collected.isEmpty() && fallbackRoot != null) {
            try {
                if (fallbackRoot.packageName?.toString() != ownPackageName) {
                    traverseNode(
                        node = fallbackRoot,
                        depth = 0,
                        ownPackageName = ownPackageName,
                        screenBounds = screenBounds,
                        screenshotForColors = screenshotForColors,
                        fallbackDarkTheme = fallbackDarkTheme,
                        skipNavigationChrome = skipNavigationChrome,
                        topChromeInsetPx = topChromeInsetPx,
                        bottomChromeInsetPx = bottomChromeInsetPx,
                        output = collected
                    )
                }
            } finally {
                safeRecycle(fallbackRoot)
            }
        } else if (fallbackRoot != null) {
            safeRecycle(fallbackRoot)
        }

        val boxItems = collected.map { node ->
            BoxDeduplicator.BoxItem(
                left = node.bounds.left,
                top = node.bounds.top,
                right = node.bounds.right,
                bottom = node.bounds.bottom,
                text = node.originalText,
                payload = node
            )
        }
        return BoxDeduplicator.deduplicate(boxItems)
    }

    private fun traverseNode(
        node: AccessibilityNodeInfo,
        depth: Int,
        ownPackageName: String,
        screenBounds: Rect,
        screenshotForColors: Bitmap?,
        fallbackDarkTheme: Boolean,
        skipNavigationChrome: Boolean,
        topChromeInsetPx: Int,
        bottomChromeInsetPx: Int,
        output: MutableList<ScreenTextNode>
    ): Boolean {
        if (depth > MAX_TRAVERSAL_DEPTH || output.size >= MAX_NODES_PER_SCAN) return false
        if (!node.isVisibleToUser) return false
        if (node.isPassword) return false
        if (node.packageName?.toString() == ownPackageName) return false

        val childCount = node.childCount
        var childEmittedText = false

        for (i in 0 until childCount) {
            if (output.size >= MAX_NODES_PER_SCAN) break
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            try {
                if (traverseNode(
                        node = child,
                        depth = depth + 1,
                        ownPackageName = ownPackageName,
                        screenBounds = screenBounds,
                        screenshotForColors = screenshotForColors,
                        fallbackDarkTheme = fallbackDarkTheme,
                        skipNavigationChrome = skipNavigationChrome,
                        topChromeInsetPx = topChromeInsetPx,
                        bottomChromeInsetPx = bottomChromeInsetPx,
                        output = output
                    )
                ) {
                    childEmittedText = true
                }
            } finally {
                safeRecycle(child)
            }
        }

        if (childEmittedText) return true

        val rawText = extractDisplayText(node) ?: return false
        if (!TextFilter.isTranslatableText(rawText)) return false

        val rawBounds = Rect()
        node.getBoundsInScreen(rawBounds)

        val visibleBounds = Rect(rawBounds)
        if (!visibleBounds.intersect(screenBounds)) return false
        if (visibleBounds.width() < 18 || visibleBounds.height() < 16) return false

        // Skip top app bar / bottom navigation bar short chrome when enabled so logos and tabs stay crisp.
        if (skipNavigationChrome && rawText.length <= 26) {
            val centerY = visibleBounds.centerY()
            val inTopChrome = topChromeInsetPx > 0 && centerY < topChromeInsetPx
            val inBottomChrome = bottomChromeInsetPx > 0 && centerY > (screenBounds.bottom - bottomChromeInsetPx)
            if (inTopChrome || inBottomChrome) {
                return false
            }
        }

        // Skip oversized container views carrying a short label.
        val screenArea = screenBounds.width().toLong() * screenBounds.height().toLong()
        val nodeArea = visibleBounds.width().toLong() * visibleBounds.height().toLong()
        if (screenArea > 0 && nodeArea > (screenArea * 65) / 100 && rawText.length < 40) {
            return false
        }

        val sampled = if (screenshotForColors != null) {
            ColorSampler.sampleColorsForBounds(
                bitmap = screenshotForColors,
                bounds = visibleBounds,
                fallbackDarkTheme = fallbackDarkTheme
            )
        } else {
            null
        }

        output.add(
            ScreenTextNode(
                originalText = rawText,
                bounds = visibleBounds,
                source = CaptureSource.ACCESSIBILITY,
                sampledBackgroundColor = sampled?.takeIf { !it.isFallback }?.backgroundColor,
                sampledTextColor = sampled?.takeIf { !it.isFallback }?.textColor
            )
        )
        return true
    }

    private fun extractDisplayText(node: AccessibilityNodeInfo): String? {
        val className = node.className?.toString().orEmpty()

        // Never overwrite images, logos, icons, checkboxes, or editable input fields while typing.
        if (className.contains("ImageView", ignoreCase = true) ||
            className.contains("ImageButton", ignoreCase = true) ||
            className.contains("EditText", ignoreCase = true) ||
            className.contains("ProgressBar", ignoreCase = true) ||
            className.contains("SeekBar", ignoreCase = true) ||
            node.isEditable
        ) {
            return null
        }

        val text = node.text?.toString()?.trim()
        if (!text.isNullOrEmpty()) return text

        // Fall back to contentDescription when no child emitted text (common on Facebook Litho,
        // Facebook Lite, and React Native feed cards), while rejecting icon buttons and single-word tooltips.
        if (!className.contains("Button", ignoreCase = true) &&
            !className.contains("Switch", ignoreCase = true) &&
            !className.contains("CheckBox", ignoreCase = true)
        ) {
            val desc = node.contentDescription?.toString()?.trim()
            if (!desc.isNullOrEmpty() && desc.length in 6..1500 && isSentenceLikeDescription(desc)) {
                return desc
            }
        }
        return null
    }

    /**
     * Distinguishes real readable content in `contentDescription` (multi-word sentences or
     * non-Latin phrases) from single-word UI/brand tooltips like "Facebook", "Menu", or "Like".
     */
    internal fun isSentenceLikeDescription(desc: String): Boolean {
        if (desc.contains(' ') && desc.split(' ').count { it.isNotBlank() } >= 2) {
            return true
        }
        // CJK / Arabic / Urdu / Devanagari / Thai / Korean scripts don't always use ASCII spaces.
        val nonAsciiLetters = desc.count { ch -> ch.code > 0x024F && Character.isLetter(ch) }
        return nonAsciiLetters >= 4
    }

    fun safeRecycle(node: AccessibilityNodeInfo?) {
        if (node == null) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            @Suppress("DEPRECATION")
            runCatching { node.recycle() }
        }
    }
}
