package com.screenlingua.app.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.sin

class FrameScrollTrackerTest {

    private fun buildTexturedGrid(
        cols: Int = 20,
        rows: Int = 80,
        rowShift: Int = 0,
        noiseAmp: Int = 0
    ): FrameGrid {
        val luma = IntArray(cols * rows)
        for (r in 0 until rows) {
            val srcR = r - rowShift
            for (c in 0 until cols) {
                val base = (128.0 +
                    70.0 * sin(srcR * 0.42 + c * 0.17) +
                    35.0 * sin(srcR * 0.91 - c * 0.53)).toInt().coerceIn(0, 255)
                val noise = if (noiseAmp > 0) ((r * 31 + c * 17) % (noiseAmp * 2 + 1)) - noiseAmp else 0
                luma[r * cols + c] = (base + noise).coerceIn(0, 255)
            }
        }
        return FrameGrid(
            cols = cols,
            rows = rows,
            luma = luma,
            contentTopPx = 100,
            contentHeightPx = 1600,
            screenWidthPx = 1080
        )
    }

    @Test
    fun staticFrameDetectsStaticEvenWithMinorCompressionNoise() {
        val prev = buildTexturedGrid(rowShift = 0, noiseAmp = 0)
        val curr = buildTexturedGrid(rowShift = 0, noiseAmp = 2)

        val result = FrameScrollTracker.detectMotion(prev, curr, emptyList())
        assertEquals(FrameMotionResult.Static, result)
    }

    @Test
    fun scrollingFeedUpDetectsNegativeDeltaYPixelsWhileIgnoringMaskedBoxes() {
        val prev = buildTexturedGrid(rowShift = 0)
        // Content moves UP by 8 grid rows (8 / 80 * 1600px = -160px)
        val curr = buildTexturedGrid(rowShift = -8)

        // Corrupt a masked overlay box region in curr to simulate ScreenLingua's own overlay box.
        val overlayMask = MaskRect(left = 200, top = 500, right = 880, bottom = 780)
        for (r in 20..34) {
            for (c in 4..16) {
                curr.luma[r * curr.cols + c] = 255
            }
        }

        val result = FrameScrollTracker.detectMotion(prev, curr, listOf(overlayMask))
        assertTrue("Expected Scrolled result, got $result", result is FrameMotionResult.Scrolled)
        val scrolled = result as FrameMotionResult.Scrolled
        assertEquals(-160, scrolled.deltaYPx)
    }

    @Test
    fun scrollingFeedDownDetectsPositiveDeltaYPixels() {
        val prev = buildTexturedGrid(rowShift = 0)
        // Content moves DOWN by 5 grid rows (5 / 80 * 1600px = +100px)
        val curr = buildTexturedGrid(rowShift = 5)

        val result = FrameScrollTracker.detectMotion(prev, curr, emptyList())
        assertTrue("Expected Scrolled result, got $result", result is FrameMotionResult.Scrolled)
        val scrolled = result as FrameMotionResult.Scrolled
        assertEquals(100, scrolled.deltaYPx)
    }

    @Test
    fun unrelatedNewScreenTriggersImmediateSceneChanged() {
        val prev = buildTexturedGrid(rowShift = 0)
        val invertedLuma = IntArray(prev.luma.size) { i -> 255 - prev.luma[i] }
        val newScreen = FrameGrid(
            cols = prev.cols,
            rows = prev.rows,
            luma = invertedLuma,
            contentTopPx = prev.contentTopPx,
            contentHeightPx = prev.contentHeightPx,
            screenWidthPx = prev.screenWidthPx
        )

        val result = FrameScrollTracker.detectMotion(prev, newScreen, emptyList())
        assertTrue("Expected SceneChanged result, got $result", result is FrameMotionResult.SceneChanged)
    }

    @Test
    fun rgbaBufferSamplerReadsExactLumaWithoutBitmapAllocation() {
        val w = 40
        val h = 100
        val pixelStride = 4
        val rowStride = w * pixelStride
        val buf = ByteBuffer.allocate(h * rowStride)
        // Fill top half pure white (255), bottom half pure black (0)
        for (y in 0 until h) {
            val v: Byte = if (y < 50) 0xFF.toByte() else 0x00.toByte()
            for (x in 0 until w) {
                val idx = y * rowStride + x * pixelStride
                buf.put(idx, v)
                buf.put(idx + 1, v)
                buf.put(idx + 2, v)
                buf.put(idx + 3, 0xFF.toByte())
            }
        }

        val grid = FrameScrollTracker.sampleFromRgbaBuffer(
            buffer = buf,
            width = w,
            height = h,
            pixelStride = pixelStride,
            rowStride = rowStride,
            topIgnorePx = 0,
            bottomIgnorePx = 0,
            cols = 4,
            rows = 10
        )
        assertNotNull(grid)
        // Row 1 is in top white half (~255), row 8 is in bottom black half (0)
        assertTrue(grid!!.luma[1 * 4 + 1] >= 250)
        assertEquals(0, grid.luma[8 * 4 + 1])
    }
}
