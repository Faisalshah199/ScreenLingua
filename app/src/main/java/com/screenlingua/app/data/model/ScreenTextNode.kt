package com.screenlingua.app.data.model

import android.graphics.Rect

enum class CaptureSource {
    ACCESSIBILITY,
    OCR
}

data class ScreenTextNode(
    val originalText: String,
    val bounds: Rect,
    val source: CaptureSource,
    val sampledBackgroundColor: Int? = null,
    val sampledTextColor: Int? = null
)

data class TranslatedBlock(
    val originalText: String,
    val translatedText: String,
    val sourceLanguage: String,
    val targetLanguage: String,
    val bounds: Rect,
    val backgroundColor: Int,
    val textColor: Int,
    val drawSubtleBorder: Boolean = false
)
