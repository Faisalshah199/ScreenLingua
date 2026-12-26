package com.screenlingua.app.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorSamplerTest {

    @Test
    fun medianColorResistsOutlierPixels() {
        val darkCard = 0xFF20242A.toInt()
        val outlierWhite = 0xFFFFFFFF.toInt()
        val samples = listOf(darkCard, darkCard, darkCard, darkCard, outlierWhite)

        assertEquals(darkCard, ColorSampler.computeOpaqueMedianColor(samples))
    }

    @Test
    fun selectsDarkTextOnBrightBackground() {
        val pureWhite = 0xFFFFFFFF.toInt()
        val yellowBanner = 0xFFFDE047.toInt()

        assertEquals(ColorSampler.LIGHT_FALLBACK_FG, ColorSampler.pickContrastingTextColor(pureWhite))
        assertEquals(ColorSampler.LIGHT_FALLBACK_FG, ColorSampler.pickContrastingTextColor(yellowBanner))
    }

    @Test
    fun selectsLightTextOnDarkBackground() {
        val darkSlate = 0xFF111827.toInt()
        val deepBlue = 0xFF1E3A8A.toInt()

        assertEquals(ColorSampler.DARK_FALLBACK_FG, ColorSampler.pickContrastingTextColor(darkSlate))
        assertEquals(ColorSampler.DARK_FALLBACK_FG, ColorSampler.pickContrastingTextColor(deepBlue))
        assertTrue(ColorSampler.relativeLuminance(0xFFFFFFFF.toInt()) > ColorSampler.relativeLuminance(darkSlate))
    }
}
