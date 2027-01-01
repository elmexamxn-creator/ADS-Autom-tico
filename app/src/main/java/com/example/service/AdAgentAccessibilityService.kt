package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.provider.Settings
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.annotation.RequiresApi
import com.example.data.AdMemoryManager
import com.example.data.GameTarget
import com.example.network.GeminiVisionClient
import com.example.network.VisionDecision
import com.example.network.VisionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.abs

class AdAgentAccessibilityService : AccessibilityService() {

    private val visionClient by lazy { GeminiVisionClient() }
    private val memoryManager by lazy { AdMemoryManager(applicationContext) }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        CycleStateHolder.setAccessibilityConnected(true)
        CycleStateHolder.appendLog("Servicio de Accesibilidad conectado.")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Control driven by the autonomous vision loop during active cycles.
    }

    override fun onInterrupt() {
        CycleStateHolder.appendLog("Servicio de Accesibilidad interrumpido por el sistema.")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) {
            instance = null
        }
        CycleStateHolder.setAccessibilityConnected(false)
        CycleStateHolder.appendLog("Servicio de Accesibilidad desconectado.")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        CycleStateHolder.setAccessibilityConnected(false)
        super.onDestroy()
    }

    /**
     * Recorre secuencialmente únicamente los juegos activados en [games].
     * Máximo 18 pasos por juego para evitar bucles infinitos.
     */
    suspend fun runAutonomousCycle(
        games: List<GameTarget>,
        apiKey: String,
        modelName: String,
        onStatusUpdate: (notificationText: String) -> Unit,
    ): Int {
        var processedGames = 0

        for ((index, game) in games.withIndex()) {
            val gamePosition = index + 1
            val label = game.displayName.ifBlank { game.packageName.substringAfterLast('.') }
            val launchIntent = packageManager.getLaunchIntentForPackage(game.packageName)

            if (launchIntent == null) {
                CycleStateHolder.updateProgress(
                    status = "No se encontró intent lanzable para $label (${game.packageName}). Saltando…",
                    gameLabel = label,
                    gameIndex = gamePosition,
                    step = 0,
                )
                onStatusUpdate("Saltando $label (no instalado)")
                continue
            }

            processedGames++
            CycleStateHolder.updateProgress(
                status = "Abriendo $label ($gamePosition/${games.size})…",
                gameLabel = label,
                gameIndex = gamePosition,
                step = 0,
            )
            onStatusUpdate("Juego $gamePosition/${games.size}: abriendo $label…")

            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            startActivity(launchIntent)
            delay(INITIAL_LAUNCH_WAIT_MS)

            runSingleGameLoop(
                gameLabel = label,
                gameIndex = gamePosition,
                totalGames = games.size,
                apiKey = apiKey,
                modelName = modelName,
                onStatusUpdate = onStatusUpdate,
            )

            // Cierre limpio antes del siguiente juego
            CycleStateHolder.updateProgress(
                status = "Cerrando $label y volviendo a Inicio…",
                gameLabel = label,
                gameIndex = gamePosition,
            )
            performGlobalAction(GLOBAL_ACTION_HOME)
            delay(BETWEEN_GAMES_WAIT_MS)
        }

        return processedGames
    }

    private suspend fun runSingleGameLoop(
        gameLabel: String,
        gameIndex: Int,
        totalGames: Int,
        apiKey: String,
        modelName: String,
        onStatusUpdate: (String) -> Unit,
    ) {
        var currentState = "loading"
        val recentAttempts = ArrayList<String>(4)
        val successfulSteps = ArrayList<String>(6)
        var lastSignature = "anuncio_desconocido"

        var previousFingerprint: IntArray? = null
        var pendingTapCoords: Pair<Int, Int>? = null
        var pendingTapSignature: String? = null
        var pendingTapState: String? = null

        for (step in 1..MAX_STEPS_PER_GAME) {
            val bitmap = takeLiveScreenshot()
            if (bitmap == null) {
                CycleStateHolder.updateProgress(
                    status = "[$gameLabel #$step] No se pudo capturar pantalla. Reintentando…",
                    gameLabel = gameLabel,
                    gameIndex = gameIndex,
                    step = step,
                )
                delay(2_000L)
                continue
            }

            val currentFingerprint = computeFrameFingerprint(bitmap)

            // Si en el paso anterior hicimos un tap y la pantalla no cambió -> trampa detectada
            if (previousFingerprint != null && pendingTapCoords != null) {
                val changed = hasFrameChanged(previousFingerprint, currentFingerprint)
                if (!changed) {
                    val (tx, ty) = pendingTapCoords
                    val sig = pendingTapSignature ?: lastSignature
                    val trapNote = "trampa ($tx,$ty) ${pendingTapState ?: currentState}"
                    memoryManager.recordTrap(sig, trapNote)
                    CycleStateHolder.appendLog("Trampa aprendida en [$sig]: ($tx,$ty) no avanzó la pantalla.")
                } else {
                    val (tx, ty) = pendingTapCoords
                    successfulSteps.add("tocar ($tx,$ty)")
                }
                pendingTapCoords = null
                pendingTapSignature = null
                pendingTapState = null
            }

            previousFingerprint = currentFingerprint

            val knownSummary = memoryManager.getCompactSummary()
            onStatusUpdate("$gameLabel ($gameIndex/$totalGames) · Paso $step/$MAX_STEPS_PER_GAME: analizando…")

            when (
                val result = visionClient.analyzeScreenshot(
                    apiKey = apiKey,
                    bitmap = bitmap,
                    currentState = currentState,
                    recentAttempts = recentAttempts,
                    knownPatternsSummary = knownSummary,
                    modelName = modelName,
                )
            ) {
                is VisionResult.Error -> {
                    CycleStateHolder.updateProgress(
                        status = "[$gameLabel #$step] ${result.message}",
                        gameLabel = gameLabel,
                        gameIndex = gameIndex,
                        step = step,
                    )
                    delay(3_000L)
                }

                is VisionResult.Success -> {
                    val decision = result.decision
                    lastSignature = decision.adSignature
                    currentState = decision.screenState

                    val attemptEntry = "${decision.screenState} -> ${decision.action}(${decision.x},${decision.y}) [${decision.adSignature}]"
                    recentAttempts.add(attemptEntry)
                    if (recentAttempts.size > 3) recentAttempts.removeAt(0)

                    // Guardamos una copia compacta para previsualización en vivo sin filtrar hardware buffers
                    val previewBitmap = createPreviewCopy(bitmap)
                    CycleStateHolder.updateLiveVision(
                        screenshot = previewBitmap,
                        decision = decision,
                        recentAttempts = recentAttempts.toList(),
                        step = step,
                        gameLabel = gameLabel,
                    )
                    onStatusUpdate("$gameLabel · $step/$MAX_STEPS_PER_GAME: ${decision.screenState} → ${decision.action}")

                    if (handleDecision(decision, gameLabel, successfulSteps) { tx, ty ->
                            pendingTapCoords = tx to ty
                            pendingTapSignature = decision.adSignature
                            pendingTapState = decision.screenState
                        }
                    ) {
                        // reward_confirmed -> guardar receta exitosa y salir de este juego
                        val stepsText = successfulSteps.joinToString(" -> ").ifBlank { "esperar -> recompensa" }
                        memoryManager.recordSuccess(lastSignature, stepsText)
                        CycleStateHolder.appendLog("Éxito guardado en ads_memory.json para [$lastSignature].")
                        bitmap.recycle()
                        return
                    }
                }
            }

            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }

        CycleStateHolder.updateProgress(
            status = "Límite de $MAX_STEPS_PER_GAME pasos alcanzado en $gameLabel.",
            gameLabel = gameLabel,
            gameIndex = gameIndex,
            step = MAX_STEPS_PER_GAME,
        )
    }

    /**
     * Ejecuta la acción indicada por Gemini.
     * Devuelve true cuando se confirmó la recompensa y debe finalizarse el juego actual.
     */
    private suspend fun handleDecision(
        decision: VisionDecision,
        gameLabel: String,
        successfulSteps: MutableList<String>,
        onTapDispatched: (Int, Int) -> Unit,
    ): Boolean {
        return when (decision.screenState) {
            "reward_confirmed" -> {
                CycleStateHolder.appendLog("[$gameLabel] Recompensa confirmada (${decision.adSignature}).")
                performGlobalAction(GLOBAL_ACTION_RECENTS)
                delay(600L)
                performGlobalAction(GLOBAL_ACTION_HOME)
                delay(800L)
                true
            }

            "external_app" -> {
                CycleStateHolder.appendLog("[$gameLabel] App externa detectada -> GLOBAL_ACTION_BACK.")
                performGlobalAction(GLOBAL_ACTION_BACK)
                successfulSteps.add("atras (app externa)")
                delay(2_200L)
                false
            }

            else -> {
                when (decision.action) {
                    "tap" -> {
                        val tapped = performNormalizedTap(decision.x, decision.y)
                        if (tapped) {
                            onTapDispatched(decision.x, decision.y)
                        } else {
                            CycleStateHolder.appendLog("[$gameLabel] Falló dispatchGesture en (${decision.x},${decision.y}).")
                        }
                        delay(AFTER_TAP_WAIT_MS)
                    }

                    "back" -> {
                        performGlobalAction(GLOBAL_ACTION_BACK)
                        successfulSteps.add("atras")
                        delay(2_000L)
                    }

                    else -> {
                        val waitMs = when (decision.screenState) {
                            "ad_playing" -> 4_000L
                            "loading" -> 3_000L
                            else -> 2_200L
                        }
                        successfulSteps.add("esperar ${waitMs / 1000}s")
                        delay(waitMs)
                    }
                }
                false
            }
        }
    }

    private suspend fun takeLiveScreenshot(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            CycleStateHolder.appendLog("takeScreenshot requiere Android 11 (API 30) o superior.")
            return null
        }
        return withTimeoutOrNull(SCREENSHOT_TIMEOUT_MS) {
            captureScreenshotApi30()
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun captureScreenshotApi30(): Bitmap? = suspendCancellableCoroutine { cont ->
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val bitmap = runCatching {
                            screenshot.hardwareBuffer.use { hwBuffer ->
                                val wrapped = Bitmap.wrapHardwareBuffer(hwBuffer, screenshot.colorSpace)
                                    ?: return@use null
                                val softCopy = wrapped.copy(Bitmap.Config.ARGB_8888, false)
                                wrapped.recycle()
                                softCopy
                            }
                        }.getOrNull()
                        if (cont.isActive) cont.resume(bitmap)
                    }

                    override fun onFailure(errorCode: Int) {
                        CycleStateHolder.appendLog("Error de captura (código $errorCode).")
                        if (cont.isActive) cont.resume(null)
                    }
                },
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            CycleStateHolder.appendLog("Excepción al capturar pantalla: ${t.localizedMessage}")
            if (cont.isActive) cont.resume(null)
        }
    }

    private suspend fun performNormalizedTap(normX: Int, normY: Int): Boolean {
        val (screenW, screenH) = getDisplayDimensions()
        val px = (normX.coerceIn(0, 1000) / 1000f * screenW).coerceIn(1f, (screenW - 1).toFloat())
        val py = (normY.coerceIn(0, 1000) / 1000f * screenH).coerceIn(1f, (screenH - 1).toFloat())

        val path = Path().apply { moveTo(px, py) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 90L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        return withTimeoutOrNull(3_000L) {
            suspendCancellableCoroutine { cont ->
                val accepted = dispatchGesture(
                    gesture,
                    object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(true)
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(false)
                        }
                    },
                    null,
                )
                if (!accepted && cont.isActive) {
                    cont.resume(false)
                }
            }
        } ?: false
    }

    private fun getDisplayDimensions(): Pair<Int, Int> {
        val wm = getSystemService(WindowManager::class.java)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            val bounds = wm.currentWindowMetrics.bounds
            bounds.width().coerceAtLeast(1) to bounds.height().coerceAtLeast(1)
        } else {
            val dm = resources.displayMetrics
            dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
        }
    }

    private fun computeFrameFingerprint(bitmap: Bitmap): IntArray {
        val sampleSize = 12
        val scaled = Bitmap.createScaledBitmap(bitmap, sampleSize, sampleSize, false)
        val pixels = IntArray(sampleSize * sampleSize)
        scaled.getPixels(pixels, 0, sampleSize, 0, 0, sampleSize, sampleSize)
        if (scaled !== bitmap) scaled.recycle()
        return pixels
    }

    private fun hasFrameChanged(previous: IntArray, current: IntArray): Boolean {
        if (previous.size != current.size || previous.isEmpty()) return true
        var diffSum = 0L
        for (i in previous.indices) {
            val p = previous[i]
            val c = current[i]
            val dr = abs(((p shr 16) and 0xFF) - ((c shr 16) and 0xFF))
            val dg = abs(((p shr 8) and 0xFF) - ((c shr 8) and 0xFF))
            val db = abs((p and 0xFF) - (c and 0xFF))
            diffSum += (dr + dg + db)
        }
        val avgChannelDiff = diffSum.toFloat() / (previous.size * 3f)
        return avgChannelDiff > FRAME_CHANGE_THRESHOLD
    }

    private fun createPreviewCopy(source: Bitmap): Bitmap {
        val maxPreviewWidth = 540
        return if (source.width > maxPreviewWidth) {
            val ratio = maxPreviewWidth.toFloat() / source.width.toFloat()
            val targetH = (source.height * ratio).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(source, maxPreviewWidth, targetH, true)
        } else {
            source.copy(Bitmap.Config.ARGB_8888, false)
        }
    }

    companion object {
        const val MAX_STEPS_PER_GAME = CycleStateHolder.MAX_STEPS_PER_GAME
        private const val SCREENSHOT_TIMEOUT_MS = 8_000L
        private const val INITIAL_LAUNCH_WAIT_MS = 4_500L
        private const val AFTER_TAP_WAIT_MS = 3_200L
        private const val BETWEEN_GAMES_WAIT_MS = 1_500L
        private const val FRAME_CHANGE_THRESHOLD = 4.5f

        @Volatile
        var instance: AdAgentAccessibilityService? = null
            private set

        fun isServiceEnabled(context: Context): Boolean {
            if (instance != null) return true
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return false
            val expected = ComponentName(context, AdAgentAccessibilityService::class.java).flattenToString()
            return enabledServices.split(':').any { it.equals(expected, ignoreCase = true) }
        }
    }
}
