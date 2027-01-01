package com.example.network

import android.graphics.Bitmap
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

data class VisionDecision(
    val screenState: String,
    val adSignature: String,
    val action: String,
    val x: Int,
    val y: Int,
    val reason: String,
    val rawJson: String,
    val compressedSizeKb: Int,
    val compressedWidth: Int,
    val compressedHeight: Int,
)

sealed interface VisionResult {
    data class Success(val decision: VisionDecision) : VisionResult
    data class Error(val message: String) : VisionResult
}

class GeminiVisionClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()
) {

    suspend fun analyzeScreenshot(
        apiKey: String,
        bitmap: Bitmap,
        currentState: String,
        recentAttempts: List<String>,
        knownPatternsSummary: String,
        modelName: String = DEFAULT_MODEL,
    ): VisionResult = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            return@withContext VisionResult.Error("Falta la Gemini API Key.")
        }

        val cleanModel = modelName.trim().ifEmpty { DEFAULT_MODEL }
        val compressed = compressBitmap(bitmap)
        val prompt = buildPrompt(currentState, recentAttempts, knownPatternsSummary)
        val endpoint = "$BASE_URL_PREFIX$cleanModel:generateContent?key=$cleanKey"

        val requestPayload = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject().apply {
                        put("role", "user")
                        put(
                            "parts",
                            JSONArray()
                                .put(JSONObject().put("text", prompt))
                                .put(
                                    JSONObject().put(
                                        "inlineData",
                                        JSONObject().apply {
                                            put("mimeType", "image/jpeg")
                                            put("data", compressed.base64Jpeg)
                                        }
                                    )
                                )
                        )
                    }
                )
            )
            put(
                "generationConfig",
                JSONObject().apply {
                    put("temperature", 0.1)
                    put("responseMimeType", "application/json")
                }
            )
        }

        val body = requestPayload.toString().toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url(endpoint)
            .post(body)
            .build()

        runCatching {
            httpClient.newCall(request).execute().use { response ->
                val responseBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val errMsg = extractApiError(responseBody) ?: "HTTP ${response.code}"
                    return@withContext VisionResult.Error("Error de Gemini: $errMsg")
                }
                val textContent = extractCandidateText(responseBody)
                    ?: return@withContext VisionResult.Error("Respuesta vacía del modelo Gemini.")
                val decision = parseDecisionJson(textContent, compressed)
                VisionResult.Success(decision)
            }
        }.getOrElse { throwable ->
            VisionResult.Error(throwable.localizedMessage ?: "Error de red al conectar con Gemini.")
        }
    }

    private fun buildPrompt(
        currentState: String,
        recentAttempts: List<String>,
        knownPatternsSummary: String,
    ): String {
        val attemptsBlock = if (recentAttempts.isEmpty()) {
            "Ninguno en este ciclo."
        } else {
            recentAttempts.takeLast(3).mapIndexed { index, attempt ->
                "${index + 1}. $attempt"
            }.joinToString("\n")
        }

        return """
Eres un analizador visual experto en pantallas de juegos móviles y anuncios recompensados.
Analiza la captura adjunta y devuelve EXCLUSIVAMENTE un objeto JSON válido con este esquema exacto:
{"screen_state":"loading|lobby|ad_playing|ad_action_ready|reward_confirmed|external_app","ad_signature":"nombre_red_o_anuncio","action":"wait|tap|back","x":0,"y":0,"reason":"breve explicacion en espanol"}

Reglas:
- x e y son coordenadas normalizadas de 0 a 1000 (0,0 esquina superior izquierda; 1000,1000 inferior derecha).
- Si action es "wait" o "back", puedes enviar x=0, y=0.
- Identifica la red publicitaria o nombre del anuncio en ad_signature (ej. "unity_ads", "applovin_max", "admob_video", "ironsource", "lobby_principal").
- Nunca repitas una coordenada que ya falló en los intentos recientes.
- Evita trampas conocidas de la memoria episódica.

Contexto actual: $currentState
Últimos 3 intentos (memoria de corto plazo):
$attemptsBlock

Recetas guardadas en memoria episódica (ads_memory.json):
$knownPatternsSummary
        """.trimIndent()
    }

    private fun compressBitmap(source: Bitmap): CompressedImage {
        val width = source.width.coerceAtLeast(1)
        val height = source.height.coerceAtLeast(1)
        val scaledBitmap = if (width > MAX_WIDTH_PX) {
            val scale = MAX_WIDTH_PX.toFloat() / width.toFloat()
            val targetHeight = (height * scale).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(source, MAX_WIDTH_PX, targetHeight, true)
        } else {
            source
        }

        val outStream = ByteArrayOutputStream()
        scaledBitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, outStream)
        val jpegBytes = outStream.toByteArray()
        val finalW = scaledBitmap.width
        val finalH = scaledBitmap.height
        if (scaledBitmap !== source) {
            scaledBitmap.recycle()
        }

        return CompressedImage(
            base64Jpeg = Base64.encodeToString(jpegBytes, Base64.NO_WRAP),
            sizeKb = ((jpegBytes.size + 1023) / 1024).coerceAtLeast(1),
            width = finalW,
            height = finalH,
        )
    }

    private fun extractCandidateText(responseBody: String): String? {
        val root = JSONObject(responseBody)
        val candidates = root.optJSONArray("candidates") ?: return null
        val first = candidates.optJSONObject(0) ?: return null
        val content = first.optJSONObject("content") ?: return null
        val parts = content.optJSONArray("parts") ?: return null
        for (i in 0 until parts.length()) {
            val text = parts.optJSONObject(i)?.optString("text").orEmpty().trim()
            if (text.isNotEmpty()) return text
        }
        return null
    }

    private fun extractApiError(responseBody: String): String? = runCatching {
        JSONObject(responseBody).optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
    }.getOrNull()

    private fun parseDecisionJson(rawText: String, compressed: CompressedImage): VisionDecision {
        val stripped = rawText
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val jsonStart = stripped.indexOf('{')
        val jsonEnd = stripped.lastIndexOf('}')
        val jsonSlice = if (jsonStart >= 0 && jsonEnd > jsonStart) {
            stripped.substring(jsonStart, jsonEnd + 1)
        } else {
            stripped
        }

        val obj = JSONObject(jsonSlice)
        val screenState = obj.optString("screen_state", "lobby").trim().lowercase()
            .takeIf { it in VALID_STATES } ?: "lobby"
        val action = obj.optString("action", "wait").trim().lowercase()
            .takeIf { it in VALID_ACTIONS } ?: "wait"
        val signature = obj.optString("ad_signature", "anuncio_desconocido").trim().ifEmpty { "anuncio_desconocido" }
        val x = obj.optInt("x", 0).coerceIn(0, 1000)
        val y = obj.optInt("y", 0).coerceIn(0, 1000)
        val reason = obj.optString("reason", "Análisis completado.").trim()

        val normalizedJson = JSONObject().apply {
            put("screen_state", screenState)
            put("ad_signature", signature)
            put("action", action)
            put("x", x)
            put("y", y)
            put("reason", reason)
        }.toString(2)

        return VisionDecision(
            screenState = screenState,
            adSignature = signature,
            action = action,
            x = x,
            y = y,
            reason = reason,
            rawJson = normalizedJson,
            compressedSizeKb = compressed.sizeKb,
            compressedWidth = compressed.width,
            compressedHeight = compressed.height,
        )
    }

    private data class CompressedImage(
        val base64Jpeg: String,
        val sizeKb: Int,
        val width: Int,
        val height: Int,
    )

    companion object {
        const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
        val SUPPORTED_MODELS = listOf(
            "gemini-3.5-flash-lite",
            "gemini-3.5-flash",
        )
        private const val BASE_URL_PREFIX =
            "https://generativelanguage.googleapis.com/v1beta/models/"
        private const val MAX_WIDTH_PX = 720
        private const val JPEG_QUALITY = 60
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val VALID_STATES = setOf(
            "loading",
            "lobby",
            "ad_playing",
            "ad_action_ready",
            "reward_confirmed",
            "external_app",
        )
        private val VALID_ACTIONS = setOf("wait", "tap", "back")
    }
}
