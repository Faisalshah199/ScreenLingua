package com.screenlingua.app.translation

import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentificationOptions
import com.google.mlkit.nl.languageid.LanguageIdentifier
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.screenlingua.app.capture.ColorSampler
import com.screenlingua.app.capture.SampledColors
import com.screenlingua.app.data.model.ScreenTextNode
import com.screenlingua.app.data.model.SupportedLanguages
import com.screenlingua.app.data.model.TranslatedBlock
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.tasks.await
import java.util.concurrent.ConcurrentHashMap

data class ScreenTranslationResult(
    val blocks: List<TranslatedBlock>,
    val detectedSourceLanguage: String?,
    val cacheHits: Int,
    val totalProcessed: Int,
    val errorMessage: String? = null
)

data class CachedPartition(
    val cachedBlocks: List<TranslatedBlock>,
    val uncachedNodes: List<ScreenTextNode>
)

/**
 * Coordinates on-device ML Kit language identification, O(1) positive & negative LRU cache lookup,
 * model verification, and concurrent offline translation across visible screen text blocks.
 */
class TranslationEngine(
    private val modelManager: ModelManager,
    private val cache: TranslationCache
) {
    private val languageIdentifier: LanguageIdentifier by lazy {
        LanguageIdentification.getClient(
            LanguageIdentificationOptions.Builder()
                .setConfidenceThreshold(0.45f)
                .build()
        )
    }

    private val translators = ConcurrentHashMap<Pair<String, String>, Translator>()
    private val translatorMutex = Mutex()
    private val inferenceConcurrency = Semaphore(permits = 4)

    /**
     * Zero-ML-Kit fast path used on every scroll frame (< 1ms):
     * partitions currently visible nodes into immediately renderable cached blocks
     * (at their brand-new screen bounds) and brand-new uncached nodes needing ML Kit translation.
     */
    fun partitionCached(
        nodes: List<ScreenTextNode>,
        targetLanguageCode: String,
        appSurfaceColors: SampledColors
    ): CachedPartition {
        val cachedBlocks = ArrayList<TranslatedBlock>(nodes.size)
        val uncachedNodes = ArrayList<ScreenTextNode>()

        for (node in nodes) {
            if (!TextFilter.isTranslatableText(node.originalText)) continue
            when (val hit = cache.getFast(targetLanguageCode, node.originalText)) {
                is FastCacheLookup.Translated -> {
                    val bgColor = node.sampledBackgroundColor ?: appSurfaceColors.backgroundColor
                    val fgColor = node.sampledTextColor ?: appSurfaceColors.textColor
                    cachedBlocks.add(
                        TranslatedBlock(
                            originalText = node.originalText,
                            translatedText = hit.translatedText,
                            sourceLanguage = hit.sourceLanguage,
                            targetLanguage = targetLanguageCode,
                            bounds = node.bounds,
                            backgroundColor = bgColor,
                            textColor = fgColor,
                            drawSubtleBorder = false
                        )
                    )
                }

                FastCacheLookup.Unchanged -> {
                    // Already confirmed as same-language or unchanged; skip immediately.
                }

                null -> {
                    uncachedNodes.add(node)
                }
            }
        }
        return CachedPartition(cachedBlocks = cachedBlocks, uncachedNodes = uncachedNodes)
    }

    suspend fun translateScreenNodes(
        nodes: List<ScreenTextNode>,
        targetLanguageCode: String,
        requireWifiForMissingModels: Boolean,
        isDarkThemeFallback: Boolean,
        appSurfaceColors: SampledColors = ColorSampler.defaultColors(isDarkThemeFallback),
        hintDominantSourceLang: String? = null,
        onProgressMessage: (String) -> Unit = {}
    ): ScreenTranslationResult {
        val translatableNodes = nodes.filter { TextFilter.isTranslatableText(it.originalText) }
        if (translatableNodes.isEmpty()) {
            return ScreenTranslationResult(
                blocks = emptyList(),
                detectedSourceLanguage = hintDominantSourceLang,
                cacheHits = 0,
                totalProcessed = 0
            )
        }

        // Resolve already-cached entries first in O(1).
        val partition = partitionCached(
            nodes = translatableNodes,
            targetLanguageCode = targetLanguageCode,
            appSurfaceColors = appSurfaceColors
        )

        if (partition.uncachedNodes.isEmpty()) {
            return ScreenTranslationResult(
                blocks = partition.cachedBlocks,
                detectedSourceLanguage = partition.cachedBlocks.firstOrNull()?.sourceLanguage
                    ?: hintDominantSourceLang,
                cacheHits = partition.cachedBlocks.size,
                totalProcessed = translatableNodes.size
            )
        }

        val dominantSourceLang = detectDominantLanguage(
            nodes = partition.uncachedNodes,
            targetLanguageCode = targetLanguageCode
        ) ?: hintDominantSourceLang

        val resolvedNodes = coroutineScope {
            partition.uncachedNodes.map { node ->
                async {
                    val detected = if (node.originalText.length >= 10) {
                        identifySupportedLanguage(node.originalText)
                    } else {
                        null
                    }
                    val sourceLang = detected ?: dominantSourceLang
                    node to sourceLang
                }
            }.awaitAll()
        }

        val candidates = ArrayList<Pair<ScreenTextNode, String>>(resolvedNodes.size)
        for ((node, src) in resolvedNodes) {
            if (src == null) continue
            if (src == targetLanguageCode) {
                cache.putUnchanged(targetLanguageCode, node.originalText)
            } else {
                candidates.add(node to src)
            }
        }

        if (candidates.isEmpty()) {
            return ScreenTranslationResult(
                blocks = partition.cachedBlocks,
                detectedSourceLanguage = dominantSourceLang,
                cacheHits = partition.cachedBlocks.size,
                totalProcessed = translatableNodes.size
            )
        }

        val neededSources = candidates.map { it.second }.distinct()
        for (sourceLang in neededSources) {
            val sourceReady = modelManager.isModelDownloaded(sourceLang)
            val targetReady = modelManager.isModelDownloaded(targetLanguageCode)
            if (!sourceReady || !targetReady) {
                val missingName = if (!targetReady) {
                    SupportedLanguages.displayNameFor(targetLanguageCode)
                } else {
                    SupportedLanguages.displayNameFor(sourceLang)
                }
                onProgressMessage("Downloading $missingName model…")
                val downloadResult = modelManager.ensurePairReady(
                    sourceLanguage = sourceLang,
                    targetLanguage = targetLanguageCode,
                    requireWifi = requireWifiForMissingModels
                )
                if (downloadResult.isFailure) {
                    return ScreenTranslationResult(
                        blocks = partition.cachedBlocks,
                        detectedSourceLanguage = dominantSourceLang,
                        cacheHits = partition.cachedBlocks.size,
                        totalProcessed = candidates.size,
                        errorMessage = "Could not download $missingName offline model. Check your connection or download it in Settings."
                    )
                }
            }
        }

        var extraCacheHits = 0
        val freshlyTranslated = coroutineScope {
            candidates.map { (node, sourceLang) ->
                async {
                    val cached = cache.get(sourceLang, targetLanguageCode, node.originalText)
                    val translated = if (cached != null) {
                        extraCacheHits++
                        cached
                    } else {
                        inferenceConcurrency.withPermit {
                            val translator = getOrCreateTranslator(sourceLang, targetLanguageCode)
                            runCatching { translator.translate(node.originalText).await() }
                                .getOrNull()
                        }
                    } ?: return@async null

                    val trimmedResult = translated.trim()
                    if (trimmedResult.isEmpty() ||
                        trimmedResult.equals(node.originalText.trim(), ignoreCase = true)
                    ) {
                        cache.putUnchanged(targetLanguageCode, node.originalText)
                        return@async null
                    }

                    cache.put(sourceLang, targetLanguageCode, node.originalText, trimmedResult)

                    val bgColor = node.sampledBackgroundColor ?: appSurfaceColors.backgroundColor
                    val fgColor = node.sampledTextColor ?: appSurfaceColors.textColor

                    TranslatedBlock(
                        originalText = node.originalText,
                        translatedText = trimmedResult,
                        sourceLanguage = sourceLang,
                        targetLanguage = targetLanguageCode,
                        bounds = node.bounds,
                        backgroundColor = bgColor,
                        textColor = fgColor,
                        drawSubtleBorder = false
                    )
                }
            }.awaitAll().filterNotNull()
        }

        return ScreenTranslationResult(
            blocks = partition.cachedBlocks + freshlyTranslated,
            detectedSourceLanguage = dominantSourceLang ?: neededSources.firstOrNull(),
            cacheHits = partition.cachedBlocks.size + extraCacheHits,
            totalProcessed = translatableNodes.size
        )
    }

    private suspend fun detectDominantLanguage(
        nodes: List<ScreenTextNode>,
        targetLanguageCode: String
    ): String? {
        val sampleNodes = nodes
            .sortedByDescending { it.originalText.length }
            .take(10)

        val votes = mutableMapOf<String, Int>()
        for (node in sampleNodes) {
            val lang = identifySupportedLanguage(node.originalText)
            if (lang != null) {
                val weight = node.originalText.length.coerceAtMost(80)
                votes[lang] = (votes[lang] ?: 0) + weight
            }
        }

        val foreignWinner = votes
            .filterKeys { it != targetLanguageCode }
            .maxByOrNull { it.value }
            ?.key
        if (foreignWinner != null) return foreignWinner

        val combinedSample = sampleNodes
            .take(8)
            .joinToString(separator = ". ") { it.originalText }
        val combinedDetected = identifySupportedLanguage(combinedSample)
        if (combinedDetected != null && combinedDetected != targetLanguageCode) {
            return combinedDetected
        }

        return votes.maxByOrNull { it.value }?.key ?: combinedDetected
    }

    private suspend fun identifySupportedLanguage(text: String): String? {
        val rawTag = runCatching { languageIdentifier.identifyLanguage(text).await() }
            .getOrNull() ?: return null
        if (rawTag == LanguageIdentifier.UNDETERMINED_LANGUAGE_TAG) return null
        return mapToTranslateLanguage(rawTag)
    }

    private suspend fun getOrCreateTranslator(sourceLang: String, targetLang: String): Translator {
        val key = sourceLang to targetLang
        translators[key]?.let { return it }
        return translatorMutex.withLock {
            translators.getOrPut(key) {
                val options = TranslatorOptions.Builder()
                    .setSourceLanguage(sourceLang)
                    .setTargetLanguage(targetLang)
                    .build()
                Translation.getClient(options)
            }
        }
    }

    fun releaseTranslators() {
        val snapshot = translators.values.toList()
        translators.clear()
        snapshot.forEach { translator ->
            runCatching { translator.close() }
        }
    }

    companion object {
        fun mapToTranslateLanguage(bcp47Tag: String): String? {
            TranslateLanguage.fromLanguageTag(bcp47Tag)?.let { return it }
            val primarySubtag = bcp47Tag.substringBefore('-').lowercase()
            return TranslateLanguage.fromLanguageTag(primarySubtag)
        }
    }
}

/**
 * Pure Kotlin heuristics determining whether a screen string merits translation.
 */
object TextFilter {

    private val HAS_LETTER_REGEX = Regex("\\p{L}")
    private val URL_OR_HANDLE_REGEX = Regex("^(https?://\\S+|www\\.\\S+|@\\S+|#\\S+)$", RegexOption.IGNORE_CASE)
    private val TIME_OR_NUMERIC_CODE_REGEX = Regex("^[\\d\\s.,:%$€£¥₹₩+-/()•·|]+$")
    private val COMPACT_COUNTER_OR_TIME_REGEX = Regex(
        "^\\d+(?:[.,]\\d+)?\\s?(s|sec|m|min|h|hr|hrs|d|w|mo|y|yr|k|b|views?)\\.?$",
        RegexOption.IGNORE_CASE
    )

    fun isTranslatableText(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val trimmed = raw.trim()
        if (trimmed.length < 2) {
            return trimmed.length == 1 && isIdeographicOrSyllabic(trimmed[0])
        }
        if (trimmed.length > 2500) return false
        if (TIME_OR_NUMERIC_CODE_REGEX.matches(trimmed)) return false
        if (COMPACT_COUNTER_OR_TIME_REGEX.matches(trimmed)) return false
        if (URL_OR_HANDLE_REGEX.matches(trimmed)) return false
        return HAS_LETTER_REGEX.containsMatchIn(trimmed)
    }

    private fun isIdeographicOrSyllabic(ch: Char): Boolean {
        val block = Character.UnicodeBlock.of(ch)
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
            block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
            block == Character.UnicodeBlock.HIRAGANA ||
            block == Character.UnicodeBlock.KATAKANA ||
            block == Character.UnicodeBlock.HANGUL_SYLLABLES ||
            block == Character.UnicodeBlock.THAI ||
            block == Character.UnicodeBlock.ARABIC ||
            block == Character.UnicodeBlock.DEVANAGARI
    }
}
