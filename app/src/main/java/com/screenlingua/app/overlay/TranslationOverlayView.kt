package com.screenlingua.app.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.hardware.input.InputManager
import android.os.Build
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.screenlingua.app.data.model.TranslatedBlock
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Full-screen touch-pass-through Canvas renderer that replaces on-screen text in place.
 *
 * When hosted inside [com.screenlingua.app.accessibility.ScreenLinguaAccessibilityService] as
 * [WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY], Android treats it as a trusted window:
 * - Renders at 100% opaque (`alpha = 1.0f`) so zero original text bleeds through underneath.
 * - Passes 100% of scroll, tap, and gesture inputs natively to the underlying app.
 * - Supports sub-millisecond live scroll offset shifting via [offsetBlocksBy].
 */
class TranslationOverlayView(context: Context) : View(context) {

    private data class PreparedBlock(
        val rect: RectF,
        val backgroundColor: Int,
        val drawBorder: Boolean,
        val borderColor: Int,
        val originalCaptionLayout: StaticLayout?,
        val translatedLayout: StaticLayout,
        val paddingHorizontal: Float,
        val paddingVertical: Float,
        val captionGapPx: Float
    )

    private val density = resources.displayMetrics.density
    private val cornerRadiusPx = 5f * density
    private val bilingualCornerRadiusPx = 8f * density
    private val minTextSizePx = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP, 9.5f, resources.displayMetrics
    )
    private val maxTextSizePx = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP, 26f, resources.displayMetrics
    )
    private val captionTextSizePx = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP, 9.5f, resources.displayMetrics
    )

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val baseTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }

    private val preparedBlocks = ArrayList<PreparedBlock>()
    private val screenOrigin = IntArray(2)
    private val drawRect = RectF()

    private var liveScrollShiftX: Float = 0f
    private var liveScrollShiftY: Float = 0f
    private var isBilingualActive: Boolean = false

    fun setTranslatedBlocks(blocks: List<TranslatedBlock>, bilingualMode: Boolean = false) {
        preparedBlocks.clear()
        liveScrollShiftX = 0f
        liveScrollShiftY = 0f
        isBilingualActive = bilingualMode

        val expandH = 5f * density
        val expandV = 3.5f * density

        // Sort top-to-bottom so expanded boxes can gently clamp against each other without overlapping.
        val sortedBlocks = blocks.sortedWith(compareBy<TranslatedBlock> { it.bounds.top }.thenBy { it.bounds.left })
        val placedRects = ArrayList<RectF>(sortedBlocks.size)

        for (block in sortedBlocks) {
            val rawW = block.bounds.width()
            val rawH = block.bounds.height()
            if (rawW <= 6 || rawH <= 6) continue

            val maskRect = RectF(
                (block.bounds.left - expandH).coerceAtLeast(0f),
                (block.bounds.top - expandV).coerceAtLeast(0f),
                block.bounds.right + expandH,
                block.bounds.bottom + expandV
            )

            // Gently trim expansion if it slightly overlaps a previously placed neighboring box.
            for (prev in placedRects) {
                val hOverlap = minOf(maskRect.right, prev.right) - maxOf(maskRect.left, prev.left)
                val vOverlap = minOf(maskRect.bottom, prev.bottom) - maxOf(maskRect.top, prev.top)
                if (hOverlap > 4f && vOverlap > 0f && vOverlap < maskRect.height() * 0.35f) {
                    if (maskRect.top >= prev.top && prev.bottom <= block.bounds.top + expandV) {
                        maskRect.top = max(maskRect.top, prev.bottom + 1f)
                    }
                }
            }
            if (maskRect.height() <= 8f || maskRect.width() <= 8f) continue
            placedRects.add(maskRect)

            val padH = (4f * density).coerceAtMost(maskRect.width() * 0.12f)
            val padV = (2f * density).coerceAtMost(maskRect.height() * 0.12f)
            val availW = max(12, (maskRect.width() - padH * 2f).toInt())

            val isRtl = TextAutoSizer.isRtlLanguage(block.targetLanguage)
            val blockTextPaint = TextPaint(baseTextPaint).apply {
                color = block.textColor
            }

            var captionLayout: StaticLayout? = null
            var captionReservedH = 0
            val captionGap = if (bilingualMode) 2f * density else 0f

            if (bilingualMode && maskRect.height() >= 28f * density) {
                val mutedCaptionColor = (block.textColor and 0x00FFFFFF) or (0x99 shl 24)
                val captionPaint = TextPaint(baseTextPaint).apply {
                    color = mutedCaptionColor
                    textSize = captionTextSizePx
                }
                val builtCaption = TextAutoSizer.buildSingleLineCaption(
                    text = block.originalText,
                    paint = captionPaint,
                    widthPx = availW
                )
                captionLayout = builtCaption
                captionReservedH = builtCaption.height + captionGap.toInt()
            }

            val availH = max(10, (maskRect.height() - padV * 2f).toInt() - captionReservedH)

            val fitted = TextAutoSizer.fitLayout(
                text = block.translatedText,
                basePaint = blockTextPaint,
                availableWidthPx = availW,
                availableHeightPx = availH,
                minTextSizePx = minTextSizePx,
                maxTextSizePx = maxTextSizePx,
                isRtl = isRtl
            )
            blockTextPaint.textSize = fitted.textSizePx

            // Force 100% opaque alpha on every mask box so original text underneath is completely hidden.
            val solidOpaqueBg = block.backgroundColor or (0xFF shl 24)
            val showBorder = bilingualMode || block.drawSubtleBorder
            val borderColor = (block.textColor and 0x00FFFFFF) or (0x28 shl 24)

            preparedBlocks.add(
                PreparedBlock(
                    rect = maskRect,
                    backgroundColor = solidOpaqueBg,
                    drawBorder = showBorder,
                    borderColor = borderColor,
                    originalCaptionLayout = captionLayout,
                    translatedLayout = fitted.layout,
                    paddingHorizontal = padH,
                    paddingVertical = padV,
                    captionGapPx = captionGap
                )
            )
        }
        invalidate()
    }

    /**
     * Instantly shifts all rendered blocks by the incoming scroll delta so translations
     * stay visually glued to the moving feed between accessibility/OCR syncs (< 0.5ms).
     */
    fun offsetBlocksBy(dxPx: Int, dyPx: Int) {
        if (preparedBlocks.isEmpty() || (dxPx == 0 && dyPx == 0)) return
        liveScrollShiftX += dxPx.toFloat()
        liveScrollShiftY += dyPx.toFloat()
        invalidate()
    }

    /**
     * Returns the current live screen-space rectangles of all rendered masks (including scroll shift)
     * so [com.screenlingua.app.capture.FrameScrollTracker] ignores ScreenLingua's own overlay pixels.
     */
    fun getCurrentMaskRects(): List<Rect> {
        if (preparedBlocks.isEmpty() || visibility != VISIBLE) return emptyList()
        val shiftX = liveScrollShiftX
        val shiftY = liveScrollShiftY
        return preparedBlocks.map { block ->
            Rect(
                (block.rect.left + shiftX).roundToInt(),
                (block.rect.top + shiftY).roundToInt(),
                (block.rect.right + shiftX).roundToInt(),
                (block.rect.bottom + shiftY).roundToInt()
            )
        }
    }

    fun clearBlocks() {
        liveScrollShiftX = 0f
        liveScrollShiftY = 0f
        if (preparedBlocks.isNotEmpty()) {
            preparedBlocks.clear()
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (preparedBlocks.isEmpty()) return

        getLocationOnScreen(screenOrigin)
        val offsetX = -screenOrigin[0].toFloat() + liveScrollShiftX
        val offsetY = -screenOrigin[1].toFloat() + liveScrollShiftY
        val radius = if (isBilingualActive) bilingualCornerRadiusPx else cornerRadiusPx

        for (item in preparedBlocks) {
            drawRect.set(
                item.rect.left + offsetX,
                item.rect.top + offsetY,
                item.rect.right + offsetX,
                item.rect.bottom + offsetY
            )
            // Skip blocks that scrolled completely off screen.
            if (drawRect.bottom < 0f || drawRect.top > height.toFloat()) continue

            bgPaint.color = item.backgroundColor
            canvas.drawRoundRect(drawRect, radius, radius, bgPaint)

            if (item.drawBorder) {
                borderPaint.color = item.borderColor
                canvas.drawRoundRect(drawRect, radius, radius, borderPaint)
            }

            canvas.save()
            canvas.clipRect(drawRect)

            val caption = item.originalCaptionLayout
            val totalContentH = item.translatedLayout.height +
                if (caption != null) (caption.height + item.captionGapPx) else 0f
            val innerH = drawRect.height() - item.paddingVertical * 2f
            val verticalOffset = max(0f, (innerH - totalContentH) * 0.5f)
            val textX = drawRect.left + item.paddingHorizontal
            var currentY = drawRect.top + item.paddingVertical + verticalOffset

            if (caption != null) {
                canvas.save()
                canvas.translate(textX, currentY)
                caption.draw(canvas)
                canvas.restore()
                currentY += caption.height + item.captionGapPx
            }

            canvas.translate(textX, currentY)
            item.translatedLayout.draw(canvas)
            canvas.restore()
        }
    }

    companion object {
        /**
         * Trusted Accessibility Overlay params: allows 100% opaque solid masks (`alpha = 1.0f`)
         * while passing 100% of scroll and touch gestures straight through on Android 12–16.
         */
        fun createAccessibilityOverlayLayoutParams(
            allowNoLimits: Boolean = true
        ): WindowManager.LayoutParams {
            var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            if (allowNoLimits) {
                flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                flags,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                alpha = 1.0f
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                params.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            return params
        }

        /**
         * Fallback overlay params used only when AccessibilityService is disconnected (OCR-only mode).
         * Respects Android 12+ `maximumObscuringOpacityForTouch` so scrolling still works.
         */
        fun createFallbackApplicationOverlayLayoutParams(context: Context): WindowManager.LayoutParams {
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                alpha = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val inputManager = context.getSystemService(InputManager::class.java)
                    inputManager?.maximumObscuringOpacityForTouch ?: 0.8f
                } else {
                    1.0f
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                params.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            return params
        }
    }
}
