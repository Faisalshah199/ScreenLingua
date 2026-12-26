package com.screenlingua.app.overlay

import com.screenlingua.app.accessibility.BoxDeduplicator
import com.screenlingua.app.accessibility.ScreenNodeExtractor
import com.screenlingua.app.translation.TextFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextAutoSizerAndFilterTest {

    @Test
    fun binarySearchFindsLargestFittingFontSize() {
        val best = TextAutoSizer.findOptimalFontSize(
            minSizePx = 10f,
            maxSizePx = 40f,
            iterations = 12
        ) { size -> size <= 23.5f }

        assertEquals(23.5f, best, 0.1f)
    }

    @Test
    fun binarySearchClampsToBounds() {
        val tooSmall = TextAutoSizer.findOptimalFontSize(12f, 36f) { false }
        val fitsMax = TextAutoSizer.findOptimalFontSize(12f, 36f) { true }

        assertEquals(12f, tooSmall, 0.001f)
        assertEquals(36f, fitsMax, 0.001f)
    }

    @Test
    fun detectsRtlLanguagesIncludingRegionSubtags() {
        assertTrue(TextAutoSizer.isRtlLanguage("ur"))
        assertTrue(TextAutoSizer.isRtlLanguage("ur-PK"))
        assertTrue(TextAutoSizer.isRtlLanguage("ar"))
        assertTrue(TextAutoSizer.isRtlLanguage("fa"))
        assertTrue(TextAutoSizer.isRtlLanguage("he"))

        assertFalse(TextAutoSizer.isRtlLanguage("en"))
        assertFalse(TextAutoSizer.isRtlLanguage("ja"))
        assertFalse(TextAutoSizer.isRtlLanguage(null))
        assertFalse(TextAutoSizer.isRtlLanguage(""))
    }

    @Test
    fun textFilterSkipsNumbersCountersUrlsAndAcceptsRealWordsAndCjk() {
        assertFalse(TextFilter.isTranslatableText(""))
        assertFalse(TextFilter.isTranslatableText("   "))
        assertFalse(TextFilter.isTranslatableText("12:45"))
        assertFalse(TextFilter.isTranslatableText("$99.50"))
        assertFalse(TextFilter.isTranslatableText("https://example.com"))
        assertFalse(TextFilter.isTranslatableText("@username"))
        assertFalse(TextFilter.isTranslatableText("1h"))
        assertFalse(TextFilter.isTranslatableText("159K"))
        assertFalse(TextFilter.isTranslatableText("1.2K"))
        assertFalse(TextFilter.isTranslatableText("2.5M"))
        assertFalse(TextFilter.isTranslatableText("28"))

        assertTrue(TextFilter.isTranslatableText("設定"))
        assertTrue(TextFilter.isTranslatableText("次"))
        assertTrue(TextFilter.isTranslatableText("Configuración"))
    }

    @Test
    fun sentenceLikeDescriptionSkipsSingleWordLogosAndAcceptsPostContent() {
        assertFalse(ScreenNodeExtractor.isSentenceLikeDescription("Facebook"))
        assertFalse(ScreenNodeExtractor.isSentenceLikeDescription("Search"))
        assertFalse(ScreenNodeExtractor.isSentenceLikeDescription("Menu"))

        assertTrue(ScreenNodeExtractor.isSentenceLikeDescription("PSL 2026 - Pindiz owner said"))
        assertTrue(ScreenNodeExtractor.isSentenceLikeDescription("فیس بک پوسٹ"))
        assertTrue(ScreenNodeExtractor.isSentenceLikeDescription("日本語の投稿"))
    }

    @Test
    fun boxDeduplicatorRemovesOverlappingParentContainers() {
        val childA = BoxDeduplicator.BoxItem(10, 10, 100, 40, "Child A", "A")
        val childB = BoxDeduplicator.BoxItem(10, 50, 100, 80, "Child B", "B")
        val overlappingParent = BoxDeduplicator.BoxItem(8, 8, 102, 42, "Parent A", "Parent")

        val deduplicated = BoxDeduplicator.deduplicate(listOf(overlappingParent, childB, childA))

        assertEquals(listOf("A", "B"), deduplicated)
    }
}
