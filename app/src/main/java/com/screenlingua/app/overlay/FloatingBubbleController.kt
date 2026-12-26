package com.screenlingua.app.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.screenlingua.app.R
import com.screenlingua.app.data.model.BubbleSize
import com.screenlingua.app.data.model.ControlStyle
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

enum class BubbleVisualState {
    IDLE,
    SCANNING,
    TRANSLATED,
    PAUSED
}

/**
 * Manages ScreenLingua's system-wide overlay trigger in two user-selectable modes:
 * - [ControlStyle.SIDE_EDGE_BAR] (Default): a razor-slim translucent edge handle tucked flush
 *   against the left or right bezel. Tap to toggle live translation, swipe inward (or long-press)
 *   to slide out the compact side drawer, or drag vertically to reposition. Zero screen clutter.
 * - [ControlStyle.FLOATING_BUBBLE]: classic draggable round edge-snapping floating button.
 */
class FloatingBubbleController(
    private val context: Context,
    private val windowManager: WindowManager,
    private val onTapBubble: () -> Unit,
    private val onOpenQuickPanel: (
        anchorX: Int,
        anchorY: Int,
        anchorWidthPx: Int,
        snappedLeft: Boolean,
        slideFromEdge: Boolean
    ) -> Unit,
    private val onRestoreTapped: () -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val longPressTimeoutMs = ViewConfiguration.getLongPressTimeout().toLong()
    private val edgeMarginPx = (8 * density).roundToInt()
    private val swipeOpenThresholdPx = (24 * density)

    private var controlStyle: ControlStyle = ControlStyle.SIDE_EDGE_BAR
    private var bubbleSize: BubbleSize = BubbleSize.MEDIUM
    private var configuredOpacity: Float = 0.85f
    private var visualState: BubbleVisualState = BubbleVisualState.IDLE
    private var snappedToLeftEdge: Boolean = false
    private var isTemporarilyHidden: Boolean = false

    private var triggerView: TriggerOverlayView? = null
    private var triggerParams: WindowManager.LayoutParams? = null
    private var isTriggerAttached: Boolean = false

    private var restorePillView: View? = null
    private var restorePillParams: WindowManager.LayoutParams? = null
    private var isRestorePillAttached: Boolean = false

    private var statusToastView: TextView? = null
    private var statusToastParams: WindowManager.LayoutParams? = null
    private var isStatusToastAttached: Boolean = false

    private var snapAnimator: ValueAnimator? = null
    private var hideToastRunnable: Runnable? = null

    fun show() {
        if (isTriggerAttached) {
            updateVisibilityState()
            return
        }

        val (screenW, screenH) = getScreenDimensions()
        val (winW, winH) = currentWindowDimensionsPx()
        val initialX = dockedXForCurrentStyle(screenW, winW)
        val initialY = (screenH * 0.40f).roundToInt()

        val view = TriggerOverlayView(context).apply {
            updateConfig(controlStyle, bubbleSize, snappedToLeftEdge)
            updateState(visualState)
            alpha = configuredOpacity
            setOnTouchListener(TriggerTouchListener())
        }

        val params = WindowManager.LayoutParams(
            winW,
            winH,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initialX
            y = clampY(initialY, winH, screenH)
        }

        triggerView = view
        triggerParams = params

        runCatching {
            windowManager.addView(view, params)
            isTriggerAttached = true
            updateVisibilityState()
        }
    }

    fun updateAppearance(style: ControlStyle, size: BubbleSize, opacity: Float) {
        val styleChanged = controlStyle != style
        val sizeChanged = bubbleSize != size
        controlStyle = style
        bubbleSize = size
        configuredOpacity = opacity.coerceIn(0.15f, 1.0f)

        val view = triggerView ?: return
        val params = triggerParams ?: return
        if (!isTriggerAttached) return

        view.alpha = if (visualState == BubbleVisualState.SCANNING) 1.0f else configuredOpacity

        if (styleChanged || sizeChanged) {
            snapAnimator?.cancel()
            val (screenW, screenH) = getScreenDimensions()
            val (winW, winH) = currentWindowDimensionsPx()
            view.updateConfig(controlStyle, bubbleSize, snappedToLeftEdge)
            params.width = winW
            params.height = winH
            params.x = dockedXForCurrentStyle(screenW, winW)
            params.y = clampY(params.y, winH, screenH)
            safeUpdateLayout(view, params)
            syncRestorePillVisibility()
            repositionAuxiliaryWindows()
        }
    }

    fun updateVisualState(state: BubbleVisualState) {
        visualState = state
        triggerView?.let { view ->
            view.updateState(state)
            view.alpha = if (state == BubbleVisualState.SCANNING) 1.0f else configuredOpacity
        }
        syncRestorePillVisibility()
    }

    /**
     * Temporarily hides or reveals the edge handle / bubble (e.g. for excluded apps, open IME
     * keyboard, or taking a clean OCR screenshot without capturing our own controls).
     */
    fun setTemporarilyHidden(hidden: Boolean) {
        if (isTemporarilyHidden == hidden) return
        isTemporarilyHidden = hidden
        updateVisibilityState()
    }

    /**
     * Returns the current screen rectangle occupied by the edge handle or floating bubble so
     * visual scroll tracking excludes it.
     */
    fun getTriggerScreenRect(): Rect? {
        val params = triggerParams ?: return null
        if (!isTriggerAttached || isTemporarilyHidden) return null
        return Rect(params.x, params.y, params.x + params.width, params.y + params.height)
    }

    fun showStatusToast(message: String, durationMs: Long = 2200L) {
        if (!isTriggerAttached || isTemporarilyHidden) return
        hideToastRunnable?.let { mainHandler.removeCallbacks(it) }

        val toastView = statusToastView ?: TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            val padH = (12 * density).roundToInt()
            val padV = (7 * density).roundToInt()
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                setColor(0xE6111827.toInt())
                cornerRadius = 18f * density
            }
            elevation = 6f * density
            maxLines = 2
            maxWidth = (220 * density).roundToInt()
        }.also { statusToastView = it }

        toastView.text = message

        val params = statusToastParams ?: WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }.also { statusToastParams = it }

        positionSideWindow(toastView, params, yOffsetPx = -(40 * density).roundToInt())

        if (!isStatusToastAttached) {
            runCatching {
                windowManager.addView(toastView, params)
                isStatusToastAttached = true
            }
        } else {
            safeUpdateLayout(toastView, params)
        }

        val hideTask = Runnable { hideStatusToast() }
        hideToastRunnable = hideTask
        mainHandler.postDelayed(hideTask, durationMs)
    }

    fun hideStatusToast() {
        hideToastRunnable?.let { mainHandler.removeCallbacks(it) }
        hideToastRunnable = null
        if (isStatusToastAttached) {
            statusToastView?.let { safeRemoveView(it) }
            isStatusToastAttached = false
        }
    }

    fun onConfigurationChanged() {
        val view = triggerView ?: return
        val params = triggerParams ?: return
        if (!isTriggerAttached) return
        val (screenW, screenH) = getScreenDimensions()
        val (winW, winH) = currentWindowDimensionsPx()
        params.width = winW
        params.height = winH
        params.x = dockedXForCurrentStyle(screenW, winW)
        params.y = clampY(params.y, winH, screenH)
        safeUpdateLayout(view, params)
        repositionAuxiliaryWindows()
    }

    fun destroy() {
        snapAnimator?.cancel()
        snapAnimator = null
        hideStatusToast()
        hideRestorePill()
        triggerView?.stopAnimations()
        if (isTriggerAttached) {
            triggerView?.let { safeRemoveView(it) }
            isTriggerAttached = false
        }
        triggerView = null
        triggerParams = null
    }

    private fun updateVisibilityState() {
        val visibility = if (isTemporarilyHidden) View.GONE else View.VISIBLE
        triggerView?.visibility = visibility
        if (isTemporarilyHidden) {
            hideRestorePill()
            hideStatusToast()
        } else {
            syncRestorePillVisibility()
        }
    }

    private fun syncRestorePillVisibility() {
        // Side Bar mode stays ultra-clean with zero extra pills blocking content;
        // Floating Bubble mode keeps the adjacent "✕ Original" pill when translated.
        val shouldShowPill = controlStyle == ControlStyle.FLOATING_BUBBLE &&
            visualState == BubbleVisualState.TRANSLATED &&
            !isTemporarilyHidden
        if (shouldShowPill) {
            showRestorePill()
        } else {
            hideRestorePill()
        }
    }

    private fun showRestorePill() {
        if (!isTriggerAttached || isTemporarilyHidden) return

        val pill = restorePillView ?: createRestorePillView().also { restorePillView = it }
        val params = restorePillParams ?: WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }.also { restorePillParams = it }

        positionSideWindow(pill, params, yOffsetPx = 0)

        if (!isRestorePillAttached) {
            runCatching {
                windowManager.addView(pill, params)
                isRestorePillAttached = true
            }
        } else {
            safeUpdateLayout(pill, params)
        }
    }

    private fun hideRestorePill() {
        if (isRestorePillAttached) {
            restorePillView?.let { safeRemoveView(it) }
            isRestorePillAttached = false
        }
    }

    private fun createRestorePillView(): View {
        val padH = (12 * density).roundToInt()
        val padV = (7 * density).roundToInt()
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                setColor(0xF00F766E.toInt())
                cornerRadius = 20f * density
                setStroke((1 * density).roundToInt(), 0x44FFFFFF)
            }
            elevation = 6f * density
            addView(TextView(context).apply {
                text = "✕ Original"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            })
            setOnClickListener { onRestoreTapped() }
        }
    }

    private fun positionSideWindow(
        targetView: View,
        targetParams: WindowManager.LayoutParams,
        yOffsetPx: Int
    ) {
        val bParams = triggerParams ?: return
        val (screenW, screenH) = getScreenDimensions()
        val (winW, winH) = currentWindowDimensionsPx()
        val gapPx = (8 * density).roundToInt()

        targetView.measure(
            View.MeasureSpec.makeMeasureSpec(screenW, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(screenH, View.MeasureSpec.AT_MOST)
        )
        val w = targetView.measuredWidth.coerceAtLeast((84 * density).roundToInt())
        val h = targetView.measuredHeight.coerceAtLeast((32 * density).roundToInt())

        targetParams.x = if (snappedToLeftEdge) {
            (bParams.x + winW + gapPx).coerceAtMost(screenW - w - edgeMarginPx)
        } else {
            (bParams.x - w - gapPx).coerceAtLeast(edgeMarginPx)
        }
        val centeredY = bParams.y + (winH - h) / 2 + yOffsetPx
        targetParams.y = centeredY.coerceIn(edgeMarginPx * 4, screenH - h - edgeMarginPx * 4)
    }

    private fun repositionAuxiliaryWindows() {
        if (isRestorePillAttached) {
            val pill = restorePillView
            val params = restorePillParams
            if (pill != null && params != null) {
                positionSideWindow(pill, params, yOffsetPx = 0)
                safeUpdateLayout(pill, params)
            }
        }
        if (isStatusToastAttached) {
            val toast = statusToastView
            val params = statusToastParams
            if (toast != null && params != null) {
                positionSideWindow(toast, params, yOffsetPx = -(40 * density).roundToInt())
                safeUpdateLayout(toast, params)
            }
        }
    }

    private fun snapToNearestEdge() {
        val view = triggerView ?: return
        val params = triggerParams ?: return
        if (!isTriggerAttached) return

        val (screenW, screenH) = getScreenDimensions()
        val (winW, winH) = currentWindowDimensionsPx()
        val centerX = params.x + winW / 2
        snappedToLeftEdge = centerX < screenW / 2
        view.updateConfig(controlStyle, bubbleSize, snappedToLeftEdge)

        val targetX = dockedXForCurrentStyle(screenW, winW)
        params.y = clampY(params.y, winH, screenH)

        snapAnimator?.cancel()
        val startX = params.x
        snapAnimator = ValueAnimator.ofInt(startX, targetX).apply {
            duration = 250L
            interpolator = OvershootInterpolator(0.55f)
            addUpdateListener { anim ->
                if (!isTriggerAttached) {
                    anim.cancel()
                    return@addUpdateListener
                }
                params.x = anim.animatedValue as Int
                safeUpdateLayout(view, params)
                repositionAuxiliaryWindows()
            }
            start()
        }
    }

    private fun currentWindowDimensionsPx(): Pair<Int, Int> {
        return when (controlStyle) {
            ControlStyle.SIDE_EDGE_BAR -> {
                // Comfortable 22dp invisible touch gutter while visible edge tab is a razor-slim 8-10dp.
                val w = (22 * density).roundToInt()
                val hDp = when (bubbleSize) {
                    BubbleSize.SMALL -> 56
                    BubbleSize.MEDIUM -> 72
                    BubbleSize.LARGE -> 90
                }
                w to (hDp * density).roundToInt()
            }

            ControlStyle.FLOATING_BUBBLE -> {
                val s = (bubbleSize.sizeDp * density).roundToInt()
                s to s
            }
        }
    }

    private fun dockedXForCurrentStyle(screenW: Int, winW: Int): Int {
        return when (controlStyle) {
            ControlStyle.SIDE_EDGE_BAR -> if (snappedToLeftEdge) 0 else (screenW - winW)
            ControlStyle.FLOATING_BUBBLE -> if (snappedToLeftEdge) edgeMarginPx else (screenW - winW - edgeMarginPx)
        }
    }

    private fun clampY(y: Int, winH: Int, screenH: Int): Int {
        val topMin = (44 * density).roundToInt()
        val bottomMax = (screenH - winH - (56 * density).roundToInt()).coerceAtLeast(topMin)
        return y.coerceIn(topMin, bottomMax)
    }

    private fun getScreenDimensions(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            @Suppress("DEPRECATION")
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            metrics.widthPixels to metrics.heightPixels
        }
    }

    private fun safeUpdateLayout(view: View, params: WindowManager.LayoutParams) {
        if (view.isAttachedToWindow) {
            runCatching { windowManager.updateViewLayout(view, params) }
        }
    }

    private fun safeRemoveView(view: View) {
        if (view.isAttachedToWindow) {
            runCatching { windowManager.removeViewImmediate(view) }
        }
    }

    private inner class TriggerTouchListener : View.OnTouchListener {
        private var initialX = 0
        private var initialY = 0
        private var downRawX = 0f
        private var downRawY = 0f
        private var isDragging = false
        private var isVerticalEdgeDrag = false
        private var panelTriggered = false

        private val longPressRunnable = Runnable {
            if (!isDragging && !panelTriggered && isTriggerAttached) {
                panelTriggered = true
                triggerView?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                val params = triggerParams ?: return@Runnable
                onOpenQuickPanel(
                    params.x,
                    params.y,
                    params.width,
                    snappedToLeftEdge,
                    controlStyle == ControlStyle.SIDE_EDGE_BAR
                )
            }
        }

        override fun onTouch(v: View, event: MotionEvent): Boolean {
            val params = triggerParams ?: return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    initialX = params.x
                    initialY = params.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    isDragging = false
                    isVerticalEdgeDrag = false
                    panelTriggered = false
                    v.alpha = 1.0f
                    mainHandler.postDelayed(longPressRunnable, longPressTimeoutMs)
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY

                    if (controlStyle == ControlStyle.SIDE_EDGE_BAR) {
                        if (panelTriggered) return true

                        // Pull inward from the docked edge -> slide open the Side Bar immediately!
                        val inwardPull = if (snappedToLeftEdge) dx else -dx
                        if (!isVerticalEdgeDrag && inwardPull >= swipeOpenThresholdPx && abs(dx) > abs(dy) * 1.15f) {
                            panelTriggered = true
                            mainHandler.removeCallbacks(longPressRunnable)
                            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            onOpenQuickPanel(
                                params.x,
                                params.y,
                                params.width,
                                snappedToLeftEdge,
                                true
                            )
                            return true
                        }

                        // Otherwise allow dragging vertically (or across screen to switch edges).
                        if (!isDragging && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                            isDragging = true
                            isVerticalEdgeDrag = abs(dy) >= abs(dx)
                            mainHandler.removeCallbacks(longPressRunnable)
                        }
                        if (isDragging) {
                            val (screenW, screenH) = getScreenDimensions()
                            val (winW, winH) = currentWindowDimensionsPx()
                            params.y = clampY(initialY + dy.roundToInt(), winH, screenH)
                            if (!isVerticalEdgeDrag) {
                                params.x = (initialX + dx.roundToInt()).coerceIn(0, screenW - winW)
                            }
                            safeUpdateLayout(v, params)
                            repositionAuxiliaryWindows()
                        }
                        return true
                    }

                    // Classic Floating Bubble drag behavior
                    if (!isDragging && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                        isDragging = true
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    if (isDragging) {
                        val (screenW, screenH) = getScreenDimensions()
                        val (winW, winH) = currentWindowDimensionsPx()
                        params.x = (initialX + dx.roundToInt()).coerceIn(0, screenW - winW)
                        params.y = clampY(initialY + dy.roundToInt(), winH, screenH)
                        safeUpdateLayout(v, params)
                        repositionAuxiliaryWindows()
                    }
                    return true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    v.alpha = if (visualState == BubbleVisualState.SCANNING) 1.0f else configuredOpacity
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        if (isDragging && !panelTriggered) {
                            snapToNearestEdge()
                        } else if (!panelTriggered) {
                            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            onTapBubble()
                        }
                    } else if (isDragging) {
                        snapToNearestEdge()
                    }
                    isDragging = false
                    isVerticalEdgeDrag = false
                    return true
                }
            }
            return false
        }
    }

    /**
     * Dual-mode Canvas view rendering either:
     * - a sleek flush-edge Side Bar handle (default, zero screen obstruction), or
     * - the classic circular Floating Bubble.
     */
    private class TriggerOverlayView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private var style: ControlStyle = ControlStyle.SIDE_EDGE_BAR
        private var currentSize: BubbleSize = BubbleSize.MEDIUM
        private var snappedLeft: Boolean = false
        private var currentState: BubbleVisualState = BubbleVisualState.IDLE
        private var sweepAngleStart: Float = 0f

        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x38000000
            style = Paint.Style.FILL
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f * density
            strokeCap = Paint.Cap.ROUND
            color = Color.WHITE
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.25f * density
            color = 0x66FFFFFF
        }
        private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xE6FFFFFF.toInt()
        }

        private val iconTranslate: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_bubble_translate)
        private val iconRestore: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_bubble_restore)
        private val iconPause: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_bubble_pause)
        private val arcBounds = RectF()
        private val pillRect = RectF()
        private val pillPath = Path()

        private var spinAnimator: ValueAnimator? = null

        fun updateConfig(style: ControlStyle, size: BubbleSize, snappedLeft: Boolean) {
            this.style = style
            this.currentSize = size
            this.snappedLeft = snappedLeft
            invalidate()
        }

        fun updateState(state: BubbleVisualState) {
            currentState = state
            if (state == BubbleVisualState.SCANNING) {
                startSpinning()
            } else {
                stopAnimations()
            }
            invalidate()
        }

        private fun startSpinning() {
            if (spinAnimator?.isRunning == true) return
            spinAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
                duration = 950L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    sweepAngleStart = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        fun stopAnimations() {
            spinAnimator?.cancel()
            spinAnimator = null
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val (startColor, endColor) = when (currentState) {
                BubbleVisualState.IDLE -> 0xE62563EB.toInt() to 0xE60F766E.toInt()
                BubbleVisualState.SCANNING -> 0xFF1D4ED8.toInt() to 0xFF06B6D4.toInt()
                BubbleVisualState.TRANSLATED -> 0xFF059669.toInt() to 0xFF10B981.toInt()
                BubbleVisualState.PAUSED -> 0xCC475569.toInt() to 0xCC334155.toInt()
            }

            if (style == ControlStyle.SIDE_EDGE_BAR) {
                drawSideEdgeHandle(canvas, w, h, startColor, endColor)
            } else {
                drawFloatingCircle(canvas, w, h, startColor, endColor)
            }
        }

        private fun drawSideEdgeHandle(
            canvas: Canvas,
            w: Float,
            h: Float,
            startColor: Int,
            endColor: Int
        ) {
            val tabW = when (currentSize) {
                BubbleSize.SMALL -> 7.5f * density
                BubbleSize.MEDIUM -> 9f * density
                BubbleSize.LARGE -> 11f * density
            }
            val vPad = 4f * density
            val corner = tabW

            if (snappedLeft) {
                pillRect.set(0f, vPad, tabW, h - vPad)
            } else {
                pillRect.set(w - tabW, vPad, w, h - vPad)
            }

            val radii = if (snappedLeft) {
                floatArrayOf(0f, 0f, corner, corner, corner, corner, 0f, 0f)
            } else {
                floatArrayOf(corner, corner, 0f, 0f, 0f, 0f, corner, corner)
            }

            fillPaint.shader = LinearGradient(
                pillRect.left, pillRect.top, pillRect.right, pillRect.bottom,
                startColor, endColor, Shader.TileMode.CLAMP
            )

            pillPath.reset()
            pillPath.addRoundRect(pillRect, radii, Path.Direction.CW)
            canvas.drawPath(pillPath, fillPaint)
            canvas.drawPath(pillPath, borderPaint)

            // Crisp minimal grip pill inside the edge tab (pulses vertically while scanning)
            val gripW = 2.2f * density
            val gripH = (pillRect.height() * 0.42f).coerceAtLeast(16f * density)
            val cx = pillRect.centerX()
            val cy = if (currentState == BubbleVisualState.SCANNING) {
                val shift = kotlin.math.sin(Math.toRadians(sweepAngleStart.toDouble())).toFloat() *
                    (pillRect.height() * 0.16f)
                pillRect.centerY() + shift
            } else {
                pillRect.centerY()
            }
            canvas.drawRoundRect(
                cx - gripW / 2f,
                cy - gripH / 2f,
                cx + gripW / 2f,
                cy + gripH / 2f,
                gripW,
                gripW,
                gripPaint
            )
        }

        private fun drawFloatingCircle(
            canvas: Canvas,
            w: Float,
            h: Float,
            startColor: Int,
            endColor: Int
        ) {
            val cx = w / 2f
            val cy = h / 2f
            val margin = 3f * density
            val radius = (minOf(w, h) / 2f) - margin
            if (radius <= 0f) return

            canvas.drawCircle(cx, cy + 2f * density, radius, shadowPaint)

            fillPaint.shader = LinearGradient(
                0f, 0f, w, h, startColor, endColor, Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, radius, fillPaint)
            canvas.drawCircle(cx, cy, radius - 0.75f * density, borderPaint)

            if (currentState == BubbleVisualState.SCANNING) {
                val inset = margin + 4f * density
                arcBounds.set(inset, inset, w - inset, h - inset)
                canvas.drawArc(arcBounds, sweepAngleStart, 110f, false, ringPaint)
            }

            val drawable = when (currentState) {
                BubbleVisualState.TRANSLATED -> iconRestore
                BubbleVisualState.PAUSED -> iconPause
                BubbleVisualState.IDLE, BubbleVisualState.SCANNING -> iconTranslate
            }
            if (drawable != null) {
                val iconPx = (currentSize.iconSizeDp * density).roundToInt()
                val left = (cx - iconPx / 2f).roundToInt()
                val top = (cy - iconPx / 2f).roundToInt()
                drawable.setBounds(left, top, left + iconPx, top + iconPx)
                drawable.draw(canvas)
            }
        }
    }
}
