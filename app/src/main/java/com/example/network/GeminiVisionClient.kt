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
    val currencyBalance: Int = -1,
    val cooldownActive: Boolean = false,
    val cooldownSecondsRemaining: Int = 0,
    val isInShopWithAdButton: Boolean = false,
    val forbiddenScreenDetected: Boolean = false,
    val action: String,
    val x: Int,
    val y: Int,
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
        initialBalance: Int = -1,
        sawAd: Boolean = false,
        phase: String = PHASE_EXPLORE,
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
            initialBalance = initialBalance,
            sawAd = sawAd,
            phase = phase,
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
        initialBalance: Int,
        sawAd: Boolean,
        phase: String,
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

        val balanceContext = if (initialBalance >= 0) "$initialBalance" else "aún no registrado"

        val phaseDirective = when (phase) {
            PHASE_PRE_AD_CHECK -> """
                FASE ACTUAL: VERIFICACIÓN OBLIGATORIA ANTES DE VER ANUNCIO.
                El agente navegó localmente hasta la tienda. Lee con máxima precisión el saldo numérico exacto (currency_balance = initialBalance) y verifica si el botón de anuncio está en enfriamiento (cooldown_active y cooldown_seconds_remaining exacto en segundos). Si la tienda está limpia y el botón "Ver anuncio" está disponible, devuelve "screen_state": "lobby", "action": "tap" apuntando al botón "Ver anuncio".
            """.trimIndent()
            PHASE_POST_AD_VERIFY -> """
                FASE ACTUAL: VERIFICACIÓN FINAL TRAS EJECUCIÓN LOCAL DEL ANUNCIO (3s de espera).
                Lee con máxima precisión el saldo numérico final (currency_balance = finalBalance) y compáralo con el saldo inicial ($balanceContext). Si todavía ves un anuncio abierto o un modal oscuro de premio sin cerrar, reporta "ad_playing" o "ad_action_ready" y la acción exacta para cerrarlo. Solo reporta "lobby" o "reward_confirmed" cuando la tienda esté completamente limpia e iluminada.
            """.trimIndent()
            PHASE_FIXED_ROUTE_VERIFY -> """
                FASE ACTUAL: VERIFICACIÓN ESTRICTA DE RUTA FIJA (PROHIBIDO IMPROVISAR).
                El agente acaba de ejecutar exactamente la ruta fija grabada por el usuario.
                PROHIBICIÓN TOTAL: NO devuelvas "tap" ni "swipe" sobre menús del juego (mapa, inventario, equipamiento, perfil, calendario diario, bonificación de reclutador ni botones de reclamar). Devuelve SIEMPRE "action": "wait".
                Tu ÚNICA tarea es responder:
                1) "in_shop_with_ad_button": true ÚNICAMENTE si estás en la tienda limpia frente al botón "Ver anuncio" (disponible o con enfriamiento).
                2) "forbidden_screen": true y "screen_state": "forbidden_screen" si aparece Inventario, Equipamiento, Bonificación de reclutador, Calendario, mapa principal, perfil, error o modal de reclamar.
                3) "currency_balance": lee el saldo numérico exacto (initialBalance).
                4) "cooldown_active" y "cooldown_seconds_remaining": si el botón de anuncio muestra temporizador activo.
                Si la pantalla sigue cargando ("Million Victories" o "Synchronizing game and player Data..."), usa "screen_state": "loading", "in_shop_with_ad_button": false, "forbidden_screen": false, "action": "wait".
            """.trimIndent()
            else -> "FASE ACTUAL: EXPLORACIÓN / NAVEGACIÓN GUIADA."
        }

        return """
Eres un analizador visual experto en juegos móviles y anuncios recompensados.
$phaseDirective
Juego actual: ${gameName.ifBlank { "desconocido" }}
Saldo inicial registrado antes del anuncio: $balanceContext
¿Ya se mostró anuncio en este intento?: $sawAd

Analiza la captura adjunta y devuelve EXCLUSIVAMENTE un objeto JSON válido con este esquema exacto:
{"screen_state":"loading|lobby|ad_playing|ad_action_ready|reward_confirmed|external_app|forbidden_screen","ad_signature":"nombre_red_o_anuncio","currency_balance":-1,"cooldown_active":false,"cooldown_seconds_remaining":0,"in_shop_with_ad_button":false,"forbidden_screen":false,"action":"wait|tap|swipe|back","x":0,"y":0,"x2":0,"y2":0,"reason":"breve explicacion en espanol"}

Lectura obligatoria de saldo y enfriamiento:
- "currency_balance": lee SIEMPRE el saldo numérico de gemas/zafiros/monedas visible en la parte superior del juego (ej. "1 524" -> 1524, "2,030" -> 2030). Si NO es visible en esta pantalla (ej. durante un anuncio), devuelve -1.
- "cooldown_active": true si el botón de anuncio muestra un temporizador de enfriamiento encima (ej. "56min 49s", "59:12", "Enfriamiento"); false en caso contrario.
- "cooldown_seconds_remaining": si "cooldown_active" es true y ves el tiempo restante, conviértelo EXACTAMENTE a segundos totales (ej. "57min 9s" -> 3429, "45s" -> 45, "1h 2m" -> 3720). Si no hay temporizador visible, devuelve 0.

Reglas de coordenadas y acciones:
- Coordenadas normalizadas de 0 a 1000 (0,0 arriba izquierda; 1000,1000 abajo derecha).
- Si "action" es "tap": usa "x" y "y" (deja x2, y2 en 0).
- Si "action" es "swipe": usa "(x, y)" como inicio y "(x2, y2)" como fin (duración 400ms), por ejemplo x=850, y=500 -> x2=150, y2=500 para deslizar de derecha a izquierda.
- Si "action" es "wait" o "back": puedes dejar las coordenadas en 0.
- Identifica la red publicitaria o pantalla en "ad_signature" (ej. "unity_ads", "applovin_max", "admob_video", "ironsource", "tienda_zafiros", "lobby_principal", "inventario_prohibido").
- Nunca repitas una coordenada o deslizamiento que haya fallado como trampa.

REGLAS ESTRICTAS DE PANTALLAS INICIALES Y LISTA BLANCA (MILLION LORDS):
1. PANTALLA DE CARGA: Si ves el logo "Million Victories" o la barra "Synchronizing game and player Data...", devuelve SIEMPRE "screen_state": "loading" y "action": "wait".
2. VENTANA DE EVENTO (ej. "Frost Festivities"): Si aparece, ciérrala tocando ÚNICAMENTE la X roja en la esquina superior derecha (x=965, y=75) o con "action": "back".
3. VENTANA "RECOMPENSAS DIARIAS" (Calendario): ESTÁ TERMINANTEMENTE PROHIBIDO tocar ningún ícono o casilla dentro del calendario. Ciérrala usando "action": "back" (o tocando el margen vacío inferior x=500, y=965).
4. VENTANA "BONIFICACIÓN DE RECLUTADOR": ESTÁ TERMINANTEMENTE PROHIBIDO tocar el botón verde "Reclamar". Ciérrala usando "action": "back" (o tocando fuera del cuadro morado en x=100, y=500).
5. MAPA PRINCIPAL: ESTÁ TERMINANTEMENTE PROHIBIDO tocar la esquina superior izquierda del avatar/perfil (x < 125, y < 235). Para entrar a la tienda, toca ÚNICAMENTE el botón "+" verde situado a la derecha del contador de zafiros (x=144, y=270), luego entra a la pestaña "Zafiros" (aprox. x=760, y=65) o haz "swipe" de derecha a izquierda (x=850, y=500 -> x2=150, y2=500) y toca "Ver anuncio".
6. CORTACIRCUITOS DE INVENTARIO ("forbidden_screen"): Si por cualquier motivo aparece la pantalla de "Inventario" o equipamiento, devuelve EXCLUSIVAMENTE "screen_state": "forbidden_screen", "forbidden_screen": true, "in_shop_with_ad_button": false y "action": "wait" SIN TOCAR NADA.

REGLAS DE CIERRE DE ANUNCIOS Y VERIFICACIÓN DE PREMIO:
- Para cerrar anuncios en 2 etapas: si ves una flecha de avance (>>, >, ↓, →) o una X en cualquiera de las 4 esquinas, tócala ("screen_state": "ad_action_ready") para verificar después si aparece una segunda X. Nunca salgas del juego ni presiones Recientes mientras haya un anuncio en pantalla.
- MODAL OSCURO DE PREMIO OBTENIDO: si aparece una ventana emergente o superposición oscura de premio obtenido (como una bolsa que dice "10 zafiros"), NO devuelvas todavía "reward_confirmed". Devuelve "screen_state": "ad_action_ready", "action": "tap", "x": 500, "y": 500 para cerrar esa animación emergente y ver la tienda limpia e iluminada.
- SOLO devuelve "lobby" (o "reward_confirmed") cuando la tienda esté completamente despejada e iluminada, mostrando el nuevo saldo numérico (currency_balance) y/o el temporizador de enfriamiento activo (ej. "57min 9s" -> cooldown_active: true).

Instrucciones / Reglas específicas del juego:
$customRulesBlock

Ruta de navegación aprendida para este juego:
$routeBlock

Contexto actual: $currentState
Últimos 3 intentos (memoria de corto plazo):
$attemptsBlock

Recetas top 10 más frecuentes en memoria episódica (ads_memory.json):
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

    private fun parseCurrencyBalance(obj: JSONObject): Int {
        if (!obj.has("currency_balance") || obj.isNull("currency_balance")) return -1
        val raw = obj.opt("currency_balance") ?: return -1
        return when (raw) {
            is Number -> raw.toInt().let { if (it >= 0) it else -1 }
            is String -> {
                val trimmed = raw.trim()
                if (trimmed == "-1" || trimmed.isEmpty()) return -1
                val digits = trimmed.replace(Regex("[^0-9]"), "")
                digits.toIntOrNull() ?: -1
            }
            else -> -1
        }
    }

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
        val rawAction = obj.optString("action", "wait").trim().lowercase()
            .takeIf { it in VALID_ACTIONS } ?: "wait"
        val signature = obj.optString("ad_signature", "anuncio_desconocido").trim().ifEmpty { "anuncio_desconocido" }
        val balance = parseCurrencyBalance(obj)
        val cooldown = obj.optBoolean("cooldown_active", false)
        val cooldownSeconds = parseCooldownSeconds(obj)
        val forbiddenScreen = obj.optBoolean("forbidden_screen", false) || screenState == "forbidden_screen"
        val inShopWithAdButton = if (forbiddenScreen) false else obj.optBoolean("in_shop_with_ad_button", false)
        // Garantía defensiva: nunca devolver tap/swipe cuando se detecta una pantalla prohibida
        val action = if (forbiddenScreen) "wait" else rawAction

        // Fallback to x1/y1 if model emits legacy keys for swipe start
        val x = if (obj.has("x") && !obj.isNull("x")) {
            obj.optInt("x", 0)
        } else {
            obj.optInt("x1", 0)
        }.coerceIn(0, 1000)

        val y = if (obj.has("y") && !obj.isNull("y")) {
            obj.optInt("y", 0)
        } else {
            obj.optInt("y1", 0)
        }.coerceIn(0, 1000)

        val x2 = obj.optInt("x2", 0).coerceIn(0, 1000)
        val y2 = obj.optInt("y2", 0).coerceIn(0, 1000)
        val reason = obj.optString("reason", "Análisis completado.").trim()

        val normalizedJson = JSONObject().apply {
            put("screen_state", screenState)
            put("ad_signature", signature)
            put("currency_balance", balance)
            put("cooldown_active", cooldown)
            put("cooldown_seconds_remaining", cooldownSeconds)
            put("in_shop_with_ad_button", inShopWithAdButton)
            put("forbidden_screen", forbiddenScreen)
            put("action", action)
            put("x", x)
            put("y", y)
            put("x2", x2)
            put("y2", y2)
            put("reason", reason)
        }.toString(2)

        return VisionDecision(
            screenState = screenState,
            adSignature = signature,
            currencyBalance = balance,
            cooldownActive = cooldown,
            cooldownSecondsRemaining = cooldownSeconds,
            isInShopWithAdButton = inShopWithAdButton,
            forbiddenScreenDetected = forbiddenScreen,
            action = action,
            x = x,
            y = y,
            x2 = x2,
            y2 = y2,
            reason = reason,
            rawJson = normalizedJson,
            compressedSizeKb = compressed.sizeKb,
            compressedWidth = compressed.width,
            compressedHeight = compressed.height,
        )
    }

    private fun parseCooldownSeconds(obj: JSONObject): Int {
        if (!obj.has("cooldown_seconds_remaining") || obj.isNull("cooldown_seconds_remaining")) return 0
        val raw = obj.opt("cooldown_seconds_remaining") ?: return 0
        return when (raw) {
            is Number -> raw.toInt().coerceAtLeast(0)
            is String -> raw.trim().replace(Regex("[^0-9]"), "").toIntOrNull()?.coerceAtLeast(0) ?: 0
            else -> 0
        }
    }

    private data class CompressedImage(
        val base64Jpeg: String,
        val sizeKb: Int,
        val width: Int,
        val height: Int,
    )

    companion object {
        const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
        const val PHASE_EXPLORE = "explore"
        const val PHASE_PRE_AD_CHECK = "pre_ad_check"
        const val PHASE_POST_AD_VERIFY = "post_ad_verify"
        const val PHASE_FIXED_ROUTE_VERIFY = "fixed_route_verify"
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
            "forbidden_screen",
        )
        private val VALID_ACTIONS = setOf("wait", "tap", "swipe", "back")
    }
}
