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
    val x1: Int = 0,
    val y1: Int = 0,
    val x2: Int = 0,
    val y2: Int = 0,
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
        gameName: String = "",
        gameInstructions: String = "",
        gameRouteSummary: String = "",
    ): VisionResult = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            return@withContext VisionResult.Error("Falta la Gemini API Key.")
        }

        val cleanModel = modelName.trim().ifEmpty { DEFAULT_MODEL }
        val compressed = compressBitmap(bitmap)
        val prompt = buildPrompt(
            currentState = currentState,
            recentAttempts = recentAttempts,
            knownPatternsSummary = knownPatternsSummary,
            gameName = gameName,
            gameInstructions = gameInstructions,
            gameRouteSummary = gameRouteSummary,
        )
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
        gameName: String,
        gameInstructions: String,
        gameRouteSummary: String,
    ): String {
        val attemptsBlock = if (recentAttempts.isEmpty()) {
            "Ninguno en este ciclo."
        } else {
            recentAttempts.takeLast(3).mapIndexed { index, attempt ->
                "${index + 1}. $attempt"
            }.joinToString("\n")
        }

        val customRulesBlock = if (gameInstructions.isNotBlank()) {
            gameInstructions.trim()
        } else {
            "Sin instrucciones personalizadas adicionales."
        }

        val routeBlock = gameRouteSummary.ifBlank {
            "Sin ruta previa aprendida para este juego."
        }

        return """
Eres un analizador visual experto en pantallas de juegos móviles y anuncios recompensados.
Juego actual: ${gameName.ifBlank { "desconocido" }}

Analiza la captura adjunta y devuelve EXCLUSIVAMENTE un objeto JSON válido con este esquema exacto:
{"screen_state":"loading|lobby|ad_playing|ad_action_ready|reward_confirmed|external_app","ad_signature":"nombre_red_o_anuncio","action":"wait|tap|swipe|back","x":0,"y":0,"x1":0,"y1":0,"x2":0,"y2":0,"reason":"breve explicacion en espanol"}

Reglas de coordenadas y acciones:
- Todas las coordenadas son normalizadas de 0 a 1000 (0,0 esquina superior izquierda; 1000,1000 inferior derecha).
- Si "action" es "tap": usa "x" y "y" (puedes dejar x1,y1,x2,y2 en 0).
- Si "action" es "swipe": usa "x1","y1" (inicio) y "x2","y2" (fin) para deslizar listas o tiendas horizontales (por ejemplo, de derecha a izquierda: x1=850, y1=500 -> x2=150, y2=500). Puedes dejar x,y en 0.
- Si "action" es "wait" o "back": puedes dejar todas las coordenadas en 0.
- Identifica la red publicitaria o pantalla en "ad_signature" (ej. "unity_ads", "applovin_max", "admob_video", "ironsource", "tienda_zafiros", "lobby_principal").
- Nunca repitas una coordenada o deslizamiento que ya falló en los intentos recientes.
- Evita trampas conocidas de la memoria episódica.

REGLAS ESTRICTAS DE SEGURIDAD Y NAVEGACIÓN:
- PROHIBIDO tocar ventanas emergentes de "Recompensas diarias" (Calendario), "Bonificación de reclutador" o cualquier botón que diga "Reclamar" dentro de esas ventanas no autorizadas.
- Si aparece una ventana emergente inicial de calendario, recompensa diaria o reclutamiento, ciérrala tocando una zona vacía fuera del cuadro modal (ej. x=70, y=120) o devolviendo "action": "back", sin tocar ningún ítem ni botón verde de reclamar.
- Una vez en el mapa principal (ej. Million Lords), busca el botón "+" verde junto al contador de zafiros/gemas arriba a la izquierda (aprox. x=148, y=270) para abrir la tienda.
- Dentro de la tienda, toca la pestaña superior "Zafiros" (aprox. x=760, y=65) o haz "swipe" de derecha a izquierda (x1=850, y1=500 -> x2=150, y2=500) hasta encontrar la tarjeta "Recompensas / Ver anuncio" a la derecha, y tócala.

Instrucciones / Reglas específicas del juego:
$customRulesBlock

Ruta de navegación aprendida para este juego:
$routeBlock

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
        val x1 = obj.optInt("x1", 0).coerceIn(0, 1000)
        val y1 = obj.optInt("y1", 0).coerceIn(0, 1000)
        val x2 = obj.optInt("x2", 0).coerceIn(0, 1000)
        val y2 = obj.optInt("y2", 0).coerceIn(0, 1000)
        val reason = obj.optString("reason", "Análisis completado.").trim()

        val normalizedJson = JSONObject().apply {
            put("screen_state", screenState)
            put("ad_signature", signature)
            put("action", action)
            if (action == "swipe") {
                put("x1", x1)
                put("y1", y1)
                put("x2", x2)
                put("y2", y2)
            } else {
                put("x", x)
                put("y", y)
            }
            put("reason", reason)
        }.toString(2)

        return VisionDecision(
            screenState = screenState,
            adSignature = signature,
            action = action,
            x = x,
            y = y,
            x1 = x1,
            y1 = y1,
            x2 = x2,
            y2 = y2,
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
        private val VALID_ACTIONS = setOf("wait", "tap", "swipe", "back")
    }
}
