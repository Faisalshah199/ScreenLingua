package com.screenlingua.app.overlay

import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.TextUtils
import kotlin.math.max
import kotlin.math.min

data class FittedTextLayout(
    val layout: StaticLayout,
    val textSizePx: Float
)

/**
 * Computes the largest readable font size that fits translated text cleanly inside
 * an original element's screen bounding box with full RTL/LTR directionality support
 * (e.g., Urdu, Arabic, Persian, Hebrew) and proper vertical glyph clearance.
 */
object TextAutoSizer {

    private val RTL_LANGUAGE_CODES = setOf("ar", "dv", "fa", "he", "iw", "ps", "sd", "ug", "ur", "yi")

    fun isRtlLanguage(languageCode: String?): Boolean {
        if (languageCode.isNullOrBlank()) return false
        val primary = languageCode.substringBefore('-').lowercase()
        return primary in RTL_LANGUAGE_CODES
    }

    /**
     * Pure binary-search solver over `[minSizePx, maxSizePx]` returning the highest value
     * satisfying [fits]. Exposed cleanly for deterministic unit testing.
     */
    fun findOptimalFontSize(
        minSizePx: Float,
        maxSizePx: Float,
        iterations: Int = 9,
        fits: (candidateSizePx: Float) -> Boolean
    ): Float {
        if (maxSizePx <= minSizePx) return minSizePx
        if (fits(maxSizePx)) return maxSizePx
        if (!fits(minSizePx)) return minSizePx

        var low = minSizePx
        var high = maxSizePx
        var best = minSizePx

        repeat(iterations) {
            val mid = (low + high) * 0.5f
            if (fits(mid)) {
                best = mid
                low = mid
            } else {
                high = mid
            }
        }
        return best
    }

    fun fitLayout(
        text: String,
        basePaint: TextPaint,
        availableWidthPx: Int,
        availableHeightPx: Int,
        minTextSizePx: Float,
        maxTextSizePx: Float,
        isRtl: Boolean = false
    ): FittedTextLayout {
        val safeWidth = max(1, availableWidthPx)
        val safeHeight = max(1, availableHeightPx)

        // Cap starting upper bound relative to box height so single-line headers scale naturally.
        val heightFactor = if (isRtl) 0.68f else 0.78f
        val heightCappedMax = min(maxTextSizePx, max(minTextSizePx, safeHeight * heightFactor))
        val workingPaint = TextPaint(basePaint)

        val optimalSize = findOptimalFontSize(
            minSizePx = minTextSizePx,
            maxSizePx = heightCappedMax
        ) { candidate ->
            workingPaint.textSize = candidate
            val probe = createStaticLayout(
                text = text,
                paint = workingPaint,
                widthPx = safeWidth,
                maxLines = Int.MAX_VALUE,
                ellipsize = false,
                isRtl = isRtl
            )
            if (probe.height > safeHeight) {
                false
            } else {
                var maxLineWidth = 0f
                for (i in 0 until probe.lineCount) {
                    maxLineWidth = max(maxLineWidth, probe.getLineWidth(i))
                }
                maxLineWidth <= safeWidth + 2f
            }
        }

        workingPaint.textSize = optimalSize
        val lineHeight = max(1f, workingPaint.fontMetrics.bottom - workingPaint.fontMetrics.top)
        val maxAllowedLines = max(1, (safeHeight / lineHeight).toInt())

        val finalLayout = createStaticLayout(
            text = text,
            paint = workingPaint,
            widthPx = safeWidth,
            maxLines = maxAllowedLines,
            ellipsize = true,
            isRtl = isRtl
        )
        return FittedTextLayout(layout = finalLayout, textSizePx = optimalSize)
    }

    fun buildSingleLineCaption(
        text: String,
        paint: TextPaint,
        widthPx: Int
    ): StaticLayout {
        val safeWidth = max(1, widthPx)
        return StaticLayout.Builder
            .obtain(text, 0, text.length, paint, safeWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
            .setIncludePad(false)
            .setMaxLines(1)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setEllipsizedWidth(safeWidth)
            .build()
    }

    private fun createStaticLayout(
        text: String,
        paint: TextPaint,
        widthPx: Int,
        maxLines: Int,
        ellipsize: Boolean,
        isRtl: Boolean
    ): StaticLayout {
        val direction = if (isRtl) {
            TextDirectionHeuristics.RTL
        } else {
            TextDirectionHeuristics.FIRSTSTRONG_LTR
        }
        val lineMult = if (isRtl) 1.08f else 1.04f

        val builder = StaticLayout.Builder
            .obtain(text, 0, text.length, paint, widthPx)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setTextDirection(direction)
            .setIncludePad(true)
            .setLineSpacing(0f, lineMult)
            .setMaxLines(maxLines)

        if (ellipsize) {
            builder.setEllipsize(TextUtils.TruncateAt.END)
            builder.setEllipsizedWidth(widthPx)
        }
        return builder.build()
    }
}
