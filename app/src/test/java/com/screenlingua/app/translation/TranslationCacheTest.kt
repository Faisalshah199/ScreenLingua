package com.screenlingua.app.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TranslationCacheTest {

    @Test
    fun normalizesWhitespaceAcrossLookups() {
        val cache = TranslationCache(maxEntries = 10)
        cache.put("ja", "en", "  こんにちは   世界 ", "Hello world")

        assertEquals("Hello world", cache.get("ja", "en", "こんにちは 世界"))
        assertEquals(1, cache.hitCount())
    }

    @Test
    fun separatesEntriesByLanguagePair() {
        val cache = TranslationCache(maxEntries = 10)
        cache.put("fr", "en", "Bonjour", "Hello")
        cache.put("fr", "es", "Bonjour", "Hola")

        assertEquals("Hello", cache.get("fr", "en", "Bonjour"))
        assertEquals("Hola", cache.get("fr", "es", "Bonjour"))
        assertNull(cache.get("de", "en", "Bonjour"))
    }

    @Test
    fun evictsLeastRecentlyUsedEntries() {
        val cache = TranslationCache(maxEntries = 2)
        cache.put("es", "en", "uno", "one")
        cache.put("es", "en", "dos", "two")
        // Touch "uno" so "dos" becomes least recently used.
        assertEquals("one", cache.get("es", "en", "uno"))

        cache.put("es", "en", "tres", "three")

        assertEquals("one", cache.get("es", "en", "uno"))
        assertNull(cache.get("es", "en", "dos"))
        assertEquals("three", cache.get("es", "en", "tres"))
    }

    @Test
    fun fastCacheResolvesTranslatedAndUnchangedEntriesInO1() {
        val cache = TranslationCache(maxEntries = 10)
        cache.put("en", "ur", "  Hello   world ", "ہیلو ورلڈ")
        cache.putUnchanged("ur", "  پاکستان ")

        assertEquals(
            FastCacheLookup.Translated("en", "ہیلو ورلڈ"),
            cache.getFast("ur", "Hello world")
        )
        assertEquals(
            FastCacheLookup.Unchanged,
            cache.getFast("ur", "پاکستان")
        )
        assertNull(cache.getFast("es", "Hello world"))
    }

    @Test
    fun clearEvictsBothPairAndFastTargetCaches() {
        val cache = TranslationCache(maxEntries = 10)
        cache.put("en", "ur", "Good morning", "صبح بخیر")
        cache.putUnchanged("ur", "2026")

        cache.clear()

        assertNull(cache.get("en", "ur", "Good morning"))
        assertNull(cache.getFast("ur", "Good morning"))
        assertNull(cache.getFast("ur", "2026"))
        assertEquals(0, cache.size())
    }
}
