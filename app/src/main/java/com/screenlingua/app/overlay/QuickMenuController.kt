package com.screenlingua.app.overlay

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.screenlingua.app.data.model.CaptureEngineMode
import com.screenlingua.app.data.model.SupportedLanguages
import kotlin.math.roundToInt

/**
 * Slide-out Edge Side Drawer (for Side Bar mode) and floating quick-action menu (for Bubble mode).
 * Supports 1-tap Live Translation toggle, Smart Auto vs Live Comics/OCR engine switch, quick
 * target language chips, Bilingual Compare, Always-Translate-This-App, Copy, Read Aloud (TTS),
 * Pause/Resume, Settings, and Stop.
 */
class QuickMenuController(
    private val context: Context,
    private val windowManager: WindowManager
) {
    interface Listener {
        fun onTranslateOrRestore()
        fun onSelectCaptureEngine(mode: CaptureEngineMode)
        fun onTriggerOcrScan()
        fun onSelectTargetLanguage(languageCode: String)
        fun onToggleBilingualMode()
        fun onToggleAlwaysTranslateCurrentApp()
        fun onCopyTranslatedText()
        fun onToggleReadAloud()
        fun onTogglePause()
        fun onOpenSettings()
        fun onStopService()
    }

    data class MenuState(
        val currentTargetCode: String,
        val downloadedLanguageCodes: Set<String>,
        val captureEngineMode: CaptureEngineMode,
        val isAccessibilityLive: Boolean,
        val isOverlayActive: Boolean,
        val isLiveModeActive: Boolean,
        val isLiveOcrActive: Boolean,
        val isBilingualMode: Boolean,
        val isPaused: Boolean,
        val isSpeaking: Boolean,
        val hasTranslatedBlocks: Boolean,
        val foregroundAppName: String?,
        val isCurrentAppAutoTranslated: Boolean
    )

    private var rootBackdrop: View? = null
    private var isAttached: Boolean = false

    fun isShowing(): Boolean = isAttached

    fun show(
        anchorX: Int,
        anchorY: Int,
        anchorWidthPx: Int,
        snappedLeft: Boolean,
        slideFromEdge: Boolean,
        state: MenuState,
        listener: Listener
    ) {
        dismiss()

        val density = context.resources.displayMetrics.density
        val isDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

        val cardBgColor = if (isDark) 0xF7161E2B.toInt() else 0xF8FFFFFF.toInt()
        val cardBorderColor = if (isDark) 0x33FFFFFF else 0x1F0F172A
        val primaryTextColor = if (isDark) 0xFFF8FAFC.toInt() else 0xFF0F172A.toInt()
        val secondaryTextColor = if (isDark) 0xFF94A3B8.toInt() else 0xFF475569.toInt()
        val accentTextColor = if (isDark) 0xFF5EEAD4.toInt() else 0xFF0F766E.toInt()
        val warningTextColor = if (isDark) 0xFFFBBF24.toInt() else 0xFFB45309.toInt()
        val dividerColor = if (isDark) 0x22FFFFFF else 0x1A0F172A
        val chipSelectedBg = 0xFF1D4ED8.toInt()
        val chipUnselectedBg = if (isDark) 0xFF263042.toInt() else 0xFFF1F5F9.toInt()
        val dangerColor = if (isDark) 0xFFF87171.toInt() else 0xFFDC2626.toInt()

        val cardWidthPx = (268 * density).roundToInt()
        val (screenW, screenH) = getScreenDimensions()

        val cardContent = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (14 * density).roundToInt()
            setPadding(pad, pad, pad, (12 * density).roundToInt())
            isClickable = true
        }

        // Header & real-time engine status
        val statusLabel = when {
            state.isPaused -> "Paused"
            state.isLiveOcrActive -> "Live Comics/OCR"
            state.isLiveModeActive -> "Live Text"
            state.isOverlayActive -> "Translated"
            else -> "Ready"
        }
        val targetName = SupportedLanguages.displayNameFor(state.currentTargetCode)
        cardContent.addView(TextView(context).apply {
            text = "ScreenLingua • $statusLabel"
            setTextColor(primaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        })
        cardContent.addView(TextView(context).apply {
            val opacityNote = if (state.isAccessibilityLive) {
                "100% opaque trusted overlay"
            } else {
                "Enable Accessibility for 100% opaque masks"
            }
            text = "Target: $targetName • $opacityNote"
            setTextColor(if (state.isAccessibilityLive) secondaryTextColor else warningTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, (2 * density).roundToInt(), 0, (10 * density).roundToInt())
        })

        // Primary big CTA button (Start Live / Stop & Original)
        val isActive = state.isLiveModeActive || state.isOverlayActive
        val ctaButton = TextView(context).apply {
            text = if (isActive) "✕  Stop & Show Original" else "⚡  Start Live Translation"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            val vPad = (10 * density).roundToInt()
            setPadding((12 * density).roundToInt(), vPad, (12 * density).roundToInt(), vPad)
            background = GradientDrawable().apply {
                setColor(if (isActive) 0xFF0F766E.toInt() else 0xFF2563EB.toInt())
                cornerRadius = 14f * density
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (10 * density).roundToInt()
            }
            setOnClickListener {
                dismiss()
                listener.onTranslateOrRestore()
            }
        }
        cardContent.addView(ctaButton)

        // Engine Mode Switch: Smart Auto vs Live Comics / OCR
        val modeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (10 * density).roundToInt()
            }
        }
        for ((index, mode) in CaptureEngineMode.entries.withIndex()) {
            val selected = state.captureEngineMode == mode
            val pill = TextView(context).apply {
                text = mode.shortLabel
                gravity = Gravity.CENTER
                setTextColor(if (selected) Color.WHITE else primaryTextColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.create(
                    Typeface.SANS_SERIF,
                    if (selected) Typeface.BOLD else Typeface.NORMAL
                )
                val vPad = (7 * density).roundToInt()
                setPadding((6 * density).roundToInt(), vPad, (6 * density).roundToInt(), vPad)
                background = GradientDrawable().apply {
                    setColor(if (selected) 0xFF0F766E.toInt() else chipUnselectedBg)
                    cornerRadius = 12f * density
                }
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (index == 0) marginEnd = (6 * density).roundToInt()
                }
                setOnClickListener {
                    dismiss()
                    listener.onSelectCaptureEngine(mode)
                }
            }
            modeRow.addView(pill)
        }
        cardContent.addView(modeRow)

        // Quick target language switcher chips
        val quickCodes = buildQuickLanguageList(state.currentTargetCode, state.downloadedLanguageCodes)
        val chipRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        for (code in quickCodes) {
            val isSelected = code == state.currentTargetCode
            val chip = TextView(context).apply {
                text = SupportedLanguages.displayNameFor(code)
                setTextColor(if (isSelected) Color.WHITE else primaryTextColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.create(
                    Typeface.SANS_SERIF,
                    if (isSelected) Typeface.BOLD else Typeface.NORMAL
                )
                val hPad = (10 * density).roundToInt()
                val vPad = (6 * density).roundToInt()
                setPadding(hPad, vPad, hPad, vPad)
                background = GradientDrawable().apply {
                    setColor(if (isSelected) chipSelectedBg else chipUnselectedBg)
                    cornerRadius = 14f * density
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = (6 * density).roundToInt()
                }
                setOnClickListener {
                    dismiss()
                    listener.onSelectTargetLanguage(code)
                }
            }
            chipRow.addView(chip)
        }
        cardContent.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipRow)
            setPadding(0, 0, 0, (10 * density).roundToInt())
        })

        cardContent.addView(createDivider(dividerColor, density))

        // Feature toggles & utilities
        cardContent.addView(
            createMenuItem(
                label = if (state.isBilingualMode) {
                    "⇄  Bilingual Compare: ON"
                } else {
                    "⇄  Bilingual Compare: OFF"
                },
                textColor = if (state.isBilingualMode) accentTextColor else primaryTextColor,
                density = density
            ) {
                dismiss()
                listener.onToggleBilingualMode()
            }
        )

        if (!state.foregroundAppName.isNullOrBlank()) {
            val shortApp = state.foregroundAppName.take(18)
            cardContent.addView(
                createMenuItem(
                    label = if (state.isCurrentAppAutoTranslated) {
                        "★  Always translate $shortApp: ON"
                    } else {
                        "☆  Always translate $shortApp"
                    },
                    textColor = if (state.isCurrentAppAutoTranslated) accentTextColor else primaryTextColor,
                    density = density
                ) {
                    dismiss()
                    listener.onToggleAlwaysTranslateCurrentApp()
                }
            )
        }

        if (state.hasTranslatedBlocks) {
            cardContent.addView(
                createMenuItem(
                    label = "📋  Copy Translated Screen",
                    textColor = primaryTextColor,
                    density = density
                ) {
                    dismiss()
                    listener.onCopyTranslatedText()
                }
            )
            cardContent.addView(
                createMenuItem(
                    label = if (state.isSpeaking) {
                        "⏹  Stop Reading Aloud"
                    } else {
                        "🔊  Read Screen Aloud"
                    },
                    textColor = if (state.isSpeaking) accentTextColor else primaryTextColor,
                    density = density
                ) {
                    dismiss()
                    listener.onToggleReadAloud()
                }
            )
        }

        cardContent.addView(
            createMenuItem(
                label = "📷  One-Shot OCR Snapshot",
                textColor = primaryTextColor,
                density = density
            ) {
                dismiss()
                listener.onTriggerOcrScan()
            }
        )

        cardContent.addView(createDivider(dividerColor, density))

        cardContent.addView(
            createMenuItem(
                label = if (state.isPaused) "▶  Resume Translator" else "⏸  Pause Translator",
                textColor = primaryTextColor,
                density = density
            ) {
                dismiss()
                listener.onTogglePause()
            }
        )

        cardContent.addView(
            createMenuItem(
                label = "⚙  Settings & Permissions",
                textColor = primaryTextColor,
                density = density
            ) {
                dismiss()
                listener.onOpenSettings()
            }
        )

        cardContent.addView(
            createMenuItem(
                label = "⏻  Turn Off Service",
                textColor = dangerColor,
                density = density,
                bold = true
            ) {
                dismiss()
                listener.onStopService()
            }
        )

        val cornerR = 22f * density
        val card = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            background = GradientDrawable().apply {
                setColor(cardBgColor)
                if (slideFromEdge) {
                    cornerRadii = if (snappedLeft) {
                        floatArrayOf(0f, 0f, cornerR, cornerR, cornerR, cornerR, 0f, 0f)
                    } else {
                        floatArrayOf(cornerR, cornerR, 0f, 0f, 0f, 0f, cornerR, cornerR)
                    }
                } else {
                    cornerRadius = cornerR
                }
                setStroke((1 * density).roundToInt(), cardBorderColor)
            }
            elevation = 14f * density
            addView(cardContent)
        }

        val maxCardHeight = (screenH * 0.80f).roundToInt()
        card.measure(
            View.MeasureSpec.makeMeasureSpec(cardWidthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(maxCardHeight, View.MeasureSpec.AT_MOST)
        )
        val measuredHeight = card.measuredHeight.coerceAtMost(maxCardHeight)
        val marginPx = (12 * density).roundToInt()

        val cardX = if (slideFromEdge) {
            if (snappedLeft) 0 else (screenW - cardWidthPx)
        } else {
            if (snappedLeft) {
                (anchorX + anchorWidthPx + marginPx).coerceAtMost(screenW - cardWidthPx - marginPx)
            } else {
                (anchorX - cardWidthPx - marginPx).coerceAtLeast(marginPx)
            }
        }
        val cardY = (anchorY - measuredHeight / 3)
            .coerceIn(
                (48 * density).roundToInt(),
                (screenH - measuredHeight - (56 * density).roundToInt()).coerceAtLeast(48)
            )

        val backdrop = FrameLayout(context).apply {
            setBackgroundColor(0x36000000)
            setOnClickListener { dismiss() }
            addView(
                card,
                FrameLayout.LayoutParams(cardWidthPx, measuredHeight).apply {
                    gravity = Gravity.TOP or Gravity.START
                    leftMargin = cardX
                    topMargin = cardY
                }
            )
        }

        // Slide smoothly out from the screen edge when opened from the Side Bar!
        if (slideFromEdge) {
            card.translationX = if (snappedLeft) -cardWidthPx.toFloat() else cardWidthPx.toFloat()
            card.animate()
                .translationX(0f)
                .setDuration(200L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        rootBackdrop = backdrop
        runCatching {
            windowManager.addView(backdrop, params)
            isAttached = true
        }
    }

    fun dismiss() {
        if (isAttached) {
            rootBackdrop?.let { view ->
                if (view.isAttachedToWindow) {
                    runCatching { windowManager.removeViewImmediate(view) }
                }
            }
            isAttached = false
        }
        rootBackdrop = null
    }

    private fun buildQuickLanguageList(
        currentTargetCode: String,
        downloadedLanguageCodes: Set<String>
    ): List<String> {
        val result = LinkedHashSet<String>()
        result.add(currentTargetCode)
        downloadedLanguageCodes.sorted().forEach { result.add(it) }
        val defaults = listOf("en", "ur", "ar", "es", "fr", "de", "ja", "ko", "zh", "hi")
        for (code in defaults) {
            if (result.size >= 8) break
            result.add(code)
        }
        return result.toList()
    }

    private fun createMenuItem(
        label: String,
        textColor: Int,
        density: Float,
        bold: Boolean = false,
        onClick: () -> Unit
    ): TextView {
        return TextView(context).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create(
                Typeface.SANS_SERIF,
                if (bold) Typeface.BOLD else Typeface.NORMAL
            )
            val vPad = (8.5f * density).roundToInt()
            val hPad = (4 * density).roundToInt()
            setPadding(hPad, vPad, hPad, vPad)
            setOnClickListener { onClick() }
        }
    }

    private fun createDivider(color: Int, density: Float): View {
        return View(context).apply {
            setBackgroundColor(color)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (1 * density).roundToInt().coerceAtLeast(1)
            ).apply {
                topMargin = (2 * density).roundToInt()
                bottomMargin = (2 * density).roundToInt()
            }
        }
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
}
