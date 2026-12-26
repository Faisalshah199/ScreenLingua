package com.screenlingua.app.capture

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference

/**
 * Manages an active MediaProjection session to capture clean single-frame screen bitmaps
 * on demand and stream zero-allocation luminance grids for Live OCR scroll tracking.
 *
 * Registers MediaProjection.Callback (required on Android 14+) and ensures every acquired
 * Image, VirtualDisplay, ImageReader, and HandlerThread is cleanly closed to prevent leaks.
 */
class ScreenCaptureManager(
    private val context: Context,
    private val onProjectionStopped: () -> Unit
) {
    private data class LiveSamplingConfig(
        val topIgnorePx: Int,
        val bottomIgnorePx: Int,
        val minIntervalMs: Long,
        val onFrameGrid: (FrameGrid) -> Unit
    )

    private val projectionManager =
        context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private var currentWidth: Int = 0
    private var currentHeight: Int = 0
    private var currentDensityDpi: Int = DisplayMetrics.DENSITY_DEFAULT

    private val pendingCapture = AtomicReference<CompletableDeferred<Bitmap?>?>(null)
    private val liveSamplingConfig = AtomicReference<LiveSamplingConfig?>(null)
    @Volatile
    private var lastSampleUptimeMs: Long = 0L

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            release()
            onProjectionStopped()
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            if (width > 0 && height > 0 && (width != currentWidth || height != currentHeight)) {
                recreateSurface(width, height)
            }
        }
    }

    val isActive: Boolean
        get() = mediaProjection != null && virtualDisplay != null && imageReader != null

    fun start(resultCode: Int, data: Intent): Boolean {
        release()
        return try {
            val projection = projectionManager.getMediaProjection(resultCode, data) ?: return false
            val thread = HandlerThread("ScreenLinguaCapture").apply { start() }
            val handler = Handler(thread.looper)

            captureThread = thread
            captureHandler = handler
            mediaProjection = projection

            projection.registerCallback(projectionCallback, handler)

            val (width, height, density) = resolveScreenMetrics()
            currentWidth = width
            currentHeight = height
            currentDensityDpi = density

            val reader = createImageReader(width, height, handler)
            imageReader = reader

            virtualDisplay = projection.createVirtualDisplay(
                "ScreenLinguaOcrCapture",
                width,
                height,
                density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler
            )
            true
        } catch (_: Throwable) {
            release()
            false
        }
    }

    /**
     * Enables or disables lightweight zero-allocation frame sampling on the capture thread.
     * When disabled (null), incoming frames are immediately closed with negligible CPU/battery cost.
     */
    fun setLiveMotionObserver(
        topIgnorePx: Int = 0,
        bottomIgnorePx: Int = 0,
        minIntervalMs: Long = 55L,
        onFrameGrid: ((FrameGrid) -> Unit)?
    ) {
        if (onFrameGrid == null) {
            liveSamplingConfig.set(null)
        } else {
            lastSampleUptimeMs = 0L
            liveSamplingConfig.set(
                LiveSamplingConfig(
                    topIgnorePx = topIgnorePx,
                    bottomIgnorePx = bottomIgnorePx,
                    minIntervalMs = minIntervalMs,
                    onFrameGrid = onFrameGrid
                )
            )
        }
    }

    /**
     * Drains any buffered frame from ImageReader right after hiding the overlay so the
     * next frame composited by SurfaceFlinger is guaranteed clean.
     */
    fun drainPendingFrames() {
        runCatching { imageReader?.acquireLatestImage()?.close() }
    }

    /**
     * Captures a rendered frame as an ARGB_8888 Bitmap.
     * When [requireFreshFrame] is true, drains stale buffered images first so a newly hidden
     * overlay is guaranteed not to appear in the captured frame.
     */
    suspend fun captureSingleFrame(
        timeoutMs: Long = 1_500L,
        requireFreshFrame: Boolean = false
    ): Bitmap? = withContext(Dispatchers.Default) {
        if (!isActive) return@withContext null

        val (w, h, _) = resolveScreenMetrics()
        if (w != currentWidth || h != currentHeight) {
            recreateSurface(w, h)
        }

        if (requireFreshFrame) {
            // Drain any stale pre-hide image buffered in ImageReader.
            runCatching { imageReader?.acquireLatestImage()?.close() }
        } else {
            extractLatestBitmap()?.let { return@withContext it }
        }

        val deferred = CompletableDeferred<Bitmap?>()
        pendingCapture.getAndSet(deferred)?.cancel()

        val result = withTimeoutOrNull(timeoutMs) {
            deferred.await()
        }
        pendingCapture.compareAndSet(deferred, null)
        result ?: extractLatestBitmap()
    }

    private fun createImageReader(width: Int, height: Int, handler: Handler): ImageReader {
        return ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2).apply {
            setOnImageAvailableListener({ reader ->
                val waiter = pendingCapture.getAndSet(null)
                if (waiter != null && !waiter.isCompleted) {
                    val bitmap = readBitmapFromReader(reader, width, height)
                    waiter.complete(bitmap)
                    return@setOnImageAvailableListener
                }

                val sampling = liveSamplingConfig.get()
                if (sampling == null) {
                    runCatching { reader.acquireLatestImage()?.close() }
                    return@setOnImageAvailableListener
                }

                val now = SystemClock.uptimeMillis()
                if (now - lastSampleUptimeMs < sampling.minIntervalMs) {
                    runCatching { reader.acquireLatestImage()?.close() }
                    return@setOnImageAvailableListener
                }
                lastSampleUptimeMs = now

                val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                val grid = try {
                    val plane = image.planes[0]
                    FrameScrollTracker.sampleFromRgbaBuffer(
                        buffer = plane.buffer,
                        width = width,
                        height = height,
                        pixelStride = plane.pixelStride,
                        rowStride = plane.rowStride,
                        topIgnorePx = sampling.topIgnorePx,
                        bottomIgnorePx = sampling.bottomIgnorePx
                    )
                } catch (_: Throwable) {
                    null
                } finally {
                    image.close()
                }
                if (grid != null) {
                    sampling.onFrameGrid(grid)
                }
            }, handler)
        }
    }

    private fun extractLatestBitmap(): Bitmap? {
        val reader = imageReader ?: return null
        return readBitmapFromReader(reader, currentWidth, currentHeight)
    }

    private fun readBitmapFromReader(reader: ImageReader, width: Int, height: Int): Bitmap? {
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return null
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * width
            val paddedWidth = width + rowPadding / pixelStride

            val rawBitmap = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
            rawBitmap.copyPixelsFromBuffer(buffer)
            if (paddedWidth == width) {
                rawBitmap
            } else {
                val cropped = Bitmap.createBitmap(rawBitmap, 0, 0, width, height)
                rawBitmap.recycle()
                cropped
            }
        } catch (_: Throwable) {
            null
        } finally {
            image.close()
        }
    }

    private fun recreateSurface(width: Int, height: Int) {
        val handler = captureHandler ?: return
        val display = virtualDisplay ?: return
        val oldReader = imageReader
        currentWidth = width
        currentHeight = height
        val newReader = createImageReader(width, height, handler)
        imageReader = newReader
        runCatching {
            display.resize(width, height, currentDensityDpi)
            display.surface = newReader.surface
        }
        runCatching { oldReader?.close() }
    }

    private fun resolveScreenMetrics(): Triple<Int, Int, Int> {
        val density = context.resources.displayMetrics.densityDpi
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            Triple(bounds.width().coerceAtLeast(1), bounds.height().coerceAtLeast(1), density)
        } else {
            @Suppress("DEPRECATION")
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            Triple(metrics.widthPixels.coerceAtLeast(1), metrics.heightPixels.coerceAtLeast(1), metrics.densityDpi)
        }
    }

    fun release() {
        liveSamplingConfig.set(null)
        pendingCapture.getAndSet(null)?.complete(null)
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null

        runCatching { imageReader?.setOnImageAvailableListener(null, null) }
        runCatching { imageReader?.close() }
        imageReader = null

        val proj = mediaProjection
        mediaProjection = null
        if (proj != null) {
            runCatching { proj.unregisterCallback(projectionCallback) }
            runCatching { proj.stop() }
        }

        captureHandler = null
        runCatching { captureThread?.quitSafely() }
        captureThread = null
    }
}
