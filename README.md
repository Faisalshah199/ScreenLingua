# ScreenLingua

A standalone native Android app in Kotlin & Jetpack Compose (Material 3) that provides a system-wide, 100% on-device floating screen translator.

## Features

- **Slim Slide-Out Side Edge Bar (Default)**: Replaces intrusive on-screen floating buttons with a flush bezel edge tab (`8–10dp`). Tap once to toggle live translation, swipe inward (or long-press) to slide out the Edge Side Drawer, or drag vertically to reposition. Classic Floating Bubble mode remains available in Settings, plus an Android **Quick Settings Tile**.
- **Dual-Engine Live Doom-Scroll Translation**:
  - **Live Accessibility Engine (Smart Auto)**: ~18 Hz zero-flicker live text replacement on native apps using real-time `TYPE_VIEW_SCROLLED` pixel-delta shifting, `TYPE_WINDOW_CONTENT_CHANGED` relayout, and O(1) `TranslationCache` lookup.
  - **Live Scrolling OCR Engine (Comics, Memes, Images, Games, Facebook Lite)**: Zero-Bitmap-allocation `FrameScrollTracker` monitors `MediaProjection` frames (excluding ScreenLingua's own masks), shifts comic speech-bubble translations smoothly with your finger, clears stale boxes immediately on jumps/navigation, and auto-re-scans cleanly once scrolling settles.
- **100% Opaque Trusted Overlay (`TYPE_ACCESSIBILITY_OVERLAY`)**: Hosted via `ScreenLinguaAccessibilityService` so Android 12–16 renders solid 100% opaque masks with full native touch pass-through, RTL/Urdu directionality, non-overlapping boxes, and app-bar/logo chrome filtering across both Accessibility and OCR.
- **Extra Chrome-Plus Features**:
  - **Bilingual Compare Mode**: Displays the original text as a subtle single-line caption above each live translation.
  - **Always-Translate Apps**: Automatically enters Live Mode when opening chosen apps and clears cleanly on exit.
  - **Copy Translated Screen & Read Aloud (TTS)**: Copy all translated blocks to clipboard or listen via on-device `TextToSpeech` from the Slide-Out Side Drawer.
- **100% On-Device ML Kit & Two-Level LRU Cache**: Uses ML Kit Language Identification, Offline Translate, and Multi-script OCR (Latin, Chinese, Japanese, Korean, Devanagari) with a 3,000-entry positive & negative `LruCache`—zero cloud APIs or API keys.
- **One-Tap In-App Self-Updates (GitHub Releases)**: Built-in **Check for Updates / Update App** in Settings queries GitHub Releases, downloads updates in the background with live progress, verifies APK & SHA-256 integrity, and triggers Android's native installer directly via `FileProvider`.
- **Smart Behavior & Privacy**:
  - Persistent Foreground Service (`specialUse` + dynamic `mediaProjection` upgrade on Android 14+).
  - Real-time Accessibility connection verification with an inline Android 13–15 Restricted Settings helper.
  - App Exclusion List to automatically hide controls inside banking or sensitive apps.
  - Persistent user preferences via Jetpack DataStore.

## Build & Run

Requirements:
- Android Studio Ladybug+ / JDK 17+ (JDK 21 supported)
- Android SDK 35 (minSdk 26 / Android 8.0+)

```bash
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

Install on a connected device or emulator:
```bash
./gradlew installDebug
```
