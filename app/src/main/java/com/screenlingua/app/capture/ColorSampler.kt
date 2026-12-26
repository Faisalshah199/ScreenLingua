package com.screenlingua.app.capture

import android.graphics.Bitmap
import android.graphics.Rect
import kotlin.math.pow

data class SampledColors(
    val backgroundColor: Int,
    val textColor: Int,
    val isFallback: Boolean
)

/**
 * Samples the matching opaque background color around a text bounding box (or app canvas)
 * from a screen bitmap and selects a WCAG high-contrast foreground text color.
 */
object ColorSampler {

    const val LIGHT_FALLBACK_BG: Int = 0xFFFFFFFF.toInt()
    const val LIGHT_FALLBACK_FG: Int = 0xFF111827.toInt()
    const val DARK_FALLBACK_BG: Int = 0xFF18191A.toInt()
    const val DARK_FALLBACK_FG: Int = 0xFFF3F4F6.toInt()

    fun defaultColors(isDarkTheme: Boolean): SampledColors = if (isDarkTheme) {
        SampledColors(DARK_FALLBACK_BG, DARK_FALLBACK_FG, isFallback = true)
    } else {
        SampledColors(LIGHT_FALLBACK_BG, LIGHT_FALLBACK_FG, isFallback = true)
    }

    /**
     * Samples the dominant surface/canvas color of the active app screen (across left/right gutters
     * and center bands) so newly scrolled-in posts immediately blend seamlessly without blinking.
     */
    fun sampleAppSurfaceColor(bitmap: Bitmap?, fallbackDarkTheme: Boolean): SampledColors {
        if (bitmap == null || bitmap.isRecycled || bitmap.width <= 16 || bitmap.height <= 64) {
            return defaultColors(fallbackDarkTheme)
        }
        val w = bitmap.width
        val h = bitmap.height
        val samples = ArrayList<Int>(48)
        val xPositions = intArrayOf(
            (w * 0.04f).toInt().coerceIn(0, w - 1),
            (w * 0.96f).toInt().coerceIn(0, w - 1),
            (w * 0.50f).toInt().coerceIn(0, w - 1)
        )
        val yStart = (h * 0.18f).toInt()
        val yEnd = (h * 0.85f).toInt()
        val yStep = ((yEnd - yStart) / 14).coerceAtLeast(1)

        var y = yStart
        while (y <= yEnd) {
            for (x in xPositions) {
                samples.add(bitmap.getPixel(x, y))
            }
            y += yStep
        }
        if (samples.isEmpty()) return defaultColors(fallbackDarkTheme)
        val bg = computeOpaqueMedianColor(samples)
        return SampledColors(
            backgroundColor = bg,
            textColor = pickContrastingTextColor(bg),
            isFallback = false
        )
    }

    fun sampleColorsForBounds(
        bitmap: Bitmap?,
        bounds: Rect,
        fallbackDarkTheme: Boolean
    ): SampledColors {
        if (bitmap == null || bitmap.isRecycled || bitmap.width <= 4 || bitmap.height <= 4) {
            return defaultColors(fallbackDarkTheme)
        }

        val samples = ArrayList<Int>(44)
        val w = bitmap.width
        val h = bitmap.height

        val left = (bounds.left - 3).coerceIn(0, w - 1)
        val right = (bounds.right + 3).coerceIn(0, w - 1)
        val top = (bounds.top - 3).coerceIn(0, h - 1)
        val bottom = (bounds.bottom + 3).coerceIn(0, h - 1)

        if (right <= left || bottom <= top) {
            return defaultColors(fallbackDarkTheme)
        }

        val xStep = ((right - left) / 10).coerceAtLeast(1)
        var x = left
        while (x <= right) {
            samples.add(bitmap.getPixel(x, top))
            samples.add(bitmap.getPixel(x, bottom))
            x += xStep
        }

        val yStep = ((bottom - top) / 6).coerceAtLeast(1)
        var y = top
        while (y <= bottom) {
            samples.add(bitmap.getPixel(left, y))
            samples.add(bitmap.getPixel(right, y))
            y += yStep
        }

        if (samples.isEmpty()) {
            return defaultColors(fallbackDarkTheme)
        }

        val medianBg = computeOpaqueMedianColor(samples)
        val contrastingFg = pickContrastingTextColor(medianBg)
        return SampledColors(
            backgroundColor = medianBg,
            textColor = contrastingFg,
            isFallback = false
        )
    }

    /**
     * Pure integer-channel median computation (resistant to borders/icons along an edge).
     */
    fun computeOpaqueMedianColor(argbPixels: List<Int>): Int {
        if (argbPixels.isEmpty()) return LIGHT_FALLBACK_BG
        val reds = IntArray(argbPixels.size)
        val greens = IntArray(argbPixels.size)
        val blues = IntArray(argbPixels.size)
        for (i in argbPixels.indices) {
            val pixel = argbPixels[i]
            reds[i] = (pixel ushr 16) and 0xFF
            greens[i] = (pixel ushr 8) and 0xFF
            blues[i] = pixel and 0xFF
        }
        reds.sort()
        greens.sort()
        blues.sort()
        val mid = argbPixels.size / 2
        return (0xFF shl 24) or (reds[mid] shl 16) or (greens[mid] shl 8) or blues[mid]
    }

    /**
     * Computes WCAG 2.1 relative luminance for an ARGB integer color.
     */
    fun relativeLuminance(argb: Int): Double {
        val r = linearizeChannel(((argb ushr 16) and 0xFF) / 255.0)
        val g = linearizeChannel(((argb ushr 8) and 0xFF) / 255.0)
        val b = linearizeChannel((argb and 0xFF) / 255.0)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    fun pickContrastingTextColor(backgroundArgb: Int): Int {
        val bgLum = relativeLuminance(backgroundArgb)
        val contrastWithDark = (bgLum + 0.05) / (relativeLuminance(LIGHT_FALLBACK_FG) + 0.05)
        val contrastWithLight = (relativeLuminance(DARK_FALLBACK_FG) + 0.05) / (bgLum + 0.05)
        return if (contrastWithDark >= contrastWithLight) LIGHT_FALLBACK_FG else DARK_FALLBACK_FG
    }

    private fun linearizeChannel(channel: Double): Double {
        return if (channel <= 0.03928) {
            channel / 12.92
        } else {
            ((channel + 0.055) / 1.055).pow(2.4)
        }
    }
}
