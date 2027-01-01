package com.example.service

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class TemplateMatchResult(
    val found: Boolean,
    val centerX: Int,
    val centerY: Int,
    val similarityPercent: Int,
)

/**
 * Motor ligero de reconocimiento visual de imágenes locales en Kotlin puro (0 tokens de Gemini).
 * Escala ambos bitmaps a escala de grises y realiza búsqueda en dos fases:
 * 1) Barrido grueso (stride 2 px) usando NCC de media cero (con respaldo SAD inverso para botones planos).
 * 2) Refinamiento fino (stride 1 px) alrededor de la mejor coincidencia.
 */
object TemplateMatcher {

    private const val MAX_SCREEN_WIDTH = 360
    private const val COARSE_STRIDE = 2
    private const val REFINE_RADIUS = 3
    private const val MIN_TEMPLATE_DIM = 4
    private const val LOW_VARIANCE_THRESHOLD = 4.0

    fun findTemplate(
        screen: Bitmap,
        template: Bitmap,
        minSimilarityPercent: Int = 85,
    ): TemplateMatchResult {
        if (screen.isRecycled || template.isRecycled) {
            return TemplateMatchResult(found = false, centerX = 0, centerY = 0, similarityPercent = 0)
        }
        val origScreenW = screen.width
        val origScreenH = screen.height
        val origTplW = template.width
        val origTplH = template.height
        if (origScreenW < MIN_TEMPLATE_DIM || origScreenH < MIN_TEMPLATE_DIM ||
            origTplW < MIN_TEMPLATE_DIM || origTplH < MIN_TEMPLATE_DIM ||
            origTplW > origScreenW || origTplH > origScreenH
        ) {
            return TemplateMatchResult(found = false, centerX = 0, centerY = 0, similarityPercent = 0)
        }

        val scale = if (origScreenW > MAX_SCREEN_WIDTH) {
            MAX_SCREEN_WIDTH.toFloat() / origScreenW.toFloat()
        } else {
            1f
        }

        val sW = (origScreenW * scale).roundToInt().coerceAtLeast(MIN_TEMPLATE_DIM)
        val sH = (origScreenH * scale).roundToInt().coerceAtLeast(MIN_TEMPLATE_DIM)
        val tW = (origTplW * scale).roundToInt().coerceIn(MIN_TEMPLATE_DIM, sW)
        val tH = (origTplH * scale).roundToInt().coerceIn(MIN_TEMPLATE_DIM, sH)

        val scaledScreen = if (sW != origScreenW || sH != origScreenH) {
            Bitmap.createScaledBitmap(screen, sW, sH, true)
        } else {
            screen
        }
        val scaledTemplate = if (tW != origTplW || tH != origTplH) {
            Bitmap.createScaledBitmap(template, tW, tH, true)
        } else {
            template
        }

        try {
            val screenGray = toGrayscale(scaledScreen, sW, sH)
            val tplGray = toGrayscale(scaledTemplate, tW, tH)
            val n = tW * tH

            var tplSum = 0.0
            for (i in 0 until n) tplSum += tplGray[i]
            val tplMean = tplSum / n

            var tplVarSum = 0.0
            val tplCentered = FloatArray(n)
            for (i in 0 until n) {
                val d = (tplGray[i] - tplMean).toFloat()
                tplCentered[i] = d
                tplVarSum += (d * d)
            }
            val tplStd = sqrt(tplVarSum / n)
            val useFlatSad = tplStd < LOW_VARIANCE_THRESHOLD
            val tplNorm = sqrt(tplVarSum)

            val maxX = sW - tW
            val maxY = sH - tH
            if (maxX < 0 || maxY < 0) {
                return TemplateMatchResult(found = false, centerX = 0, centerY = 0, similarityPercent = 0)
            }

            // Mantener los 3 mejores picos de la fase gruesa para evitar mínimos locales
            val topScores = DoubleArray(3) { -1.0 }
            val topX = IntArray(3)
            val topY = IntArray(3)

            var y = 0
            while (y <= maxY) {
                var x = 0
                while (x <= maxX) {
                    val score = if (useFlatSad) {
                        computeInverseSadScore(screenGray, sW, tplGray, tW, tH, x, y)
                    } else {
                        computeNccScore(screenGray, sW, tplCentered, tplNorm, tW, tH, x, y)
                    }
                    if (score > topScores[2]) {
                        insertTop3(topScores, topX, topY, score, x, y)
                    }
                    x += COARSE_STRIDE
                }
                y += COARSE_STRIDE
            }

            // Asegurar también el borde derecho/inferior si maxX o maxY son impares
            if (maxX % COARSE_STRIDE != 0) {
                var edgeY = 0
                while (edgeY <= maxY) {
                    val score = if (useFlatSad) {
                        computeInverseSadScore(screenGray, sW, tplGray, tW, tH, maxX, edgeY)
                    } else {
                        computeNccScore(screenGray, sW, tplCentered, tplNorm, tW, tH, maxX, edgeY)
                    }
                    if (score > topScores[2]) insertTop3(topScores, topX, topY, score, maxX, edgeY)
                    edgeY += COARSE_STRIDE
                }
            }
            if (maxY % COARSE_STRIDE != 0) {
                var edgeX = 0
                while (edgeX <= maxX) {
                    val score = if (useFlatSad) {
                        computeInverseSadScore(screenGray, sW, tplGray, tW, tH, edgeX, maxY)
                    } else {
                        computeNccScore(screenGray, sW, tplCentered, tplNorm, tW, tH, edgeX, maxY)
                    }
                    if (score > topScores[2]) insertTop3(topScores, topX, topY, score, edgeX, maxY)
                    edgeX += COARSE_STRIDE
                }
            }

            // Fase 2: refinamiento pixel a pixel alrededor de cada candidato top-3
            var bestScore = -1.0
            var bestX = topX[0]
            var bestY = topY[0]

            for (c in 0 until 3) {
                if (topScores[c] < 0.0) continue
                val startX = max(0, topX[c] - REFINE_RADIUS)
                val endX = min(maxX, topX[c] + REFINE_RADIUS)
                val startY = max(0, topY[c] - REFINE_RADIUS)
                val endY = min(maxY, topY[c] + REFINE_RADIUS)
                for (ry in startY..endY) {
                    for (rx in startX..endX) {
                        val score = if (useFlatSad) {
                            computeInverseSadScore(screenGray, sW, tplGray, tW, tH, rx, ry)
                        } else {
                            computeNccScore(screenGray, sW, tplCentered, tplNorm, tW, tH, rx, ry)
                        }
                        if (score > bestScore) {
                            bestScore = score
                            bestX = rx
                            bestY = ry
                        }
                    }
                }
            }

            // Si la mejor coincidencia NCC no es plana, también validar que el brillo medio no sea totalmente opuesto
            val combinedScore = if (!useFlatSad && bestScore > 0.0) {
                val sadScore = computeInverseSadScore(screenGray, sW, tplGray, tW, tH, bestX, bestY)
                if (sadScore < 0.45) {
                    (bestScore * 0.65) + (sadScore * 0.35)
                } else {
                    bestScore
                }
            } else {
                bestScore
            }

            val simPercent = (combinedScore.coerceIn(0.0, 1.0) * 100.0).roundToInt().coerceIn(0, 100)
            val centerPxX = bestX + (tW / 2f)
            val centerPxY = bestY + (tH / 2f)
            val normX = ((centerPxX / sW.toFloat()) * 1000f).roundToInt().coerceIn(0, 1000)
            val normY = ((centerPxY / sH.toFloat()) * 1000f).roundToInt().coerceIn(0, 1000)

            return TemplateMatchResult(
                found = simPercent >= minSimilarityPercent.coerceIn(50, 99),
                centerX = normX,
                centerY = normY,
                similarityPercent = simPercent,
            )
        } finally {
            if (scaledScreen !== screen && !scaledScreen.isRecycled) scaledScreen.recycle()
            if (scaledTemplate !== template && !scaledTemplate.isRecycled) scaledTemplate.recycle()
        }
    }

    private fun toGrayscale(bitmap: Bitmap, w: Int, h: Int): FloatArray {
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val out = FloatArray(w * h)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            out[i] = (0.299f * r) + (0.587f * g) + (0.114f * b)
        }
        return out
    }

    private fun computeNccScore(
        screen: FloatArray,
        screenW: Int,
        tplCentered: FloatArray,
        tplNorm: Double,
        tplW: Int,
        tplH: Int,
        offsetX: Int,
        offsetY: Int,
    ): Double {
        if (tplNorm <= 1e-6) return 0.0
        val n = tplW * tplH
        var sum = 0.0
        var row = 0
        while (row < tplH) {
            val base = (offsetY + row) * screenW + offsetX
            var col = 0
            while (col < tplW) {
                sum += screen[base + col]
                col++
            }
            row++
        }
        val patchMean = sum / n

        var dot = 0.0
        var patchVarSum = 0.0
        var tIdx = 0
        row = 0
        while (row < tplH) {
            val base = (offsetY + row) * screenW + offsetX
            var col = 0
            while (col < tplW) {
                val pDiff = screen[base + col] - patchMean
                dot += pDiff * tplCentered[tIdx]
                patchVarSum += pDiff * pDiff
                tIdx++
                col++
            }
            row++
        }

        val patchNorm = sqrt(patchVarSum)
        if (patchNorm <= 1e-6) return 0.0
        val ncc = dot / (tplNorm * patchNorm)
        return ncc.coerceIn(0.0, 1.0)
    }

    private fun computeInverseSadScore(
        screen: FloatArray,
        screenW: Int,
        tpl: FloatArray,
        tplW: Int,
        tplH: Int,
        offsetX: Int,
        offsetY: Int,
    ): Double {
        var sad = 0.0
        var tIdx = 0
        var row = 0
        while (row < tplH) {
            val base = (offsetY + row) * screenW + offsetX
            var col = 0
            while (col < tplW) {
                sad += abs(screen[base + col] - tpl[tIdx])
                tIdx++
                col++
            }
            row++
        }
        val maxSad = tplW * tplH * 255.0
        if (maxSad <= 0.0) return 0.0
        return (1.0 - (sad / maxSad)).coerceIn(0.0, 1.0)
    }

    private fun insertTop3(
        scores: DoubleArray,
        xs: IntArray,
        ys: IntArray,
        score: Double,
        x: Int,
        y: Int,
    ) {
        when {
            score > scores[0] -> {
                scores[2] = scores[1]; xs[2] = xs[1]; ys[2] = ys[1]
                scores[1] = scores[0]; xs[1] = xs[0]; ys[1] = ys[0]
                scores[0] = score; xs[0] = x; ys[0] = y
            }
            score > scores[1] -> {
                scores[2] = scores[1]; xs[2] = xs[1]; ys[2] = ys[1]
                scores[1] = score; xs[1] = x; ys[1] = y
            }
            score > scores[2] -> {
                scores[2] = score; xs[2] = x; ys[2] = y
            }
        }
    }
}
