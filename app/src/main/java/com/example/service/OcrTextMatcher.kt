package com.example.service

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import java.text.Normalizer
import kotlin.coroutines.resume

data class OcrMatchResult(
    val found: Boolean,
    val centerX: Int = 0,
    val centerY: Int = 0,
    val matchedText: String = "",
)

/**
 * Reconocimiento OCR 100% local (ML Kit Text Recognition, offline y 0 tokens).
 * Busca una palabra o frase en el bitmap y devuelve el centro normalizado (0..1000)
 * de su cuadro delimitador (boundingBox).
 */
object OcrTextMatcher {

    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    suspend fun findText(
        screen: Bitmap,
        query: String,
    ): OcrMatchResult {
        val normalizedQuery = normalizeText(query)
        if (normalizedQuery.isEmpty() || screen.isRecycled) {
            return OcrMatchResult(found = false)
        }
        val width = screen.width.coerceAtLeast(1)
        val height = screen.height.coerceAtLeast(1)
        val image = InputImage.fromBitmap(screen, 0)

        val visionText = recognizeSuspended(image) ?: return OcrMatchResult(found = false)
        return findBestMatch(visionText, normalizedQuery, width, height)
    }

    private suspend fun recognizeSuspended(image: InputImage): Text? =
        suspendCancellableCoroutine { cont ->
            recognizer.process(image)
                .addOnSuccessListener { result ->
                    if (cont.isActive) cont.resume(result)
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume(null)
                }
        }

    private fun findBestMatch(
        visionText: Text,
        normalizedQuery: String,
        screenWidth: Int,
        screenHeight: Int,
    ): OcrMatchResult {
        // 1. Prioridad: coincidencia exacta de elemento (palabra) o subcadena corta en elemento
        var bestElement: Pair<Rect, String>? = null
        var bestLine: Pair<Rect, String>? = null
        var bestBlock: Pair<Rect, String>? = null

        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val normLine = normalizeText(line.text)
                if (normLine.contains(normalizedQuery)) {
                    for (element in line.elements) {
                        val normEl = normalizeText(element.text)
                        val box = element.boundingBox ?: continue
                        if (normEl == normalizedQuery) {
                            return toNormalizedResult(box, element.text, screenWidth, screenHeight)
                        }
                        if (normEl.contains(normalizedQuery) && bestElement == null) {
                            bestElement = box to element.text
                        }
                    }
                    val lineBox = line.boundingBox
                    if (lineBox != null) {
                        if (normLine == normalizedQuery) {
                            return toNormalizedResult(lineBox, line.text, screenWidth, screenHeight)
                        }
                        if (bestLine == null || normLine.length < normalizeText(bestLine.second).length) {
                            bestLine = lineBox to line.text
                        }
                    }
                }
            }
            val blockNorm = normalizeText(block.text)
            if (blockNorm.contains(normalizedQuery) && block.boundingBox != null && bestBlock == null) {
                bestBlock = block.boundingBox!! to block.text
            }
        }

        val chosen = bestElement ?: bestLine ?: bestBlock
            ?: return OcrMatchResult(found = false)
        return toNormalizedResult(chosen.first, chosen.second, screenWidth, screenHeight)
    }

    private fun toNormalizedResult(
        box: Rect,
        text: String,
        screenWidth: Int,
        screenHeight: Int,
    ): OcrMatchResult {
        val cx = ((box.exactCenterX() / screenWidth.toFloat()) * 1000f).toInt().coerceIn(0, 1000)
        val cy = ((box.exactCenterY() / screenHeight.toFloat()) * 1000f).toInt().coerceIn(0, 1000)
        return OcrMatchResult(
            found = true,
            centerX = cx,
            centerY = cy,
            matchedText = text.trim().replace('\n', ' '),
        )
    }

    private fun normalizeText(raw: String): String {
        val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .lowercase()
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
