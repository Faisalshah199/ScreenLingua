package com.screenlingua.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.mlkit.nl.translate.TranslateLanguage
import com.screenlingua.app.data.model.BubbleSize
import com.screenlingua.app.data.model.CaptureEngineMode
import com.screenlingua.app.data.model.ControlStyle
import com.screenlingua.app.data.model.OcrScript
import com.screenlingua.app.data.model.UserSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.screenLinguaDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "screenlingua_settings"
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val FLOATING_SERVICE_ENABLED = booleanPreferencesKey("floating_service_enabled")
        val TARGET_LANGUAGE_CODE = stringPreferencesKey("target_language_code")
        val CONTROL_STYLE = stringPreferencesKey("control_style")
        val CAPTURE_ENGINE_MODE = stringPreferencesKey("capture_engine_mode")
        val BUBBLE_OPACITY = floatPreferencesKey("bubble_opacity")
        val BUBBLE_SIZE = stringPreferencesKey("bubble_size")
        val AUTO_HIDE_ON_KEYBOARD = booleanPreferencesKey("auto_hide_on_keyboard")
        val LIVE_SCROLL_TRANSLATION = booleanPreferencesKey("live_scroll_translation")
        val BILINGUAL_MODE = booleanPreferencesKey("bilingual_mode")
        val SKIP_NAVIGATION_CHROME = booleanPreferencesKey("skip_navigation_chrome")
        val OCR_FALLBACK_ENABLED = booleanPreferencesKey("ocr_fallback_enabled")
        val OCR_SCRIPT = stringPreferencesKey("ocr_script")
        val WIFI_ONLY_MODEL_DOWNLOADS = booleanPreferencesKey("wifi_only_model_downloads")
        val EXCLUDED_PACKAGES = stringSetPreferencesKey("excluded_packages")
        val AUTO_TRANSLATE_PACKAGES = stringSetPreferencesKey("auto_translate_packages")
    }

    val settingsFlow: Flow<UserSettings> = context.screenLinguaDataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs ->
            UserSettings(
                floatingServiceEnabled = prefs[Keys.FLOATING_SERVICE_ENABLED] ?: false,
                targetLanguageCode = prefs[Keys.TARGET_LANGUAGE_CODE] ?: TranslateLanguage.ENGLISH,
                controlStyle = ControlStyle.fromName(prefs[Keys.CONTROL_STYLE]),
                captureEngineMode = CaptureEngineMode.fromName(prefs[Keys.CAPTURE_ENGINE_MODE]),
                bubbleOpacity = (prefs[Keys.BUBBLE_OPACITY] ?: 0.85f).coerceIn(0.15f, 1.0f),
                bubbleSize = BubbleSize.fromName(prefs[Keys.BUBBLE_SIZE]),
                autoHideOnKeyboard = prefs[Keys.AUTO_HIDE_ON_KEYBOARD] ?: true,
                liveScrollTranslation = prefs[Keys.LIVE_SCROLL_TRANSLATION] ?: true,
                bilingualMode = prefs[Keys.BILINGUAL_MODE] ?: false,
                skipNavigationChrome = prefs[Keys.SKIP_NAVIGATION_CHROME] ?: true,
                ocrFallbackEnabled = prefs[Keys.OCR_FALLBACK_ENABLED] ?: true,
                ocrScript = OcrScript.fromName(prefs[Keys.OCR_SCRIPT]),
                wifiOnlyModelDownloads = prefs[Keys.WIFI_ONLY_MODEL_DOWNLOADS] ?: false,
                excludedPackages = prefs[Keys.EXCLUDED_PACKAGES] ?: emptySet(),
                autoTranslatePackages = prefs[Keys.AUTO_TRANSLATE_PACKAGES] ?: emptySet()
            )
        }

    suspend fun setFloatingServiceEnabled(enabled: Boolean) {
        context.screenLinguaDataStore.edit { it[Keys.FLOATING_SERVICE_ENABLED] = enabled }
    }

    suspend fun setTargetLanguageCode(code: String) {
        context.screenLinguaDataStore.edit { it[Keys.TARGET_LANGUAGE_CODE] = code }
    }

    suspend fun setControlStyle(style: ControlStyle) {
        context.screenLinguaDataStore.edit { it[Keys.CONTROL_STYLE] = style.name }
    }

    suspend fun setCaptureEngineMode(mode: CaptureEngineMode) {
        context.screenLinguaDataStore.edit { it[Keys.CAPTURE_ENGINE_MODE] = mode.name }
    }

    suspend fun setBubbleOpacity(opacity: Float) {
        context.screenLinguaDataStore.edit {
            it[Keys.BUBBLE_OPACITY] = opacity.coerceIn(0.15f, 1.0f)
        }
    }

    suspend fun setBubbleSize(size: BubbleSize) {
        context.screenLinguaDataStore.edit { it[Keys.BUBBLE_SIZE] = size.name }
    }

    suspend fun setAutoHideOnKeyboard(enabled: Boolean) {
        context.screenLinguaDataStore.edit { it[Keys.AUTO_HIDE_ON_KEYBOARD] = enabled }
    }

    suspend fun setLiveScrollTranslation(enabled: Boolean) {
        context.screenLinguaDataStore.edit { it[Keys.LIVE_SCROLL_TRANSLATION] = enabled }
    }

    suspend fun setBilingualMode(enabled: Boolean) {
        context.screenLinguaDataStore.edit { it[Keys.BILINGUAL_MODE] = enabled }
    }

    suspend fun setSkipNavigationChrome(enabled: Boolean) {
        context.screenLinguaDataStore.edit { it[Keys.SKIP_NAVIGATION_CHROME] = enabled }
    }

    suspend fun setOcrFallbackEnabled(enabled: Boolean) {
        context.screenLinguaDataStore.edit { it[Keys.OCR_FALLBACK_ENABLED] = enabled }
    }

    suspend fun setOcrScript(script: OcrScript) {
        context.screenLinguaDataStore.edit { it[Keys.OCR_SCRIPT] = script.name }
    }

    suspend fun setWifiOnlyModelDownloads(enabled: Boolean) {
        context.screenLinguaDataStore.edit { it[Keys.WIFI_ONLY_MODEL_DOWNLOADS] = enabled }
    }

    suspend fun toggleExcludedPackage(packageName: String) {
        context.screenLinguaDataStore.edit { prefs ->
            val current = prefs[Keys.EXCLUDED_PACKAGES]?.toMutableSet() ?: mutableSetOf()
            if (!current.add(packageName)) {
                current.remove(packageName)
            } else {
                // An excluded app cannot simultaneously be in auto-translate list.
                val autoSet = prefs[Keys.AUTO_TRANSLATE_PACKAGES]?.toMutableSet()
                if (autoSet != null && autoSet.remove(packageName)) {
                    prefs[Keys.AUTO_TRANSLATE_PACKAGES] = autoSet
                }
            }
            prefs[Keys.EXCLUDED_PACKAGES] = current
        }
    }

    suspend fun setExcludedPackages(packages: Set<String>) {
        context.screenLinguaDataStore.edit { it[Keys.EXCLUDED_PACKAGES] = packages }
    }

    suspend fun toggleAutoTranslatePackage(packageName: String) {
        context.screenLinguaDataStore.edit { prefs ->
            val current = prefs[Keys.AUTO_TRANSLATE_PACKAGES]?.toMutableSet() ?: mutableSetOf()
            if (!current.add(packageName)) {
                current.remove(packageName)
            } else {
                // Adding an app to auto-translate removes it from exclusions.
                val excluded = prefs[Keys.EXCLUDED_PACKAGES]?.toMutableSet()
                if (excluded != null && excluded.remove(packageName)) {
                    prefs[Keys.EXCLUDED_PACKAGES] = excluded
                }
            }
            prefs[Keys.AUTO_TRANSLATE_PACKAGES] = current
        }
    }

    suspend fun setAutoTranslatePackages(packages: Set<String>) {
        context.screenLinguaDataStore.edit { it[Keys.AUTO_TRANSLATE_PACKAGES] = packages }
    }
}
