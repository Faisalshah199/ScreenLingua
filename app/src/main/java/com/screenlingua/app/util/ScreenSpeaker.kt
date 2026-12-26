package com.screenlingua.app.util

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID

/**
 * Lightweight on-device Text-to-Speech helper allowing ScreenLingua to read translated
 * screen content aloud in the selected target language.
 */
class ScreenSpeaker(private val context: Context) {

    private var tts: TextToSpeech? = null
    private var isInitialized: Boolean = false
    private var pendingText: String? = null
    private var pendingLangCode: String? = null

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    fun speak(text: String, languageCode: String) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return

        if (tts == null) {
            pendingText = cleaned
            pendingLangCode = languageCode
            tts = TextToSpeech(context.applicationContext) { status ->
                isInitialized = (status == TextToSpeech.SUCCESS)
                if (isInitialized) {
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            _isSpeaking.value = true
                        }

                        override fun onDone(utteranceId: String?) {
                            _isSpeaking.value = false
                        }

                        @Deprecated("Deprecated in Android API")
                        override fun onError(utteranceId: String?) {
                            _isSpeaking.value = false
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            _isSpeaking.value = false
                        }
                    })
                    val queued = pendingText
                    val queuedLang = pendingLangCode
                    pendingText = null
                    pendingLangCode = null
                    if (queued != null && queuedLang != null) {
                        speakInternal(queued, queuedLang)
                    }
                } else {
                    _isSpeaking.value = false
                }
            }
        } else if (isInitialized) {
            speakInternal(cleaned, languageCode)
        } else {
            pendingText = cleaned
            pendingLangCode = languageCode
        }
    }

    fun stop() {
        pendingText = null
        pendingLangCode = null
        runCatching { tts?.stop() }
        _isSpeaking.value = false
    }

    fun shutdown() {
        stop()
        runCatching { tts?.shutdown() }
        tts = null
        isInitialized = false
    }

    private fun speakInternal(text: String, languageCode: String) {
        val engine = tts ?: return
        val locale = Locale.forLanguageTag(languageCode)
        val availability = engine.isLanguageAvailable(locale)
        if (availability >= TextToSpeech.LANG_AVAILABLE) {
            engine.language = locale
        }
        val capped = if (text.length > 3500) text.take(3500) else text
        _isSpeaking.value = true
        engine.speak(capped, TextToSpeech.QUEUE_FLUSH, null, UUID.randomUUID().toString())
    }
}
