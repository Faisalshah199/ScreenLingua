package com.screenlingua.app.translation

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.tasks.await

/**
 * Manages offline ML Kit translation models (querying installed packs, downloading, and deleting).
 */
class ModelManager {

    private val remoteModelManager: RemoteModelManager by lazy { RemoteModelManager.getInstance() }

    private val _downloadedLanguages = MutableStateFlow<Set<String>>(emptySet())
    val downloadedLanguages: StateFlow<Set<String>> = _downloadedLanguages.asStateFlow()

    private val _downloadingLanguages = MutableStateFlow<Set<String>>(emptySet())
    val downloadingLanguages: StateFlow<Set<String>> = _downloadingLanguages.asStateFlow()

    suspend fun refreshDownloadedModels(): Result<Set<String>> = runCatching {
        val models = remoteModelManager
            .getDownloadedModels(TranslateRemoteModel::class.java)
            .await()
        val codes = models.map { it.language }.toSet()
        _downloadedLanguages.value = codes
        codes
    }

    suspend fun isModelDownloaded(languageCode: String): Boolean {
        val current = _downloadedLanguages.value
        if (languageCode in current) return true
        val model = TranslateRemoteModel.Builder(languageCode).build()
        val downloaded = runCatching {
            remoteModelManager.isModelDownloaded(model).await()
        }.getOrDefault(false)
        if (downloaded) {
            _downloadedLanguages.update { it + languageCode }
        }
        return downloaded
    }

    suspend fun downloadModel(
        languageCode: String,
        requireWifi: Boolean = false
    ): Result<Unit> {
        if (languageCode in _downloadingLanguages.value) {
            return Result.success(Unit)
        }
        _downloadingLanguages.update { it + languageCode }
        return try {
            val model = TranslateRemoteModel.Builder(languageCode).build()
            val conditionsBuilder = DownloadConditions.Builder()
            if (requireWifi) {
                conditionsBuilder.requireWifi()
            }
            remoteModelManager.download(model, conditionsBuilder.build()).await()
            _downloadedLanguages.update { it + languageCode }
            Result.success(Unit)
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            _downloadingLanguages.update { it - languageCode }
        }
    }

    suspend fun deleteModel(languageCode: String): Result<Unit> {
        return try {
            val model = TranslateRemoteModel.Builder(languageCode).build()
            remoteModelManager.deleteDownloadedModel(model).await()
            _downloadedLanguages.update { it - languageCode }
            Result.success(Unit)
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Ensures both source and target models required for an offline translation pair exist locally.
     */
    suspend fun ensurePairReady(
        sourceLanguage: String,
        targetLanguage: String,
        requireWifi: Boolean = false
    ): Result<Unit> {
        val required = linkedSetOf(sourceLanguage, targetLanguage)
            .filter { it in TranslateLanguage.getAllLanguages() }
        for (code in required) {
            if (!isModelDownloaded(code)) {
                val result = downloadModel(code, requireWifi)
                if (result.isFailure) return result
            }
        }
        return Result.success(Unit)
    }
}
