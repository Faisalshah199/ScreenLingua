package com.screenlingua.app.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class TranslatorRuntimeStatus(
    val isServiceRunning: Boolean = false,
    val isOverlayActive: Boolean = false,
    val isLiveModeActive: Boolean = false,
    val isLiveOcrActive: Boolean = false,
    val isScanning: Boolean = false,
    val isPaused: Boolean = false,
    val isSpeaking: Boolean = false,
    val isMediaProjectionReady: Boolean = false,
    val lastTranslatedCount: Int = 0
)

/**
 * Live runtime status shared between [FloatingTranslatorService] and the Compose UI.
 */
object ServiceRuntimeState {

    private val _status = MutableStateFlow(TranslatorRuntimeStatus())
    val status: StateFlow<TranslatorRuntimeStatus> = _status.asStateFlow()

    fun update(transform: (TranslatorRuntimeStatus) -> TranslatorRuntimeStatus) {
        _status.update(transform)
    }

    fun reset() {
        _status.value = TranslatorRuntimeStatus()
    }
}
