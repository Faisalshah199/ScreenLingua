package com.screenlingua.app.data.model

import com.google.mlkit.nl.translate.TranslateLanguage

enum class ControlStyle(val label: String, val subtitle: String) {
    SIDE_EDGE_BAR("Side Bar", "Slim slide-out handle docked on the screen edge"),
    FLOATING_BUBBLE("Floating Bubble", "Classic draggable round button");

    companion object {
        fun fromName(raw: String?): ControlStyle =
            entries.firstOrNull { it.name == raw } ?: SIDE_EDGE_BAR
    }
}

enum class CaptureEngineMode(val label: String, val shortLabel: String) {
    AUTO_SMART("Smart Auto (Text + Comics Fallback)", "Smart Auto"),
    LIVE_OCR_COMICS("Live Comics & Images (Continuous OCR)", "Comics / OCR");

    companion object {
        fun fromName(raw: String?): CaptureEngineMode =
            entries.firstOrNull { it.name == raw } ?: AUTO_SMART
    }
}

data class UserSettings(
    val floatingServiceEnabled: Boolean = false,
    val targetLanguageCode: String = TranslateLanguage.ENGLISH,
    val controlStyle: ControlStyle = ControlStyle.SIDE_EDGE_BAR,
    val captureEngineMode: CaptureEngineMode = CaptureEngineMode.AUTO_SMART,
    val bubbleOpacity: Float = 0.85f,
    val bubbleSize: BubbleSize = BubbleSize.MEDIUM,
    val autoHideOnKeyboard: Boolean = true,
    /**
     * When true (default), activating translation enters live mode: translated blocks track
     * scrolling in real time (both Accessibility feeds and Live OCR comics/images).
     */
    val liveScrollTranslation: Boolean = true,
    /**
     * When true, renders a subtle original-text caption above the translated text instead of
     * pure replacement—ideal for learning languages or verifying names/slang.
     */
    val bilingualMode: Boolean = false,
    /**
     * When true (default), avoids overwriting top app headers/logos and bottom navigation tabs.
     */
    val skipNavigationChrome: Boolean = true,
    val ocrFallbackEnabled: Boolean = true,
    val ocrScript: OcrScript = OcrScript.LATIN,
    val wifiOnlyModelDownloads: Boolean = false,
    val excludedPackages: Set<String> = emptySet(),
    /**
     * Apps remembered for automatic live translation on open (like Chrome's "Always translate this site").
     */
    val autoTranslatePackages: Set<String> = emptySet()
)

data class InstalledAppInfo(
    val packageName: String,
    val appName: String
)
