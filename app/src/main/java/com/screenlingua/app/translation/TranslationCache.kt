package com.screenlingua.app.translation

import androidx.collection.LruCache

data class TranslationCacheKey(
    val sourceLanguage: String,
    val targetLanguage: String,
    val normalizedText: String
)

data class TargetTextCacheKey(
    val targetLanguage: String,
    val normalizedText: String
)

sealed interface FastCacheLookup {
    data class Translated(
        val sourceLanguage: String,
        val translatedText: String
    ) : FastCacheLookup

    /** Cached negative hit: text is already in target language or unchanged after translation. */
    data object Unchanged : FastCacheLookup
}

/**
 * Thread-safe two-level in-memory LRU cache designed for 60fps doom-scroll translation:
 * - [pairCache]: exact `(sourceLang, targetLang, text) -> translatedText`
 * - [fastTargetCache]: instant `(targetLang, text) -> Translated | Unchanged` so scroll frames
 *   relayout already-seen posts in < 1ms without re-running ML Kit Language ID or Translation.
 */
class TranslationCache(maxEntries: Int = DEFAULT_MAX_ENTRIES) {

    private val pairCache = LruCache<TranslationCacheKey, String>(maxEntries)
    private val fastTargetCache = LruCache<TargetTextCacheKey, FastCacheLookup>(maxEntries * 2)

    fun get(sourceLanguage: String, targetLanguage: String, text: String): String? {
        val norm = normalize(text)
        return pairCache[TranslationCacheKey(sourceLanguage, targetLanguage, norm)]
    }

    fun getFast(targetLanguage: String, text: String): FastCacheLookup? {
        val norm = normalize(text)
        return fastTargetCache[TargetTextCacheKey(targetLanguage, norm)]
    }

    fun put(sourceLanguage: String, targetLanguage: String, text: String, translatedText: String) {
        val norm = normalize(text)
        pairCache.put(TranslationCacheKey(sourceLanguage, targetLanguage, norm), translatedText)
        fastTargetCache.put(
            TargetTextCacheKey(targetLanguage, norm),
            FastCacheLookup.Translated(sourceLanguage, translatedText)
        )
    }

    fun putUnchanged(targetLanguage: String, text: String) {
        val norm = normalize(text)
        fastTargetCache.put(
            TargetTextCacheKey(targetLanguage, norm),
            FastCacheLookup.Unchanged
        )
    }

    fun clear() {
        pairCache.evictAll()
        fastTargetCache.evictAll()
    }

    fun size(): Int = pairCache.size()

    fun hitCount(): Int = pairCache.hitCount()

    fun missCount(): Int = pairCache.missCount()

    companion object {
        const val DEFAULT_MAX_ENTRIES = 3000

        private val WHITESPACE_REGEX = Regex("\\s+")

        fun normalize(text: String): String = text.trim().replace(WHITESPACE_REGEX, " ")
    }
}
