package com.screenlingua.app.capture

import android.graphics.Bitmap
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure JVM rectangle representation so scroll-tracking math can be unit-tested without Android mocks.
 */
data class MaskRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
)

/**
 * Compact 2D grayscale luminance fingerprint of the visible content area (ignoring status/nav bars).
 * Sized at 20x80 = 1,600 ints (~6 KB) for sub-millisecond vertical scroll correlation.
 */
class FrameGrid(
    val cols: Int,
    val rows: Int,
    val luma: IntArray,
    val contentTopPx: Int,
    val contentHeightPx: Int,
    val screenWidthPx: Int
)

sealed interface FrameMotionResult {
    /** Underlying content has not meaningfully changed since the previous frame. */
    data object Static : FrameMotionResult

    /** Confident vertical scroll detected; [deltaYPx] is the shift to apply to rendered blocks. */
    data class Scrolled(val deltaYPx: Int, val matchError: Float) : FrameMotionResult

    /** Fast fling, page navigation, or non-scroll visual change — stale overlays should clear immediately. */
    data class SceneChanged(val diffScore: Float) : FrameMotionResult
}

/**
 * Zero-Bitmap-allocation visual scroll & scene-change detector for Live OCR / Comic mode.
 *
 * Samples a tiny 20x80 luminance grid directly from [android.media.Image] RGBA buffers in < 0.4ms,
 * masks out ScreenLingua's own translation boxes so the overlay never confuses tracking, and
 * computes either an exact vertical scroll pixel delta or an immediate scene-change signal.
 */
object FrameScrollTracker {

    const val DEFAULT_COLS = 20
    const val DEFAULT_ROWS = 80

    private const val STATIC_MAD_THRESHOLD = 4.2f
    private const val SCROLL_MAX_MATCH_MAD = 15.0f
    private const val SCROLL_IMPROVEMENT_RATIO = 0.65f
    private const val MIN_UNMASKED_SAMPLES = 70
    private const val MIN_CORRELATION_OVERLAP = 90
    private const val MAX_SEARCH_SHIFT_ROWS = 32

    fun sampleFromRgbaBuffer(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        pixelStride: Int,
        rowStride: Int,
        topIgnorePx: Int,
        bottomIgnorePx: Int,
        cols: Int = DEFAULT_COLS,
        rows: Int = DEFAULT_ROWS
    ): FrameGrid? {
        if (width <= 16 || height <= 64 || pixelStride < 3) return null
        val contentTop = topIgnorePx.coerceIn(0, height - 32)
        val contentBottom = (height - bottomIgnorePx).coerceIn(contentTop + 32, height)
        val contentH = contentBottom - contentTop

        val luma = IntArray(cols * rows)
        val limit = buffer.limit()
        val xMargin = (width * 0.04f).toInt()
        val usableW = (width - xMargin * 2).coerceAtLeast(cols)

        for (r in 0 until rows) {
            val py = contentTop + ((r + 0.5f) * contentH / rows).toInt().coerceIn(0, contentH - 1)
            val rowOffset = py * rowStride
            for (c in 0 until cols) {
                val px = xMargin + ((c + 0.5f) * usableW / cols).toInt().coerceIn(0, usableW - 1)
                val idx = rowOffset + px * pixelStride
                if (idx + 2 < limit) {
                    val red = buffer.get(idx).toInt() and 0xFF
                    val green = buffer.get(idx + 1).toInt() and 0xFF
                    val blue = buffer.get(idx + 2).toInt() and 0xFF
                    // Fast integer approximation of Rec.601 luma
                    luma[r * cols + c] = (red * 77 + green * 150 + blue * 29) ushr 8
                }
            }
        }

        return FrameGrid(
            cols = cols,
            rows = rows,
            luma = luma,
            contentTopPx = contentTop,
            contentHeightPx = contentH,
            screenWidthPx = width
        )
    }

    fun sampleFromBitmap(
        bitmap: Bitmap,
        topIgnorePx: Int,
        bottomIgnorePx: Int,
        cols: Int = DEFAULT_COLS,
        rows: Int = DEFAULT_ROWS
    ): FrameGrid? {
        if (bitmap.isRecycled || bitmap.width <= 16 || bitmap.height <= 64) return null
        val width = bitmap.width
        val height = bitmap.height
        val contentTop = topIgnorePx.coerceIn(0, height - 32)
        val contentBottom = (height - bottomIgnorePx).coerceIn(contentTop + 32, height)
        val contentH = contentBottom - contentTop

        val luma = IntArray(cols * rows)
        val xMargin = (width * 0.04f).toInt()
        val usableW = (width - xMargin * 2).coerceAtLeast(cols)

        for (r in 0 until rows) {
            val py = (contentTop + ((r + 0.5f) * contentH / rows).toInt()).coerceIn(0, height - 1)
            for (c in 0 until cols) {
                val px = (xMargin + ((c + 0.5f) * usableW / cols).toInt()).coerceIn(0, width - 1)
                val pixel = bitmap.getPixel(px, py)
                val red = (pixel ushr 16) and 0xFF
                val green = (pixel ushr 8) and 0xFF
                val blue = pixel and 0xFF
                luma[r * cols + c] = (red * 77 + green * 150 + blue * 29) ushr 8
            }
        }

        return FrameGrid(
            cols = cols,
            rows = rows,
            luma = luma,
            contentTopPx = contentTop,
            contentHeightPx = contentH,
            screenWidthPx = width
        )
    }

    /**
     * Compares [previous] and [current] frames while ignoring grid cells covered by [maskedRects]
     * (our own translation overlay + side handle) so only the underlying app's motion is tracked.
     */
    fun detectMotion(
        previous: FrameGrid,
        current: FrameGrid,
        maskedRects: List<MaskRect>
    ): FrameMotionResult {
        if (previous.cols != current.cols || previous.rows != current.rows) {
            return FrameMotionResult.SceneChanged(255f)
        }
        val cols = previous.cols
        val rows = previous.rows
        val masked = buildCellMask(current, maskedRects)

        // 1. Check whether unmasked pixels stayed still (dy = 0).
        var zeroDiffSum = 0L
        var zeroCount = 0
        for (r in 2 until rows - 2) {
            val rowBase = r * cols
            for (c in 0 until cols) {
                val idx = rowBase + c
                if (!masked[idx]) {
                    zeroDiffSum += abs(previous.luma[idx] - current.luma[idx])
                    zeroCount++
                }
            }
        }

        if (zeroCount < MIN_UNMASKED_SAMPLES) {
            // Almost the entire screen is masked; fall back to full-grid comparison to detect big moves.
            var fullSum = 0L
            for (i in previous.luma.indices) {
                fullSum += abs(previous.luma[i] - current.luma[i])
            }
            val fullMad = fullSum.toFloat() / previous.luma.size.coerceAtLeast(1)
            return if (fullMad <= STATIC_MAD_THRESHOLD) {
                FrameMotionResult.Static
            } else {
                FrameMotionResult.SceneChanged(fullMad)
            }
        }

        val zeroMad = zeroDiffSum.toFloat() / zeroCount
        if (zeroMad <= STATIC_MAD_THRESHOLD) {
            return FrameMotionResult.Static
        }

        // 2. Motion detected! Search for vertical scroll shift (dyRows: positive = content moved down).
        val maxShift = min(MAX_SEARCH_SHIFT_ROWS, rows / 2)
        var bestDyRows = 0
        var bestMad = Float.MAX_VALUE

        for (dy in -maxShift..maxShift) {
            if (dy == 0) continue
            val rStart = max(0, -dy)
            val rEnd = min(rows, rows - dy)
            var sum = 0L
            var count = 0

            for (r in rStart until rEnd) {
                val prevBase = r * cols
                val currBase = (r + dy) * cols
                for (c in 0 until cols) {
                    val prevIdx = prevBase + c
                    val currIdx = currBase + c
                    if (!masked[prevIdx] && !masked[currIdx]) {
                        sum += abs(previous.luma[prevIdx] - current.luma[currIdx])
                        count++
                    }
                }
            }

            if (count >= MIN_CORRELATION_OVERLAP) {
                val mad = sum.toFloat() / count
                if (mad < bestMad) {
                    bestMad = mad
                    bestDyRows = dy
                }
            }
        }

        if (bestDyRows != 0 &&
            bestMad <= SCROLL_MAX_MATCH_MAD &&
            bestMad < zeroMad * SCROLL_IMPROVEMENT_RATIO
        ) {
            val deltaYPx = (bestDyRows * current.contentHeightPx.toFloat() / rows).roundToInt()
            return FrameMotionResult.Scrolled(deltaYPx = deltaYPx, matchError = bestMad)
        }

        return FrameMotionResult.SceneChanged(zeroMad)
    }

    private fun buildCellMask(grid: FrameGrid, maskedRects: List<MaskRect>): BooleanArray {
        val cols = grid.cols
        val rows = grid.rows
        val mask = BooleanArray(cols * rows)
        if (maskedRects.isEmpty() || grid.screenWidthPx <= 0 || grid.contentHeightPx <= 0) {
            return mask
        }

        val xMargin = (grid.screenWidthPx * 0.04f).toInt()
        val usableW = (grid.screenWidthPx - xMargin * 2).coerceAtLeast(1)

        for (rect in maskedRects) {
            val cStart = (((rect.left - xMargin).toFloat() / usableW) * cols).toInt() - 1
            val cEnd = (((rect.right - xMargin).toFloat() / usableW) * cols).toInt() + 1
            val rStart = (((rect.top - grid.contentTopPx).toFloat() / grid.contentHeightPx) * rows).toInt() - 1
            val rEnd = (((rect.bottom - grid.contentTopPx).toFloat() / grid.contentHeightPx) * rows).toInt() + 1

            val clampedC0 = cStart.coerceIn(0, cols - 1)
            val clampedC1 = cEnd.coerceIn(0, cols - 1)
            val clampedR0 = rStart.coerceIn(0, rows - 1)
            val clampedR1 = rEnd.coerceIn(0, rows - 1)

            if (clampedC0 > clampedC1 || clampedR0 > clampedR1) continue
            for (r in clampedR0..clampedR1) {
                val rowBase = r * cols
                for (c in clampedC0..clampedC1) {
                    mask[rowBase + c] = true
                }
            }
        }
        return mask
    }
}
