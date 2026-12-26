package com.screenlingua.app.capture

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.screenlingua.app.accessibility.BoxDeduplicator
import com.screenlingua.app.data.model.CaptureSource
import com.screenlingua.app.data.model.OcrScript
import com.screenlingua.app.data.model.ScreenTextNode
import com.screenlingua.app.translation.TextFilter
import kotlinx.coroutines.tasks.await
import java.util.EnumMap

/**
 * On-device ML Kit Text Recognition (OCR) engine for comics, images, games, and custom-canvas
 * apps (such as Facebook Lite) that do not expose text nodes through Accessibility.
 */
class OcrRecognizer {

    private val recognizers = EnumMap<OcrScript, TextRecognizer>(OcrScript::class.java)

    private fun getRecognizer(script: OcrScript): TextRecognizer {
        return synchronized(recognizers) {
            recognizers.getOrPut(script) {
                when (script) {
                    OcrScript.LATIN -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                    OcrScript.CHINESE -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
                    OcrScript.JAPANESE -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
                    OcrScript.KOREAN -> TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
                    OcrScript.DEVANAGARI -> TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
                }
            }
        }
    }

    suspend fun recognizeScreenText(
        bitmap: Bitmap,
        script: OcrScript,
        fallbackDarkTheme: Boolean,
        statusBarCutoutTopPx: Int = 0,
        skipNavigationChrome: Boolean = true,
        topChromeInsetPx: Int = 0,
        bottomChromeInsetPx: Int = 0
    ): List<ScreenTextNode> {
        val recognizer = getRecognizer(script)
        val inputImage = InputImage.fromBitmap(bitmap, 0)
        val visionText = recognizer.process(inputImage).await()

        val nodes = ArrayList<ScreenTextNode>(visionText.textBlocks.size)
        for (block in visionText.textBlocks) {
            val blockBox = block.boundingBox ?: continue
            // Skip status bar clock/battery/recording indicator at the very top edge.
            if (blockBox.bottom <= statusBarCutoutTopPx) continue
            if (blockBox.width() < 18 || blockBox.height() < 14) continue

            val blockText = block.text.replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
            if (!TextFilter.isTranslatableText(blockText)) continue

            // Skip top app bars ("Data mode", "Buy data", app logos) and bottom nav tabs when enabled.
            if (skipNavigationChrome && blockText.length <= 32) {
                val centerY = blockBox.centerY()
                val inTopChrome = topChromeInsetPx > 0 && centerY < topChromeInsetPx
                val inBottomChrome = bottomChromeInsetPx > 0 && centerY > (bitmap.height - bottomChromeInsetPx)
                if (inTopChrome || inBottomChrome) continue
            }

            val paddedBox = Rect(
                (blockBox.left - 4).coerceAtLeast(0),
                (blockBox.top - 3).coerceAtLeast(0),
                (blockBox.right + 4).coerceAtMost(bitmap.width),
                (blockBox.bottom + 3).coerceAtMost(bitmap.height)
            )
            val sampled = ColorSampler.sampleColorsForBounds(
                bitmap = bitmap,
                bounds = paddedBox,
                fallbackDarkTheme = fallbackDarkTheme
            )

            nodes.add(
                ScreenTextNode(
                    originalText = blockText,
                    bounds = paddedBox,
                    source = CaptureSource.OCR,
                    sampledBackgroundColor = sampled.backgroundColor,
                    sampledTextColor = sampled.textColor
                )
            )
        }

        val boxItems = nodes.map { node ->
            BoxDeduplicator.BoxItem(
                left = node.bounds.left,
                top = node.bounds.top,
                right = node.bounds.right,
                bottom = node.bounds.bottom,
                text = node.originalText,
                payload = node
            )
        }
        return BoxDeduplicator.deduplicate(boxItems)
    }

    fun close() {
        val active = synchronized(recognizers) {
            val copy = recognizers.values.toList()
            recognizers.clear()
            copy
        }
        active.forEach { recognizer ->
            runCatching { recognizer.close() }
        }
    }
}
