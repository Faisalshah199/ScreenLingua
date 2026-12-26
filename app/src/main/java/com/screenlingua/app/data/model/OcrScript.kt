package com.screenlingua.app.data.model

enum class OcrScript(
    val label: String,
    val subtitle: String
) {
    LATIN("Latin", "English, Spanish, French, German, Vietnamese, etc."),
    CHINESE("Chinese", "Simplified & Traditional Chinese + Latin"),
    JAPANESE("Japanese", "Hiragana, Katakana, Kanji + Latin"),
    KOREAN("Korean", "Hangul + Latin"),
    DEVANAGARI("Devanagari", "Hindi, Marathi, Nepali, Sanskrit + Latin");

    companion object {
        fun fromName(name: String?): OcrScript =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: LATIN
    }
}
