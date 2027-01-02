package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import com.example.data.AdMemoryManager
import com.example.data.GameTarget
import com.example.data.LocalRouteStep
import com.example.data.PreferencesManager
import com.example.network.GeminiVisionClient
import com.example.network.VisionDecision
import com.example.network.VisionResult
import com.example.receiver.HourlyAlarmReceiver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.random.Random

data class CycleOutcome(
    val processedGames: Int,
    val nextAlarmDelaySeconds: Long? = null,
    val safetyShutdown: Boolean = false,
    val safetyMessage: String = "",
)

private data class GameRunOutcome(
    val cooldownDelaySeconds: Long? = null,
    val safetyShutdown: Boolean = false,
    val safetyMessage: String = "",
    val alreadyClosedViaRecents: Boolean = false,
)

class AdAgentAccessibilityService : AccessibilityService() {

    private val visionClient by lazy { GeminiVisionClient() }
    private val memoryManager by lazy { AdMemoryManager(applicationContext) }
    private val overlayScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var testRouteJob: Job? = null

    @Volatile
    private var emergencyStopRequested = false

    @Volatile
    private var isExecutionPaused = false

    @Volatile
    private var pendingStepJumpDelta = 0

    @Volatile
    private var activePackageName: String = ""

    @Volatile
    private var activeInShopContext: Boolean = false

    @Volatile
    private var activeDuringAd: Boolean = false

    @Volatile
    private var lastHardBlockMessage: String? = null

    private val liveAuditOverlay: LiveAuditOverlay by lazy {
        LiveAuditOverlay(
            context = this,
            onEmergencyStop = {
                triggerEmergencyStop()
            },
            onTogglePause = {
                isExecutionPaused = !isExecutionPaused
                liveAuditOverlay.setPausedState(isExecutionPaused)
                CycleStateHolder.appendLog(
                    if (isExecutionPaused) "Ejecución pausada desde la barra flotante."
                    else "Ejecución reanudada desde la barra flotante."
                )
            },
            onStepPrev = {
                pendingStepJumpDelta = -1
                CycleStateHolder.appendLog("Saltando al paso anterior…")
            },
            onStepNext = {
                pendingStepJumpDelta = 1
                CycleStateHolder.appendLog("Saltando al paso siguiente…")
            },
        )
    }

    private val recordOverlay by lazy {
        RecordRouteOverlay(
            context = this,
            onForwardTap = { x, y, onDone ->
                overlayScope.launch {
                    runCatching { performNormalizedTap(x, y, showIndicator = false, enforceHardBlock = false) }
                    onDone()
                }
            },
            onForwardSwipe = { x1, y1, x2, y2, onDone ->
                overlayScope.launch {
                    runCatching { performNormalizedSwipe(x1, y1, x2, y2, SWIPE_DURATION_MS, showIndicator = false) }
                    onDone()
                }
            },
            onForwardBack = {
                performGlobalAction(GLOBAL_ACTION_BACK)
            },
            onForwardHome = {
                performGlobalAction(GLOBAL_ACTION_HOME)
            },
            onCaptureScreenshot = { callback ->
                overlayScope.launch {
                    val bitmap = takeLiveScreenshot()
                    callback(bitmap)
                }
            },
            onSaveTemplate = { pkg, cropped ->
                memoryManager.saveTemplateBitmap(pkg, cropped)
            },
            onSaved = { pkg, gameName, steps, adCoords ->
                memoryManager.saveFixedUserRoute(
                    packageName = pkg,
                    gameName = gameName,
                    steps = steps,
                    adButtonCoords = adCoords,
                )
                val imgCount = steps.count { it.action == "find_image" }
                val imgInfo = if (imgCount > 0) " ($imgCount por imagen)" else ""
                val adInfo = if (adCoords.isNotBlank()) " • Ver anuncio: $adCoords" else ""
                CycleStateHolder.appendLog(
                    "Ruta fija guardada para $gameName: ${steps.size} pasos$imgInfo$adInfo."
                )
                returnToAdAgent()
            },
            onCancelled = {
                CycleStateHolder.appendLog("Grabación de ruta fija cancelada.")
                returnToAdAgent()
            },
        )
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        CycleStateHolder.setAccessibilityConnected(true)
        CycleStateHolder.appendLog("Servicio de Accesibilidad conectado.")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Durante la grabación manual se usa el overlay transparente; TYPE_VIEW_CLICKED queda como soporte pasivo.
    }

    override fun onInterrupt() {
        CycleStateHolder.appendLog("Servicio de Accesibilidad interrumpido por el sistema.")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        liveAuditOverlay.dismiss()
        recordOverlay.dismiss()
        if (instance === this) {
            instance = null
        }
        CycleStateHolder.setAccessibilityConnected(false)
        CycleStateHolder.appendLog("Servicio de Accesibilidad desconectado.")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        testRouteJob?.cancel()
        liveAuditOverlay.dismiss()
        recordOverlay.dismiss()
        overlayScope.cancel()
        if (instance === this) {
            instance = null
        }
        CycleStateHolder.setAccessibilityConnected(false)
        super.onDestroy()
    }

    fun triggerEmergencyStop() {
        emergencyStopRequested = true
        isExecutionPaused = false
        pendingStepJumpDelta = 0
        testRouteJob?.cancel()
        testRouteJob = null
        liveAuditOverlay.dismiss()
        CycleStateHolder.appendLog("DETENER: Freno de emergencia activado desde la barra flotante.")
        val stopIntent = Intent(this, CycleForegroundService::class.java).apply {
            action = CycleForegroundService.ACTION_STOP_CYCLE
        }
        runCatching { startService(stopIntent) }
    }

    fun startRecordingRoute(packageName: String, gameName: String): Boolean {
        testRouteJob?.cancel()
        liveAuditOverlay.dismiss()
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName) ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        startActivity(launchIntent)
        CycleStateHolder.appendLog("Iniciando grabación manual de ruta fija para $gameName…")
        recordOverlay.show(packageName, gameName)
        return true
    }

    /**
     * Prueba la ruta fija de forma 100% local (0 llamadas a Gemini y sin tocar "Ver anuncio").
     */
    fun testFixedRoute(packageName: String, gameName: String): Boolean {
        val steps = memoryManager.getFixedUserRoute(packageName)
        if (steps.isEmpty()) return false
        if (packageManager.getLaunchIntentForPackage(packageName) == null) return false

        val repeatCount = PreferencesManager(applicationContext)
            .loadGames()
            .firstOrNull { it.packageName.equals(packageName, ignoreCase = true) }
            ?.repeatCount
            ?.coerceIn(1, 50)
            ?: 1

        emergencyStopRequested = false
        isExecutionPaused = false
        pendingStepJumpDelta = 0
        lastHardBlockMessage = null
        testRouteJob?.cancel()
        testRouteJob = overlayScope.launch {
            val label = gameName.ifBlank { packageName.substringAfterLast('.') }
            activePackageName = packageName
            activeInShopContext = false
            activeDuringAd = false
            CycleStateHolder.startAuditSession(clearPrevious = true)
            liveAuditOverlay.updateExecutionState(
                step = 0,
                total = steps.size,
                statusLabel = "Modo: Ruta Fija • $label",
                paused = false,
            )
            CycleStateHolder.appendLog(
                "[$label] Prueba local de ruta fija iniciada (${steps.size} pasos × $repeatCount rep., 0 llamadas a Gemini, sin tocar Ver anuncio)."
            )
            CycleStateHolder.updateProgress(
                status = "Probando ruta fija de $label (${steps.size} pasos locales)…",
                gameLabel = label,
                gameIndex = 1,
                step = 0,
            )
            try {
                launchGame(packageName)
                val initialDelay = if (steps.firstOrNull()?.action == "wait") 600L else 2_000L
                delay(initialDelay)
                var completed = true
                for (rep in 1..repeatCount) {
                    if (!currentCoroutineContext().isActive || emergencyStopRequested) {
                        completed = false
                        break
                    }
                    if (repeatCount > 1) {
                        CycleStateHolder.appendLog("[$label] Repetición $rep/$repeatCount del script local.")
                    }
                    completed = replayLocalSteps(
                        steps = steps,
                        gameLabel = label,
                        origin = if (repeatCount > 1) "Ruta Fija ($rep/$repeatCount)" else "Ruta Fija",
                        captureAudit = true,
                    )
                    if (!completed || lastHardBlockMessage != null || emergencyStopRequested) break
                }
                val blockMsg = lastHardBlockMessage
                if (blockMsg != null) {
                    closeCurrentGameViaRecents(label, 1)
                    CycleStateHolder.finishCycle(blockMsg)
                } else if (emergencyStopRequested) {
                    CycleStateHolder.appendLog("[$label] Prueba de ruta fija detenida por el usuario.")
                } else if (completed) {
                    CycleStateHolder.appendLog(
                        "[$label] Prueba de ruta fija finalizada. Revisa la pestaña Auditoría para ver capturas y toques."
                    )
                    CycleStateHolder.updateProgress(
                        status = "Prueba de ruta fija de $label finalizada (0 tokens).",
                        gameLabel = label,
                        gameIndex = 1,
                        step = steps.size,
                    )
                }
            } finally {
                isExecutionPaused = false
                pendingStepJumpDelta = 0
                liveAuditOverlay.dismiss()
            }
        }
        return true
    }

    /**
     * Prueba un único paso del editor visual de forma 100% local (útil para el botón ▶ en cada tarjeta).
     */
    fun testSingleRouteStep(packageName: String, gameName: String, step: LocalRouteStep): Boolean {
        if (packageManager.getLaunchIntentForPackage(packageName) == null) return false

        emergencyStopRequested = false
        isExecutionPaused = false
        pendingStepJumpDelta = 0
        lastHardBlockMessage = null
        testRouteJob?.cancel()
        testRouteJob = overlayScope.launch {
            val label = gameName.ifBlank { packageName.substringAfterLast('.') }
            val stepLabel = step.label.ifBlank { step.action.uppercase() }
            activePackageName = packageName
            activeInShopContext = false
            activeDuringAd = false
            CycleStateHolder.startAuditSession(clearPrevious = false)
            liveAuditOverlay.updateExecutionState(
                step = 1,
                total = 1,
                statusLabel = "Probando: $stepLabel",
                paused = false,
            )
            CycleStateHolder.appendLog("[$label] Prueba individual del paso: $stepLabel (0 tokens).")
            try {
                launchGame(packageName)
                delay(1_800L)
                val ok = replayLocalSteps(
                    steps = listOf(step),
                    gameLabel = label,
                    origin = "Prueba Paso",
                    captureAudit = true,
                )
                val blockMsg = lastHardBlockMessage
                if (blockMsg != null) {
                    CycleStateHolder.appendLog(blockMsg)
                } else if (ok) {
                    CycleStateHolder.appendLog("[$label] Paso \"$stepLabel\" completado correctamente.")
                } else if (!emergencyStopRequested) {
                    CycleStateHolder.appendLog("[$label] Paso \"$stepLabel\" no completado.")
                }
            } finally {
                isExecutionPaused = false
                pendingStepJumpDelta = 0
                liveAuditOverlay.dismiss()
            }
        }
        return true
    }

    fun returnHome() {
        liveAuditOverlay.dismiss()
        performGlobalAction(GLOBAL_ACTION_HOME)
    }

    private fun returnToAdAgent() {
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        runCatching { startActivity(intent) }
    }

    /**
     * Recorre secuencialmente únicamente los juegos activados en [games].
     * Si el juego tiene `fixed_user_route`, ejecuta MODO RUTA FIJA ESTRICTA (cero improvisación en menús).
     */
    suspend fun runAutonomousCycle(
        games: List<GameTarget>,
        apiKey: String,
        modelName: String,
        onStatusUpdate: (notificationText: String) -> Unit,
    ): CycleOutcome {
        emergencyStopRequested = false
        isExecutionPaused = false
        pendingStepJumpDelta = 0
        lastHardBlockMessage = null
        var processedGames = 0
        var minCooldownDelaySeconds: Long? = null
        liveAuditOverlay.updateExecutionState(
            step = 0,
            total = 0,
            statusLabel = "Iniciando ciclo (${games.size} juegos)…",
            paused = false,
        )

        try {
            for ((index, game) in games.withIndex()) {
                if (!currentCoroutineContext().isActive || emergencyStopRequested) break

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

                activePackageName = game.packageName
                activeInShopContext = false
                activeDuringAd = false
                processedGames++
                val fixedRoute = memoryManager.getFixedUserRoute(game.packageName)

                val runResult = if (fixedRoute.isNotEmpty()) {
                    liveAuditOverlay.showOrUpdateBar("Modo: Ruta Fija • $label")
                    CycleStateHolder.updateProgress(
                        status = "Modo ruta fija estricta para $label (${fixedRoute.size} pasos)…",
                        gameLabel = label,
                        gameIndex = gamePosition,
                        step = 0,
                    )
                    onStatusUpdate("Juego $gamePosition/${games.size}: ruta fija en $label…")
                    runStrictFixedRouteGameLoop(
                        game = game,
                        gameLabel = label,
                        gameIndex = gamePosition,
                        totalGames = games.size,
                        fixedRoute = fixedRoute,
                        apiKey = apiKey,
                        modelName = modelName,
                        onStatusUpdate = onStatusUpdate,
                    )
                } else {
                    liveAuditOverlay.showOrUpdateBar("Modo: Gemini • $label")
                    CycleStateHolder.updateProgress(
                        status = "Abriendo $label ($gamePosition/${games.size})…",
                        gameLabel = label,
                        gameIndex = gamePosition,
                        step = 0,
                    )
                    onStatusUpdate("Juego $gamePosition/${games.size}: abriendo $label…")

                    launchGame(game.packageName)
                    delay(INITIAL_LAUNCH_WAIT_MS)

                    runSingleGameLoop(
                        game = game,
                        gameLabel = label,
                        gameIndex = gamePosition,
                        totalGames = games.size,
                        apiKey = apiKey,
                        modelName = modelName,
                        onStatusUpdate = onStatusUpdate,
                    )
                }

                if (runResult.safetyShutdown) {
                    return CycleOutcome(
                        processedGames = processedGames,
                        nextAlarmDelaySeconds = null,
                        safetyShutdown = true,
                        safetyMessage = runResult.safetyMessage,
                    )
                }

                if (emergencyStopRequested) break

                val gameCooldownDelay = runResult.cooldownDelaySeconds
                if (gameCooldownDelay != null && gameCooldownDelay > 0L) {
                    minCooldownDelaySeconds = if (minCooldownDelaySeconds == null) {
                        gameCooldownDelay
                    } else {
                        minOf(minCooldownDelaySeconds, gameCooldownDelay)
                    }
                }

                if (!runResult.alreadyClosedViaRecents && currentCoroutineContext().isActive) {
                    closeCurrentGameViaRecents(label, gamePosition)
                }
                delay(BETWEEN_GAMES_WAIT_MS)
            }
        } finally {
            liveAuditOverlay.dismiss()
        }

        return CycleOutcome(
            processedGames = processedGames,
            nextAlarmDelaySeconds = minCooldownDelaySeconds,
        )
    }

    /**
     * Ejecución rígida de la ruta fija grabada por el usuario:
     * - 0 llamadas a Gemini durante la navegación.
     * - Prohibición absoluta de tap/swipe improvisados en menús del juego.
     * - 1er fallo de verificación: cierra en Recientes y reintenta desde cero.
     * - 2do fallo de verificación: cierra en Recientes, cancela alarmas y apaga el agente.
     */
    private suspend fun runStrictFixedRouteGameLoop(
        game: GameTarget,
        gameLabel: String,
        gameIndex: Int,
        totalGames: Int,
        fixedRoute: List<LocalRouteStep>,
        apiKey: String,
        modelName: String,
        onStatusUpdate: (String) -> Unit,
    ): GameRunOutcome {
        val maxAttempts = 2
        for (attempt in 1..maxAttempts) {
            if (!currentCoroutineContext().isActive) return GameRunOutcome()

            CycleStateHolder.appendLog(
                "[$gameLabel] Ruta fija (intento $attempt/$maxAttempts): abriendo juego y ejecutando ${fixedRoute.size} pasos locales…"
            )
            onStatusUpdate("$gameLabel ($gameIndex/$totalGames) · Ruta fija ($attempt/$maxAttempts)")
            launchGame(game.packageName)
            // Si el primer paso ya es WAIT, solo esperamos un margen mínimo para lanzar la actividad
            val initialDelay = if (fixedRoute.firstOrNull()?.action == "wait") 600L else 2_000L
            delay(initialDelay)

            activePackageName = game.packageName
            activeInShopContext = false
            activeDuringAd = false
            replayLocalSteps(
                steps = fixedRoute,
                gameLabel = gameLabel,
                origin = "Ruta Fija",
                captureAudit = true,
            )
            lastHardBlockMessage?.let { blockMsg ->
                closeCurrentGameViaRecents(gameLabel, gameIndex)
                return GameRunOutcome(
                    safetyShutdown = true,
                    safetyMessage = blockMsg,
                    alreadyClosedViaRecents = true,
                )
            }
            if (emergencyStopRequested) return GameRunOutcome()

            // Verificación estricta de llegada a la tienda frente a "Ver anuncio"
            var verifyDecision: VisionDecision? = null
            var loadingChecks = 0
            while (currentCoroutineContext().isActive) {
                val bitmap = takeLiveScreenshot()
                if (bitmap == null) {
                    delay(1_500L)
                    continue
                }
                val result = visionClient.analyzeScreenshot(
                    apiKey = apiKey,
                    bitmap = bitmap,
                    currentState = "lobby",
                    recentAttempts = emptyList(),
                    knownPatternsSummary = memoryManager.getCompactSummary(AdMemoryManager.MAX_SUMMARY_PATTERNS),
                    modelName = modelName,
                    gameName = gameLabel,
                    gameInstructions = game.instructions,
                    gameRouteSummary = "RUTA FIJA ACTIVA: prohibido improvisar toques en menús.",
                    initialBalance = -1,
                    sawAd = false,
                    phase = GeminiVisionClient.PHASE_FIXED_ROUTE_VERIFY,
                )
                when (result) {
                    is VisionResult.Error -> {
                        CycleStateHolder.appendLog("[$gameLabel] Error verificando ruta fija: ${result.message}")
                        bitmap.recycle()
                        break
                    }
                    is VisionResult.Success -> {
                        val decision = result.decision
                        val preview = createPreviewCopy(bitmap)
                        CycleStateHolder.updateLiveVision(
                            screenshot = preview,
                            decision = decision,
                            recentAttempts = listOf("fixed_route_verify -> shop=${decision.isInShopWithAdButton} forbidden=${decision.forbiddenScreenDetected}"),
                            step = attempt,
                            gameLabel = gameLabel,
                            initialBalance = decision.currencyBalance,
                            currentBalance = decision.currencyBalance,
                            sawAd = false,
                        )
                        bitmap.recycle()

                        if (decision.screenState == "loading" && loadingChecks < MAX_LOCAL_LOADING_CHECKS) {
                            loadingChecks++
                            CycleStateHolder.appendLog("[$gameLabel] Pantalla cargando tras ruta fija ($loadingChecks/$MAX_LOCAL_LOADING_CHECKS). Esperando 3s…")
                            delay(3_000L)
                            continue
                        }
                        verifyDecision = decision
                        break
                    }
                }
            }

            if (verifyDecision == null) {
                // Fallo de captura/red: aplicar política de seguridad de 2 intentos sin tocar nada
                closeCurrentGameViaRecents(gameLabel, gameIndex)
                if (attempt < maxAttempts) {
                    CycleStateHolder.appendLog("[$gameLabel] No se pudo verificar la tienda (intento 1/2). Reintentando desde cero…")
                    delay(1_500L)
                    continue
                }
                HourlyAlarmReceiver.cancelCycle(applicationContext)
                CycleStateHolder.appendLog(SAFETY_SHUTDOWN_MESSAGE)
                return GameRunOutcome(
                    safetyShutdown = true,
                    safetyMessage = SAFETY_SHUTDOWN_MESSAGE,
                    alreadyClosedViaRecents = true,
                )
            }

            // Verificar si está estrictamente en la tienda limpia frente a "Ver anuncio"
            val inValidShop = verifyDecision.isInShopWithAdButton &&
                !verifyDecision.forbiddenScreenDetected &&
                verifyDecision.screenState == "lobby"

            if (!inValidShop) {
                // PROHIBIDO tocar nada. Cerrar inmediatamente en Recientes.
                val forbiddenLabel = if (verifyDecision.screenState == "forbidden_screen" || verifyDecision.forbiddenScreenDetected) {
                    "Pantalla prohibida (Inventario/Equipamiento/Modal)"
                } else {
                    "Ruta fija desfasada (${verifyDecision.screenState})"
                }
                closeCurrentGameViaRecents(gameLabel, gameIndex)
                if (attempt < maxAttempts) {
                    CycleStateHolder.appendLog(
                        "[$gameLabel] Cortacircuitos fallo #1: $forbiddenLabel — ${verifyDecision.reason}. Cerrado en Recientes; reiniciando desde cero…"
                    )
                    delay(1_500L)
                    continue
                }
                HourlyAlarmReceiver.cancelCycle(applicationContext)
                CycleStateHolder.appendLog(SAFETY_SHUTDOWN_MESSAGE)
                return GameRunOutcome(
                    safetyShutdown = true,
                    safetyMessage = SAFETY_SHUTDOWN_MESSAGE,
                    alreadyClosedViaRecents = true,
                )
            }

            // Si ya está en enfriamiento activo en la tienda
            if (verifyDecision.cooldownActive) {
                val delaySec = computeCooldownAlarmDelay(verifyDecision.cooldownSecondsRemaining)
                CycleStateHolder.appendLog(
                    "[$gameLabel] Enfriamiento activo en tienda (${verifyDecision.cooldownSecondsRemaining}s). Cerrando en Recientes…"
                )
                return GameRunOutcome(cooldownDelaySeconds = delaySec)
            }

            val initialBalance = verifyDecision.currencyBalance
            val fixedAdCoords = memoryManager.getFixedAdButtonCoords(game.packageName)
            if (fixedAdCoords == null) {
                CycleStateHolder.appendLog(
                    "[$gameLabel] Faltan coordenadas fijas del botón \"Ver anuncio\" (ad_button_coords). Prohibido improvisar."
                )
                closeCurrentGameViaRecents(gameLabel, gameIndex)
                if (attempt < maxAttempts) {
                    delay(1_500L)
                    continue
                }
                HourlyAlarmReceiver.cancelCycle(applicationContext)
                CycleStateHolder.appendLog(SAFETY_SHUTDOWN_MESSAGE)
                return GameRunOutcome(
                    safetyShutdown = true,
                    safetyMessage = SAFETY_SHUTDOWN_MESSAGE,
                    alreadyClosedViaRecents = true,
                )
            }

            // Tocar ÚNICAMENTE las coordenadas fijas del botón "Ver anuncio"
            activeInShopContext = true
            activeDuringAd = false
            liveAuditOverlay.showOrUpdateBar("Ejecutando: TAP(${fixedAdCoords.first}, ${fixedAdCoords.second}) • Ver anuncio")
            CycleStateHolder.appendLog(
                "[$gameLabel] Tienda verificada (initialBalance=$initialBalance). Tocando botón fijo \"Ver anuncio\" en (${fixedAdCoords.first},${fixedAdCoords.second})."
            )
            val preAdThumb = takeLiveScreenshot()?.let { snap ->
                createPreviewCopy(snap).also { snap.recycle() }
            }
            CycleStateHolder.recordAuditEntry(
                gameLabel = gameLabel,
                screenState = "lobby",
                actionText = "TAP(${fixedAdCoords.first},${fixedAdCoords.second})",
                actionType = "tap",
                x = fixedAdCoords.first,
                y = fixedAdCoords.second,
                origin = "Ruta Fija",
                reason = "Botón fijo \"Ver anuncio\" (saldo inicial=$initialBalance)",
                screenshot = preAdThumb,
            )
            performNormalizedTap(fixedAdCoords.first, fixedAdCoords.second)
            lastHardBlockMessage?.let { blockMsg ->
                closeCurrentGameViaRecents(gameLabel, gameIndex)
                return GameRunOutcome(
                    safetyShutdown = true,
                    safetyMessage = blockMsg,
                    alreadyClosedViaRecents = true,
                )
            }
            if (emergencyStopRequested) return GameRunOutcome()
            delay(AFTER_AD_TRIGGER_WAIT_MS)

            // Intentar resolver el anuncio 100% local con el mejor patrón guardado
            activeDuringAd = true
            val bestPattern = memoryManager.getBestAdPattern()
            var usedLocalPatternSig: String? = null
            if (bestPattern != null) {
                usedLocalPatternSig = bestPattern.adSignature
                CycleStateHolder.appendLog(
                    "[$gameLabel] Resolviendo anuncio 100% local con patrón [${bestPattern.adSignature}] (ok=${bestPattern.successCount})."
                )
                replayLocalSteps(
                    steps = bestPattern.localCloseSteps,
                    gameLabel = gameLabel,
                    origin = "Ruta Fija",
                    captureAudit = true,
                )
                delay(REWARD_MODAL_WAIT_MS)
            }

            // Verificar finalBalance > initialBalance; si sigue dentro del anuncio, permitir a Gemini cerrar SOLO el anuncio
            val adOutcome = verifyOrCloseAdStrictly(
                game = game,
                gameLabel = gameLabel,
                gameIndex = gameIndex,
                apiKey = apiKey,
                modelName = modelName,
                initialBalance = initialBalance,
                usedLocalPatternSig = usedLocalPatternSig,
                onStatusUpdate = onStatusUpdate,
            )
            return adOutcome
        }

        HourlyAlarmReceiver.cancelCycle(applicationContext)
        CycleStateHolder.appendLog(SAFETY_SHUTDOWN_MESSAGE)
        return GameRunOutcome(
            safetyShutdown = true,
            safetyMessage = SAFETY_SHUTDOWN_MESSAGE,
            alreadyClosedViaRecents = true,
        )
    }

    /**
     * Verifica el saldo final tras un anuncio dentro de modo Ruta Fija Estricta.
     * Permite a Gemini ayudar a cerrar ÚNICAMENTE anuncios o modales de recompensa,
     * pero tiene TERMINANTEMENTE PROHIBIDO tocar menús del juego.
     */
    private suspend fun verifyOrCloseAdStrictly(
        game: GameTarget,
        gameLabel: String,
        gameIndex: Int,
        apiKey: String,
        modelName: String,
        initialBalance: Int,
        usedLocalPatternSig: String?,
        onStatusUpdate: (String) -> Unit,
    ): GameRunOutcome {
        val startMs = System.currentTimeMillis()
        var step = 0
        var lastSignature = "anuncio_desconocido"
        val adCloseSteps = ArrayList<LocalRouteStep>(MAX_LOCAL_STEPS)
        val successfulSteps = ArrayList<String>(12)
        val recentAttempts = ArrayList<String>(4)
        var phase = GeminiVisionClient.PHASE_POST_AD_VERIFY

        while (currentCoroutineContext().isActive) {
            if (System.currentTimeMillis() - startMs >= GAME_SAFETY_TIMEOUT_MS) {
                CycleStateHolder.appendLog("[$gameLabel] Tiempo máximo de anuncio alcanzado en modo ruta fija.")
                return GameRunOutcome()
            }

            step++
            val bitmap = takeLiveScreenshot()
            if (bitmap == null) {
                delay(2_000L)
                continue
            }

            val result = visionClient.analyzeScreenshot(
                apiKey = apiKey,
                bitmap = bitmap,
                currentState = if (phase == GeminiVisionClient.PHASE_POST_AD_VERIFY) "lobby" else "ad_playing",
                recentAttempts = recentAttempts,
                knownPatternsSummary = memoryManager.getCompactSummary(AdMemoryManager.MAX_SUMMARY_PATTERNS),
                modelName = modelName,
                gameName = gameLabel,
                gameInstructions = game.instructions,
                gameRouteSummary = "MODO RUTA FIJA: solo cerrar anuncio o modal de premio. PROHIBIDO tocar menús del juego.",
                initialBalance = initialBalance,
                sawAd = true,
                phase = phase,
            )
            phase = GeminiVisionClient.PHASE_EXPLORE

            when (result) {
                is VisionResult.Error -> {
                    CycleStateHolder.appendLog("[$gameLabel] Error verificando anuncio: ${result.message}")
                    bitmap.recycle()
                    delay(3_000L)
                }
                is VisionResult.Success -> {
                    val decision = result.decision
                    lastSignature = decision.adSignature
                    val preview = createPreviewCopy(bitmap)
                    CycleStateHolder.updateLiveVision(
                        screenshot = preview,
                        decision = decision,
                        recentAttempts = recentAttempts.toList(),
                        step = step,
                        gameLabel = gameLabel,
                        initialBalance = initialBalance,
                        currentBalance = decision.currencyBalance,
                        sawAd = true,
                    )
                    recentAttempts.add(formatAttemptEntry(decision))
                    if (recentAttempts.size > 3) recentAttempts.removeAt(0)
                    onStatusUpdate("$gameLabel · Verificando saldo ($step)…")

                    val finalBalance = decision.currencyBalance
                    val strictIncrease = initialBalance >= 0 && finalBalance > initialBalance

                    if (strictIncrease) {
                        val delta = finalBalance - initialBalance
                        if (usedLocalPatternSig != null && adCloseSteps.isEmpty()) {
                            memoryManager.incrementPatternSuccess(usedLocalPatternSig)
                            CycleStateHolder.appendLog(
                                "[$gameLabel] Recompensa confirmada ($initialBalance → $finalBalance, +$delta). Patrón local [$usedLocalPatternSig] incrementado."
                            )
                        } else {
                            memoryManager.recordSuccess(
                                adSignature = lastSignature,
                                stepDescription = successfulSteps.joinToString(" -> ").ifBlank { "cierre_anuncio" },
                                localCloseSteps = adCloseSteps.take(MAX_LOCAL_STEPS),
                            )
                            CycleStateHolder.appendLog(
                                "[$gameLabel] Recompensa confirmada ($initialBalance → $finalBalance, +$delta). Nuevo patrón [$lastSignature] guardado."
                            )
                        }
                        val delaySec = if (decision.cooldownActive) {
                            computeCooldownAlarmDelay(decision.cooldownSecondsRemaining)
                        } else {
                            null
                        }
                        bitmap.recycle()
                        return GameRunOutcome(cooldownDelaySeconds = delaySec)
                    }

                    // Si ya volvió a la tienda/menú del juego sin aumento de saldo:
                    // PROHIBIDO improvisar toques en menús.
                    if (decision.screenState == "lobby") {
                        val delaySec = if (decision.cooldownActive) {
                            computeCooldownAlarmDelay(decision.cooldownSecondsRemaining)
                        } else {
                            null
                        }
                        CycleStateHolder.appendLog(
                            if (decision.cooldownActive) {
                                "[$gameLabel] Enfriamiento activo confirmado tras anuncio (${decision.cooldownSecondsRemaining}s). Cerrando en Recientes…"
                            } else {
                                "[$gameLabel] Regresó al juego sin incremento ($initialBalance → $finalBalance). Prohibido improvisar en menús; cerrando en Recientes."
                            }
                        )
                        bitmap.recycle()
                        return GameRunOutcome(cooldownDelaySeconds = delaySec)
                    }

                    // Si es modal oscuro de premio ("10 zafiros"): único toque permitido en centro (500,500) + esperar 3s
                    if (decision.screenState == "reward_confirmed") {
                        activeDuringAd = true
                        liveAuditOverlay.showOrUpdateBar("Ejecutando: TAP(500, 500) • Cerrar modal")
                        CycleStateHolder.appendLog("[$gameLabel] Cerrando modal de recompensa en (500,500) y esperando 3s…")
                        CycleStateHolder.recordAuditEntry(
                            gameLabel = gameLabel,
                            screenState = decision.screenState,
                            actionText = "TAP(500,500)",
                            actionType = "tap",
                            x = 500,
                            y = 500,
                            origin = "Gemini",
                            reason = "Cerrar modal oscuro de recompensa",
                            screenshot = preview,
                        )
                        performNormalizedTap(500, 500)
                        if (adCloseSteps.size < MAX_LOCAL_STEPS) {
                            adCloseSteps.add(LocalRouteStep(action = "tap", x = 500, y = 500, delayMs = REWARD_MODAL_WAIT_MS))
                        }
                        successfulSteps.add("tocar (500,500)")
                        delay(REWARD_MODAL_WAIT_MS)
                        phase = GeminiVisionClient.PHASE_POST_AD_VERIFY
                        bitmap.recycle()
                        continue
                    }

                    // Si está en app externa (Play Store): volver atrás
                    if (decision.screenState == "external_app") {
                        liveAuditOverlay.showOrUpdateBar("Ejecutando: BACK • Salir app externa")
                        CycleStateHolder.recordAuditEntry(
                            gameLabel = gameLabel,
                            screenState = decision.screenState,
                            actionText = "BACK",
                            actionType = "back",
                            origin = "Gemini",
                            reason = decision.reason.ifBlank { "Regresar desde app externa" },
                            screenshot = preview,
                        )
                        performGlobalAction(GLOBAL_ACTION_BACK)
                        if (adCloseSteps.size < MAX_LOCAL_STEPS) {
                            adCloseSteps.add(LocalRouteStep(action = "back", delayMs = 2_000L))
                        }
                        delay(2_000L)
                        bitmap.recycle()
                        continue
                    }

                    // SOLO dentro de un anuncio (ad_playing / ad_action_ready) se permiten acciones para cerrarlo
                    if (decision.screenState == "ad_playing" || decision.screenState == "ad_action_ready") {
                        activeDuringAd = true
                        when (decision.action) {
                            "tap" -> {
                                val lowerReason = decision.reason.lowercase()
                                val looksLikeRewardModal = (decision.x in 300..700 && decision.y in 300..700) ||
                                    lowerReason.contains("zafiro") ||
                                    lowerReason.contains("bolsa") ||
                                    lowerReason.contains("premio") ||
                                    lowerReason.contains("modal")
                                val waitMs = when {
                                    decision.screenState == "ad_action_ready" && looksLikeRewardModal -> REWARD_MODAL_WAIT_MS
                                    decision.screenState == "ad_action_ready" -> AD_STAGE_WAIT_MS
                                    else -> AFTER_TAP_WAIT_MS
                                }
                                liveAuditOverlay.showOrUpdateBar("Ejecutando: TAP(${decision.x}, ${decision.y}) • ${decision.reason.take(28)}")
                                CycleStateHolder.recordAuditEntry(
                                    gameLabel = gameLabel,
                                    screenState = decision.screenState,
                                    actionText = "TAP(${decision.x},${decision.y})",
                                    actionType = "tap",
                                    x = decision.x,
                                    y = decision.y,
                                    origin = "Gemini",
                                    reason = decision.reason,
                                    screenshot = preview,
                                )
                                performNormalizedTap(decision.x, decision.y)
                                if (adCloseSteps.size < MAX_LOCAL_STEPS) {
                                    adCloseSteps.add(LocalRouteStep(action = "tap", x = decision.x, y = decision.y, delayMs = waitMs))
                                }
                                successfulSteps.add("tocar (${decision.x},${decision.y})")
                                delay(waitMs)
                                if (decision.screenState == "ad_action_ready" && looksLikeRewardModal) {
                                    phase = GeminiVisionClient.PHASE_POST_AD_VERIFY
                                }
                            }
                            "back" -> {
                                liveAuditOverlay.showOrUpdateBar("Ejecutando: BACK • Cerrar anuncio")
                                CycleStateHolder.recordAuditEntry(
                                    gameLabel = gameLabel,
                                    screenState = decision.screenState,
                                    actionText = "BACK",
                                    actionType = "back",
                                    origin = "Gemini",
                                    reason = decision.reason,
                                    screenshot = preview,
                                )
                                performGlobalAction(GLOBAL_ACTION_BACK)
                                if (adCloseSteps.size < MAX_LOCAL_STEPS) {
                                    adCloseSteps.add(LocalRouteStep(action = "back", delayMs = 2_000L))
                                }
                                successfulSteps.add("atras")
                                delay(2_000L)
                            }
                            else -> {
                                val waitMs = if (decision.screenState == "ad_playing") 4_000L else AD_STAGE_WAIT_MS
                                liveAuditOverlay.showOrUpdateBar("Esperando ${waitMs / 1000}s • ${decision.screenState}")
                                if (adCloseSteps.size < MAX_LOCAL_STEPS) {
                                    adCloseSteps.add(LocalRouteStep(action = "wait", delayMs = waitMs))
                                }
                                successfulSteps.add("esperar ${waitMs / 1000}s")
                                delay(waitMs)
                            }
                        }
                    } else {
                        delay(2_500L)
                    }
                    bitmap.recycle()
                }
            }
        }
        return GameRunOutcome()
    }

    /**
     * Cierra por completo el juego actual usando Recientes y deslizando hacia arriba (0 tokens de Gemini).
     */
    private suspend fun closeCurrentGameViaRecents(gameLabel: String, gameIndex: Int) {
        CycleStateHolder.updateProgress(
            status = "Cerrando $gameLabel desde Recientes…",
            gameLabel = gameLabel,
            gameIndex = gameIndex,
        )
        performGlobalAction(GLOBAL_ACTION_RECENTS)
        delay(RECENTS_OPEN_WAIT_MS)
        val swiped = performNormalizedSwipe(
            x = 500,
            y = 650,
            x2 = 500,
            y2 = 100,
            durationMs = RECENTS_SWIPE_DURATION_MS,
            showIndicator = false,
        )
        if (!swiped) {
            CycleStateHolder.appendLog("[$gameLabel] No se pudo deslizar para cerrar en Recientes; volviendo a Inicio.")
        }
        delay(AFTER_RECENTS_CLOSE_WAIT_MS)
        performGlobalAction(GLOBAL_ACTION_HOME)
    }

    private fun launchGame(packageName: String) {
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        startActivity(intent)
    }

    private suspend fun runSingleGameLoop(
        game: GameTarget,
        gameLabel: String,
        gameIndex: Int,
        totalGames: Int,
        apiKey: String,
        modelName: String,
        onStatusUpdate: (String) -> Unit,
    ): GameRunOutcome {
        val startTimeMs = System.currentTimeMillis()
        var step = 0
        var rewardClaimed = false
        var forbiddenScreenStrikes = 0
        var currentState = "loading"

        var initialBalance = -1
        var latestBalance = -1
        var sawAd = false
        var lastSignature = "anuncio_desconocido"

        val recentAttempts = ArrayList<String>(4)
        val successfulSteps = ArrayList<String>(16)
        val navigationSteps = ArrayList<String>(16)
        val localNavSteps = ArrayList<LocalRouteStep>(MAX_LOCAL_STEPS)
        val localAdCloseSteps = ArrayList<LocalRouteStep>(MAX_LOCAL_STEPS)
        var capturedAdButtonTap: LocalRouteStep? = null
        var shopEntryCoords = ""
        var adButtonCoords = ""

        var previousFingerprint: IntArray? = null
        var pendingAction: PendingGesture? = null

        var lastActionKey = ""
        var sameActionNoChangeCount = 0
        var stallRecoveries = 0

        var triedLocalAdReplay = false
        var activeLocalAdPatternSig: String? = null
        var awaitingPreAdCheck = false
        var awaitingPostAdVerify = false
        var localRouteRecordingStopped = false
        var preAdLoadingChecks = 0
        var preAdBalanceRetries = 0
        var nextPhase = GeminiVisionClient.PHASE_EXPLORE

        // --- PILOTO AUTOMÁTICO LOCAL: ejecutar pasos previos hasta la tienda (0 llamadas a Gemini) ---
        val navPlan = memoryManager.getLocalNavigationPlan(game.packageName)
        if (navPlan != null && currentCoroutineContext().isActive) {
            if (navPlan.preShopSteps.isNotEmpty()) {
                CycleStateHolder.appendLog(
                    "[$gameLabel] Piloto automático local: ejecutando ${navPlan.preShopSteps.size} pasos previos hasta la tienda sin Gemini."
                )
                onStatusUpdate("$gameLabel ($gameIndex/$totalGames) · Piloto local (${navPlan.preShopSteps.size} pasos)")
                replayLocalSteps(navPlan.preShopSteps, gameLabel)
                localNavSteps.addAll(navPlan.preShopSteps.take(MAX_LOCAL_STEPS))
            }
            capturedAdButtonTap = navPlan.adButtonTap
            if (capturedAdButtonTap != null) {
                adButtonCoords = "(${capturedAdButtonTap.x},${capturedAdButtonTap.y})"
                localRouteRecordingStopped = true
            }
            awaitingPreAdCheck = true
            nextPhase = GeminiVisionClient.PHASE_PRE_AD_CHECK
        }

        while (currentCoroutineContext().isActive && !rewardClaimed) {
            // Protección extrema: 5 minutos reales por juego ante caídas de red o congelamiento
            if (System.currentTimeMillis() - startTimeMs >= GAME_SAFETY_TIMEOUT_MS) {
                CycleStateHolder.updateProgress(
                    status = "[$gameLabel] Límite extremo de 5 min alcanzado. Pasando al siguiente juego.",
                    gameLabel = gameLabel,
                    gameIndex = gameIndex,
                    step = step,
                )
                return GameRunOutcome()
            }

            step++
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
            var frameChanged = true

            if (previousFingerprint != null && pendingAction != null) {
                frameChanged = hasFrameChanged(previousFingerprint, currentFingerprint)
                val gesture = pendingAction
                if (frameChanged) {
                    sameActionNoChangeCount = 0
                    val stepDesc = formatGestureStep(gesture)
                    successfulSteps.add(stepDesc)
                    if (!localRouteRecordingStopped && !gesture.duringAd && gesture.state != "reward_confirmed") {
                        navigationSteps.add(stepDesc)
                    }

                    val localStep = LocalRouteStep(
                        action = if (gesture.isSwipe) "swipe" else "tap",
                        x = gesture.x,
                        y = gesture.y,
                        x2 = gesture.x2,
                        y2 = gesture.y2,
                        delayMs = gesture.delayMs,
                    )
                    if (gesture.duringAd || gesture.state == "reward_confirmed") {
                        if (localAdCloseSteps.size < MAX_LOCAL_STEPS) {
                            localAdCloseSteps.add(localStep)
                        }
                    } else if (!localRouteRecordingStopped && !awaitingPreAdCheck && !awaitingPostAdVerify) {
                        if (localNavSteps.size < MAX_LOCAL_STEPS) {
                            localNavSteps.add(localStep)
                        }
                    }

                    if (!gesture.isSwipe) {
                        val lowerReason = gesture.reason.lowercase()
                        val lowerSig = gesture.signature.lowercase()
                        if (shopEntryCoords.isEmpty() && (gesture.state == "lobby" || lowerReason.contains("tienda") || lowerReason.contains("zafiro") || lowerReason.contains("+"))) {
                            shopEntryCoords = "(${gesture.x},${gesture.y})"
                        }
                        if (adButtonCoords.isEmpty() && (lowerReason.contains("anuncio") || lowerReason.contains("recompensa") || lowerSig.contains("tienda"))) {
                            adButtonCoords = "(${gesture.x},${gesture.y})"
                        }
                    }
                }
                pendingAction = null
            }
            previousFingerprint = currentFingerprint

            // Contexto enviado a Gemini: solo los 10 patrones más frecuentes para ahorrar tokens
            val knownSummary = memoryManager.getCompactSummary(AdMemoryManager.MAX_SUMMARY_PATTERNS)
            val gameRouteSummary = memoryManager.getGameRouteSummary(game.packageName)
            val balDisplay = if (latestBalance >= 0) "$latestBalance" else "—"
            onStatusUpdate("$gameLabel ($gameIndex/$totalGames) · Paso $step · Saldo: $balDisplay")
            val activePhase = nextPhase

            when (
                val result = visionClient.analyzeScreenshot(
                    apiKey = apiKey,
                    bitmap = bitmap,
                    currentState = currentState,
                    recentAttempts = recentAttempts,
                    knownPatternsSummary = knownSummary,
                    modelName = modelName,
                    gameName = gameLabel,
                    gameInstructions = game.instructions,
                    gameRouteSummary = gameRouteSummary,
                    initialBalance = initialBalance,
                    sawAd = sawAd,
                    phase = activePhase,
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
                    val previousState = currentState
                    lastSignature = decision.adSignature
                    currentState = decision.screenState

                    if (decision.currencyBalance >= 0) {
                        latestBalance = decision.currencyBalance
                        // Registramos saldo inicial mientras no se haya lanzado el anuncio
                        if (!sawAd) {
                            initialBalance = decision.currencyBalance
                        }
                    }

                    val inAdNow = decision.screenState == "ad_playing" || decision.screenState == "ad_action_ready"

                    val attemptEntry = formatAttemptEntry(decision)
                    recentAttempts.add(attemptEntry)
                    if (recentAttempts.size > 3) recentAttempts.removeAt(0)

                    val previewBitmap = createPreviewCopy(bitmap)
                    CycleStateHolder.updateLiveVision(
                        screenshot = previewBitmap,
                        decision = decision,
                        recentAttempts = recentAttempts.toList(),
                        step = step,
                        gameLabel = gameLabel,
                        initialBalance = initialBalance,
                        currentBalance = latestBalance,
                        sawAd = sawAd,
                    )

                    val balanceSuffix = if (latestBalance >= 0) " • Saldo: $latestBalance" else ""
                    onStatusUpdate("$gameLabel · Paso $step$balanceSuffix → ${decision.action}")

                    // --- CORTACIRCUITOS DE INVENTARIO / PANTALLA PROHIBIDA (1er fallo: reiniciar; 2do fallo: apagar agente) ---
                    if (decision.screenState == "forbidden_screen" || (decision.forbiddenScreenDetected && !inAdNow)) {
                        forbiddenScreenStrikes++
                        bitmap.recycle()
                        closeCurrentGameViaRecents(gameLabel, gameIndex)
                        if (forbiddenScreenStrikes < 2) {
                            CycleStateHolder.appendLog(
                                "[$gameLabel] Cortacircuitos Inventario/Pantalla prohibida (fallo 1/2): ${decision.reason}. Cerrado en Recientes y reiniciando desde cero…"
                            )
                            sawAd = false
                            awaitingPreAdCheck = false
                            awaitingPostAdVerify = false
                            localRouteRecordingStopped = false
                            localNavSteps.clear()
                            localAdCloseSteps.clear()
                            previousFingerprint = null
                            pendingAction = null
                            nextPhase = GeminiVisionClient.PHASE_EXPLORE
                            delay(1_500L)
                            launchGame(game.packageName)
                            delay(INITIAL_LAUNCH_WAIT_MS)
                            continue
                        }
                        HourlyAlarmReceiver.cancelCycle(applicationContext)
                        CycleStateHolder.appendLog(SAFETY_SHUTDOWN_MESSAGE)
                        return GameRunOutcome(
                            safetyShutdown = true,
                            safetyMessage = SAFETY_SHUTDOWN_MESSAGE,
                            alreadyClosedViaRecents = true,
                        )
                    }

                    // --- FASE 2: LECTURA OBLIGATORIA DE SALDO INICIAL JUSTO ANTES DE "VER ANUNCIO" ---
                    if (awaitingPreAdCheck) {
                        when {
                            decision.cooldownActive && decision.screenState == "lobby" -> {
                                awaitingPreAdCheck = false
                                val delaySec = computeCooldownAlarmDelay(decision.cooldownSecondsRemaining)
                                val logText = if (delaySec != null) {
                                    "[$gameLabel] Enfriamiento activo antes de ver anuncio (${decision.cooldownSecondsRemaining}s). Saliendo y programando alarma en ${delaySec}s."
                                } else {
                                    "[$gameLabel] Botón de anuncio ya en enfriamiento. Saliendo del juego."
                                }
                                CycleStateHolder.appendLog(logText)
                                bitmap.recycle()
                                return GameRunOutcome(cooldownDelaySeconds = delaySec)
                            }

                            decision.screenState == "loading" && preAdLoadingChecks < MAX_LOCAL_LOADING_CHECKS -> {
                                preAdLoadingChecks++
                                CycleStateHolder.appendLog(
                                    "[$gameLabel] Tienda cargando tras pasos previos ($preAdLoadingChecks/$MAX_LOCAL_LOADING_CHECKS). Esperando 3s…"
                                )
                                delay(3_000L)
                                bitmap.recycle()
                                continue
                            }

                            decision.screenState == "lobby" -> {
                                if (initialBalance < 0 && preAdBalanceRetries < 1) {
                                    preAdBalanceRetries++
                                    CycleStateHolder.appendLog(
                                        "[$gameLabel] Saldo inicial no legible todavía. Reintentando lectura en 2s antes de tocar Ver anuncio…"
                                    )
                                    delay(2_000L)
                                    bitmap.recycle()
                                    continue
                                }

                                awaitingPreAdCheck = false
                                val adTap = capturedAdButtonTap
                                    ?: if (decision.action == "tap") {
                                        LocalRouteStep(
                                            action = "tap",
                                            x = decision.x,
                                            y = decision.y,
                                            delayMs = AFTER_AD_TRIGGER_WAIT_MS,
                                        )
                                    } else {
                                        null
                                    }

                                if (adTap != null) {
                                    capturedAdButtonTap = adTap
                                    adButtonCoords = "(${adTap.x},${adTap.y})"
                                    CycleStateHolder.appendLog(
                                        "[$gameLabel] Saldo inicial registrado: $initialBalance. Tocando \"Ver anuncio\" en (${adTap.x},${adTap.y})…"
                                    )
                                    performNormalizedTap(adTap.x, adTap.y)
                                    delay(AFTER_AD_TRIGGER_WAIT_MS)
                                    sawAd = true
                                    localRouteRecordingStopped = true

                                    // --- FASE 3: EJECUCIÓN 100% LOCAL DEL ANUNCIO CON EL MEJOR PATRÓN ---
                                    val bestPattern = memoryManager.getBestAdPattern()
                                    if (bestPattern != null) {
                                        triedLocalAdReplay = true
                                        activeLocalAdPatternSig = bestPattern.adSignature
                                        CycleStateHolder.appendLog(
                                            "[$gameLabel] Ejecutando anuncio 100% local con patrón [${bestPattern.adSignature}] (ok=${bestPattern.successCount}, ${bestPattern.localCloseSteps.size} pasos)…"
                                        )
                                        onStatusUpdate("$gameLabel · Anuncio local [${bestPattern.adSignature}]")
                                        replayLocalSteps(bestPattern.localCloseSteps, gameLabel)
                                        // Esperar 3s para que la tienda quede completamente limpia antes de leer finalBalance
                                        delay(REWARD_MODAL_WAIT_MS)
                                        awaitingPostAdVerify = true
                                        nextPhase = GeminiVisionClient.PHASE_POST_AD_VERIFY
                                        bitmap.recycle()
                                        continue
                                    } else {
                                        CycleStateHolder.appendLog(
                                            "[$gameLabel] Aún no hay patrones de cierre guardados. Entrando en exploración con Gemini."
                                        )
                                        nextPhase = GeminiVisionClient.PHASE_EXPLORE
                                        bitmap.recycle()
                                        continue
                                    }
                                } else {
                                    nextPhase = GeminiVisionClient.PHASE_EXPLORE
                                    CycleStateHolder.appendLog(
                                        "[$gameLabel] No se encontró toque \"Ver anuncio\" guardado. Continuando con Gemini."
                                    )
                                }
                            }

                            inAdNow -> {
                                awaitingPreAdCheck = false
                                nextPhase = GeminiVisionClient.PHASE_EXPLORE
                                sawAd = true
                                localRouteRecordingStopped = true
                                CycleStateHolder.appendLog(
                                    "[$gameLabel] Ruta previa entró directamente al anuncio (saldo inicial=$initialBalance). Continuando…"
                                )
                            }

                            else -> {
                                awaitingPreAdCheck = false
                                localRouteRecordingStopped = false
                                nextPhase = GeminiVisionClient.PHASE_EXPLORE
                                memoryManager.clearLocalRoute(game.packageName)
                                localNavSteps.clear()
                                capturedAdButtonTap = null
                                CycleStateHolder.appendLog(
                                    "[$gameLabel] Ruta local no llegó a la tienda limpia (${decision.screenState}). Borrada; volviendo a exploración con Gemini."
                                )
                            }
                        }
                    }

                    // --- FASE 3B: VERIFICACIÓN ESTRICTA DE SALDO FINAL (finalBalance > initialBalance) ---
                    if (awaitingPostAdVerify) {
                        awaitingPostAdVerify = false
                        nextPhase = GeminiVisionClient.PHASE_EXPLORE
                        val finalBalance = decision.currencyBalance
                        val strictIncrease = initialBalance >= 0 && finalBalance > initialBalance
                        val usedSig = activeLocalAdPatternSig

                        if (strictIncrease) {
                            val delta = finalBalance - initialBalance
                            if (!usedSig.isNullOrBlank()) {
                                memoryManager.incrementPatternSuccess(usedSig)
                            }
                            memoryManager.recordGameRoute(
                                packageName = game.packageName,
                                gameName = gameLabel,
                                navigationSteps = "",
                                localRouteSteps = localNavSteps.take(MAX_LOCAL_STEPS),
                                adButtonTap = capturedAdButtonTap,
                                shopEntryCoords = shopEntryCoords,
                                adButtonCoords = adButtonCoords,
                            )
                            val delaySec = if (decision.cooldownActive) {
                                computeCooldownAlarmDelay(decision.cooldownSecondsRemaining)
                            } else {
                                null
                            }
                            CycleStateHolder.appendLog(
                                "[$gameLabel] Recompensa confirmada ($initialBalance → $finalBalance, +$delta). Patrón [$usedSig] incrementado."
                            )
                            rewardClaimed = true
                            bitmap.recycle()
                            return GameRunOutcome(cooldownDelaySeconds = delaySec)
                        }

                        if (decision.screenState == "lobby" && decision.cooldownActive) {
                            if (initialBalance < 0 && !usedSig.isNullOrBlank()) {
                                memoryManager.incrementPatternSuccess(usedSig)
                            }
                            val delaySec = computeCooldownAlarmDelay(decision.cooldownSecondsRemaining)
                            CycleStateHolder.appendLog(
                                "[$gameLabel] Enfriamiento activo confirmado tras anuncio local (${decision.cooldownSecondsRemaining}s). Saliendo…"
                            )
                            rewardClaimed = true
                            bitmap.recycle()
                            return GameRunOutcome(cooldownDelaySeconds = delaySec)
                        }

                        // No subió el saldo (o sigue atascado en un anuncio nuevo): activar exploración con Gemini
                        activeLocalAdPatternSig = null
                        localAdCloseSteps.clear()
                        if (decision.screenState == "lobby" && !decision.cooldownActive) {
                            sawAd = false
                            CycleStateHolder.appendLog(
                                "[$gameLabel] Saldo igual ($initialBalance → $finalBalance) y cooldown=false. Activando exploración con Gemini para reintentar…"
                            )
                        } else {
                            sawAd = true
                            CycleStateHolder.appendLog(
                                "[$gameLabel] Sigue en anuncio/modal (${decision.screenState}) tras secuencia local. Activando exploración con Gemini para aprenderlo…"
                            )
                        }
                    }

                    // Al entrar por primera vez a un anuncio en modo exploración, detener grabación de
                    // local_route_steps exactamente en el toque que abre el anuncio ("Ver anuncio").
                    if (inAdNow && !sawAd) {
                        sawAd = true
                        if (capturedAdButtonTap == null && localNavSteps.isNotEmpty() && localNavSteps.last().action == "tap") {
                            val popped = localNavSteps.removeAt(localNavSteps.lastIndex)
                            capturedAdButtonTap = popped
                            adButtonCoords = "(${popped.x},${popped.y})"
                        }
                        localRouteRecordingStopped = true
                    } else if (inAdNow) {
                        sawAd = true
                        localRouteRecordingStopped = true
                    }

                    // Si en modo exploración entramos a un anuncio y aún no intentamos resolución local, probar el mejor patrón
                    if (inAdNow && !triedLocalAdReplay) {
                        val candidate = memoryManager.getTrustedAdPattern(decision.adSignature)
                            ?: memoryManager.getBestAdPattern()
                        if (candidate != null) {
                            triedLocalAdReplay = true
                            activeLocalAdPatternSig = candidate.adSignature
                            CycleStateHolder.appendLog(
                                "[$gameLabel] Anuncio detectado. Probando cierre local con [${candidate.adSignature}] (ok=${candidate.successCount}, ${candidate.localCloseSteps.size} pasos)…"
                            )
                            onStatusUpdate("$gameLabel · Cierre local [${candidate.adSignature}]")
                            replayLocalSteps(candidate.localCloseSteps, gameLabel)
                            delay(REWARD_MODAL_WAIT_MS)
                            awaitingPostAdVerify = true
                            nextPhase = GeminiVisionClient.PHASE_POST_AD_VERIFY
                            bitmap.recycle()
                            continue
                        }
                    }

                    // --- VERIFICACIÓN ESTRICTA SOBRE LA TIENDA LIMPIA (finalBalance > initialBalance) ---
                    val balanceIncreased = initialBalance >= 0 && decision.currencyBalance > initialBalance
                    val isCleanShop = sawAd && decision.screenState == "lobby"

                    if (isCleanShop && balanceIncreased) {
                        val delaySec = if (decision.cooldownActive) {
                            computeCooldownAlarmDelay(decision.cooldownSecondsRemaining)
                        } else {
                            null
                        }
                        CycleStateHolder.appendLog(
                            "[$gameLabel] Tienda limpia verificada: $initialBalance → ${decision.currencyBalance} (+${decision.currencyBalance - initialBalance}). Guardando nuevo patrón…"
                        )
                        saveConfirmedSuccess(
                            game = game,
                            gameLabel = gameLabel,
                            signature = lastSignature,
                            successfulSteps = successfulSteps,
                            navigationSteps = navigationSteps,
                            localRouteSteps = localNavSteps,
                            adButtonTap = capturedAdButtonTap,
                            localCloseSteps = localAdCloseSteps,
                            shopEntryCoords = shopEntryCoords,
                            adButtonCoords = adButtonCoords,
                        )
                        rewardClaimed = true
                        bitmap.recycle()
                        return GameRunOutcome(cooldownDelaySeconds = delaySec)
                    }

                    if (isCleanShop && decision.cooldownActive && initialBalance < 0) {
                        val delaySec = computeCooldownAlarmDelay(decision.cooldownSecondsRemaining)
                        CycleStateHolder.appendLog(
                            "[$gameLabel] Tienda limpia con enfriamiento activo confirmado. Guardando patrón…"
                        )
                        saveConfirmedSuccess(
                            game = game,
                            gameLabel = gameLabel,
                            signature = lastSignature,
                            successfulSteps = successfulSteps,
                            navigationSteps = navigationSteps,
                            localRouteSteps = localNavSteps,
                            adButtonTap = capturedAdButtonTap,
                            localCloseSteps = localAdCloseSteps,
                            shopEntryCoords = shopEntryCoords,
                            adButtonCoords = adButtonCoords,
                        )
                        rewardClaimed = true
                        bitmap.recycle()
                        return GameRunOutcome(cooldownDelaySeconds = delaySec)
                    }

                    // Si el modelo dijo reward_confirmed pero aún no aumenta el saldo sobre la tienda limpia,
                    // NO salir todavía: cerrar modal oscuro y tomar nueva captura limpia en 3s.
                    if (decision.screenState == "reward_confirmed" && sawAd) {
                        if (balanceIncreased) {
                            val delaySec = if (decision.cooldownActive) {
                                computeCooldownAlarmDelay(decision.cooldownSecondsRemaining)
                            } else {
                                null
                            }
                            CycleStateHolder.appendLog(
                                "[$gameLabel] Recompensa confirmada ($initialBalance → ${decision.currencyBalance}). Guardando patrón…"
                            )
                            saveConfirmedSuccess(
                                game = game,
                                gameLabel = gameLabel,
                                signature = lastSignature,
                                successfulSteps = successfulSteps,
                                navigationSteps = navigationSteps,
                                localRouteSteps = localNavSteps,
                                adButtonTap = capturedAdButtonTap,
                                localCloseSteps = localAdCloseSteps,
                                shopEntryCoords = shopEntryCoords,
                                adButtonCoords = adButtonCoords,
                            )
                            rewardClaimed = true
                            bitmap.recycle()
                            return GameRunOutcome(cooldownDelaySeconds = delaySec)
                        } else {
                            CycleStateHolder.appendLog(
                                "[$gameLabel] Modal o confirmación sin subida verificada ($initialBalance → ${decision.currencyBalance}). Tocando (500,500) y esperando 3s…"
                            )
                            performNormalizedTap(500, 500)
                            if (localAdCloseSteps.size < MAX_LOCAL_STEPS) {
                                localAdCloseSteps.add(
                                    LocalRouteStep(action = "tap", x = 500, y = 500, delayMs = REWARD_MODAL_WAIT_MS)
                                )
                            }
                            delay(REWARD_MODAL_WAIT_MS)
                            bitmap.recycle()
                            continue
                        }
                    }

                    if (isCleanShop &&
                        !decision.cooldownActive &&
                        initialBalance >= 0 &&
                        decision.currencyBalance == initialBalance
                    ) {
                        CycleStateHolder.appendLog(
                            "[$gameLabel] Tienda limpia: el anuncio no acreditó (saldo sigue en $initialBalance y sin cooldown). Reintentando…"
                        )
                        sawAd = false
                        activeLocalAdPatternSig = null
                        localAdCloseSteps.clear()
                    }

                    // Si el juego ya estaba en enfriamiento antes de abrir anuncio en la tienda
                    if (!sawAd && decision.cooldownActive && decision.screenState == "lobby") {
                        val delaySec = computeCooldownAlarmDelay(decision.cooldownSecondsRemaining)
                        val logText = if (delaySec != null) {
                            "[$gameLabel] Enfriamiento detectado (${decision.cooldownSecondsRemaining}s). Saliendo y programando alarma en ${delaySec}s."
                        } else {
                            "[$gameLabel] Botón de anuncio ya en enfriamiento. Pasando al siguiente juego."
                        }
                        CycleStateHolder.appendLog(logText)
                        bitmap.recycle()
                        return GameRunOutcome(cooldownDelaySeconds = delaySec)
                    }

                    // --- PROTECCIÓN CONTRA CONGELAMIENTO: misma acción+coords 8 veces seguidas sin cambio ---
                    val actionKey = buildActionKey(decision)
                    if (!frameChanged && actionKey == lastActionKey) {
                        sameActionNoChangeCount++
                    } else if (actionKey == lastActionKey && previousState == decision.screenState && decision.action != "wait") {
                        sameActionNoChangeCount++
                    } else {
                        sameActionNoChangeCount = 0
                        lastActionKey = actionKey
                    }

                    if (sameActionNoChangeCount >= STUCK_REPEAT_LIMIT) {
                        val trapNote = if (decision.action == "swipe") {
                            "trampa_bucle swipe (${decision.x},${decision.y}->${decision.x2},${decision.y2}) ${decision.screenState}"
                        } else {
                            "trampa_bucle ${decision.action} (${decision.x},${decision.y}) ${decision.screenState}"
                        }
                        memoryManager.recordTrap(decision.adSignature, trapNote)
                        CycleStateHolder.appendLog("[$gameLabel] 8 repeticiones sin cambio. Registrando trampa y destrabando…")
                        sameActionNoChangeCount = 0
                        stallRecoveries++

                        if (stallRecoveries % 2 == 0) {
                            CycleStateHolder.appendLog("[$gameLabel] Relanzando juego para destrabar…")
                            launchGame(game.packageName)
                            delay(INITIAL_LAUNCH_WAIT_MS)
                        } else {
                            performGlobalAction(GLOBAL_ACTION_BACK)
                            delay(2_500L)
                        }
                        bitmap.recycle()
                        continue
                    }

                    // --- BLOQUEO DE SEGURIDAD EN MAPA MILLION LORDS: prohibido tocar avatar/perfil (x < 125, y < 235) ---
                    val isMillionLords = game.packageName.contains("million", ignoreCase = true) ||
                        gameLabel.contains("million", ignoreCase = true)
                    if (isMillionLords &&
                        !inAdNow &&
                        decision.screenState == "lobby" &&
                        decision.action == "tap" &&
                        decision.x < 125 && decision.y < 235
                    ) {
                        CycleStateHolder.appendLog(
                            "[$gameLabel] Bloqueo de seguridad: toque en zona prohibida de avatar/perfil (${decision.x},${decision.y}) cancelado."
                        )
                        delay(1_500L)
                        bitmap.recycle()
                        continue
                    }

                    // --- EJECUCIÓN DE ACCIÓN (Nunca salir ni presionar Recientes durante un anuncio) ---
                    activePackageName = game.packageName
                    activeDuringAd = inAdNow
                    activeInShopContext = decision.isInShopWithAdButton ||
                        decision.adSignature.contains("tienda", ignoreCase = true) ||
                        decision.reason.contains("tienda", ignoreCase = true) ||
                        decision.reason.contains("anuncio", ignoreCase = true)

                    val actionLabelForOverlay = when (decision.action) {
                        "tap" -> "TAP(${decision.x}, ${decision.y})"
                        "swipe" -> "SWIPE(${decision.x},${decision.y}->${decision.x2},${decision.y2})"
                        "back" -> "BACK"
                        else -> "WAIT"
                    }
                    liveAuditOverlay.showOrUpdateBar(
                        "Ejecutando: $actionLabelForOverlay • ${decision.reason.take(28)}"
                    )
                    CycleStateHolder.recordAuditEntry(
                        gameLabel = gameLabel,
                        screenState = decision.screenState,
                        actionText = actionLabelForOverlay,
                        actionType = decision.action,
                        x = decision.x,
                        y = decision.y,
                        x2 = decision.x2,
                        y2 = decision.y2,
                        origin = "Gemini",
                        reason = decision.reason,
                        screenshot = previewBitmap,
                    )

                    executeDecisionAction(
                        decision = decision,
                        gameLabel = gameLabel,
                        duringAd = inAdNow,
                        allowLocalNavRecording = !localRouteRecordingStopped && !sawAd && !inAdNow,
                        successfulSteps = successfulSteps,
                        localNavSteps = localNavSteps,
                        localAdCloseSteps = localAdCloseSteps,
                    ) { gesture ->
                        pendingAction = gesture
                    }

                    lastHardBlockMessage?.let { blockMsg ->
                        bitmap.recycle()
                        closeCurrentGameViaRecents(gameLabel, gameIndex)
                        return GameRunOutcome(
                            safetyShutdown = true,
                            safetyMessage = blockMsg,
                            alreadyClosedViaRecents = true,
                        )
                    }
                    if (emergencyStopRequested) {
                        bitmap.recycle()
                        return GameRunOutcome()
                    }
                }
            }

            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
        return GameRunOutcome()
    }

    private suspend fun replayLocalSteps(
        steps: List<LocalRouteStep>,
        gameLabel: String,
        origin: String = "Ruta Fija",
        captureAudit: Boolean = false,
    ): Boolean {
        if (steps.isEmpty()) return true
        var idx = 0
        while (idx < steps.size && currentCoroutineContext().isActive && !emergencyStopRequested) {
            if (pendingStepJumpDelta != 0) {
                idx = (idx + pendingStepJumpDelta).coerceIn(0, steps.lastIndex)
                pendingStepJumpDelta = 0
            }

            while (isExecutionPaused && currentCoroutineContext().isActive && !emergencyStopRequested) {
                if (pendingStepJumpDelta != 0) {
                    idx = (idx + pendingStepJumpDelta).coerceIn(0, steps.lastIndex)
                    pendingStepJumpDelta = 0
                }
                val pausedStep = steps[idx]
                liveAuditOverlay.updateExecutionState(
                    step = idx + 1,
                    total = steps.size,
                    statusLabel = formatStepShortLabel(pausedStep),
                    paused = true,
                )
                delay(200L)
            }
            if (!currentCoroutineContext().isActive || emergencyStopRequested) return false

            val step = steps[idx]
            val stepNum = idx + 1
            val actionText = formatStepShortLabel(step)
            liveAuditOverlay.updateExecutionState(
                step = stepNum,
                total = steps.size,
                statusLabel = "Modo: $origin • $actionText",
                paused = isExecutionPaused,
            )

            val thumb = if (captureAudit && step.action != "find_image") {
                takeLiveScreenshot()?.let { raw ->
                    createPreviewCopy(raw).also { raw.recycle() }
                }
            } else {
                null
            }

            var jumpedStep = false
            when (step.action) {
                "find_image" -> {
                    val stepName = step.label.ifBlank { "Imagen #$stepNum" }
                    val template = memoryManager.loadTemplateBitmap(step.imagePath)
                    if (template == null) {
                        val msg = "[$gameLabel] Falta miniatura PNG para \"$stepName\"."
                        CycleStateHolder.appendLog(msg)
                        if (step.optionalSkip) {
                            CycleStateHolder.appendLog("[$gameLabel] Paso opcional omitido.")
                        } else {
                            return false
                        }
                    } else {
                        try {
                            val timeoutMs = if (step.optionalSkip) {
                                OPTIONAL_IMAGE_TIMEOUT_MS
                            } else {
                                REQUIRED_IMAGE_TIMEOUT_MS
                            }
                            val minSim = step.similarityPercent.coerceIn(
                                LocalRouteStep.MIN_SIMILARITY_PERCENT,
                                LocalRouteStep.MAX_SIMILARITY_PERCENT,
                            )
                            var deadlineMs = System.currentTimeMillis() + timeoutMs
                            var matched: TemplateMatchResult? = null
                            var bestSeenSim = 0
                            var matchedScreenPreview: Bitmap? = null

                            while (currentCoroutineContext().isActive && !emergencyStopRequested) {
                                if (pendingStepJumpDelta != 0) {
                                    idx = (idx + pendingStepJumpDelta).coerceIn(0, steps.lastIndex)
                                    pendingStepJumpDelta = 0
                                    jumpedStep = true
                                    break
                                }
                                if (isExecutionPaused) {
                                    liveAuditOverlay.updateExecutionState(
                                        step = stepNum,
                                        total = steps.size,
                                        statusLabel = "Pausado en \"$stepName\"",
                                        paused = true,
                                    )
                                    delay(200L)
                                    deadlineMs += 200L
                                    continue
                                }
                                val remainingSec = ((deadlineMs - System.currentTimeMillis()).coerceAtLeast(0L) + 999L) / 1_000L
                                liveAuditOverlay.updateExecutionState(
                                    step = stepNum,
                                    total = steps.size,
                                    statusLabel = "Buscando \"$stepName\" (≥$minSim% • ${remainingSec}s)",
                                    paused = false,
                                )
                                val screen = takeLiveScreenshot()
                                if (screen != null) {
                                    val res = TemplateMatcher.findTemplate(
                                        screen = screen,
                                        template = template,
                                        minSimilarityPercent = minSim,
                                    )
                                    if (res.similarityPercent > bestSeenSim) {
                                        bestSeenSim = res.similarityPercent
                                    }
                                    if (res.found) {
                                        matched = res
                                        if (captureAudit) {
                                            matchedScreenPreview = createPreviewCopy(screen)
                                        }
                                        screen.recycle()
                                        break
                                    }
                                    screen.recycle()
                                }
                                if (System.currentTimeMillis() >= deadlineMs) break
                                delay(IMAGE_POLL_INTERVAL_MS)
                            }

                            if (emergencyStopRequested) {
                                matchedScreenPreview?.recycle()
                                return false
                            }

                            if (!jumpedStep) {
                                val hit = matched
                                if (hit == null) {
                                    val modeTag = if (step.optionalSkip) "Opcional" else "Obligatorio"
                                    val logMsg = "[$gameLabel] $modeTag: \"$stepName\" no apareció en ${timeoutMs / 1_000L}s (máx. $bestSeenSim% < $minSim%)."
                                    CycleStateHolder.appendLog(logMsg)
                                    if (captureAudit) {
                                        val failThumb = takeLiveScreenshot()?.let { raw ->
                                            createPreviewCopy(raw).also { raw.recycle() }
                                        }
                                        CycleStateHolder.recordAuditEntry(
                                            gameLabel = gameLabel,
                                            screenState = if (step.optionalSkip) "imagen_omitida" else "imagen_no_encontrada",
                                            actionText = actionText,
                                            actionType = "wait",
                                            origin = origin,
                                            reason = logMsg,
                                            screenshot = failThumb,
                                        )
                                    }
                                    if (!step.optionalSkip) {
                                        return false
                                    }
                                } else {
                                    // Bloqueo físico obligatorio ANTES de tocar las coordenadas devueltas por TemplateMatcher
                                    val blockMsg = evaluateMillionLordsHardBlock(hit.centerX, hit.centerY)
                                    if (blockMsg != null) {
                                        lastHardBlockMessage = blockMsg
                                        CycleStateHolder.appendLog("$blockMsg [Buscar Imagen: $stepName, ${hit.similarityPercent}%]")
                                        CycleStateHolder.recordAuditEntry(
                                            gameLabel = gameLabel,
                                            screenState = "bloqueo_fisico",
                                            actionText = "IMG($stepName)->(${hit.centerX},${hit.centerY})",
                                            actionType = "blocked",
                                            x = hit.centerX,
                                            y = hit.centerY,
                                            origin = "Bloqueo Físico",
                                            reason = "$blockMsg (similitud ${hit.similarityPercent}%)",
                                            screenshot = matchedScreenPreview,
                                        )
                                        return false
                                    }

                                    liveAuditOverlay.updateExecutionState(
                                        step = stepNum,
                                        total = steps.size,
                                        statusLabel = "¡Encontrado! $stepName (${hit.similarityPercent}%)",
                                        paused = isExecutionPaused,
                                    )
                                    CycleStateHolder.appendLog(
                                        "[$gameLabel] \"$stepName\" encontrado (${hit.similarityPercent}%) en (${hit.centerX},${hit.centerY})."
                                    )
                                    if (captureAudit) {
                                        CycleStateHolder.recordAuditEntry(
                                            gameLabel = gameLabel,
                                            screenState = "find_image",
                                            actionText = "IMG($stepName) ${hit.similarityPercent}%",
                                            actionType = "tap",
                                            x = hit.centerX,
                                            y = hit.centerY,
                                            origin = origin,
                                            reason = "Coincidencia local ${hit.similarityPercent}% (mín. $minSim%) en (${hit.centerX},${hit.centerY})",
                                            screenshot = matchedScreenPreview,
                                        )
                                    }
                                    // Punto rojo indicador exacto durante 500 ms antes de despachar el toque
                                    liveAuditOverlay.showGestureIndicatorAndWait(
                                        normX = hit.centerX,
                                        normY = hit.centerY,
                                        isSwipe = false,
                                        durationMs = LiveAuditOverlay.FIND_IMAGE_INDICATOR_MS,
                                    )
                                    if (emergencyStopRequested) return false
                                    performNormalizedTap(hit.centerX, hit.centerY, showIndicator = false)
                                    if (emergencyStopRequested || lastHardBlockMessage != null) return false
                                    delay(step.delayMs.coerceIn(600L, AdMemoryManager.MAX_STEP_DELAY_MS))
                                }
                            }
                        } finally {
                            if (!template.isRecycled) template.recycle()
                        }
                    }
                }
                "tap" -> {
                    val blockMsg = evaluateMillionLordsHardBlock(step.x, step.y)
                    if (blockMsg != null) {
                        lastHardBlockMessage = blockMsg
                        CycleStateHolder.appendLog(blockMsg)
                        CycleStateHolder.recordAuditEntry(
                            gameLabel = gameLabel,
                            screenState = "bloqueo_fisico",
                            actionText = actionText,
                            actionType = "blocked",
                            x = step.x,
                            y = step.y,
                            origin = "Bloqueo Físico",
                            reason = blockMsg,
                            screenshot = thumb,
                        )
                        return false
                    }
                    if (captureAudit) {
                        CycleStateHolder.recordAuditEntry(
                            gameLabel = gameLabel,
                            screenState = "ruta_fija",
                            actionText = actionText,
                            actionType = "tap",
                            x = step.x,
                            y = step.y,
                            origin = origin,
                            reason = "Paso $stepNum/${steps.size} ejecutado localmente",
                            screenshot = thumb,
                        )
                    }
                    performNormalizedTap(step.x, step.y)
                    if (emergencyStopRequested || lastHardBlockMessage != null) return false
                    delay(step.delayMs.coerceIn(600L, AdMemoryManager.MAX_STEP_DELAY_MS))
                }
                "swipe" -> {
                    if (captureAudit) {
                        CycleStateHolder.recordAuditEntry(
                            gameLabel = gameLabel,
                            screenState = "ruta_fija",
                            actionText = actionText,
                            actionType = "swipe",
                            x = step.x,
                            y = step.y,
                            x2 = step.x2,
                            y2 = step.y2,
                            origin = origin,
                            reason = "Deslizamiento $stepNum/${steps.size} ejecutado localmente",
                            screenshot = thumb,
                        )
                    }
                    performNormalizedSwipe(step.x, step.y, step.x2, step.y2, SWIPE_DURATION_MS)
                    if (emergencyStopRequested) return false
                    delay(step.delayMs.coerceIn(600L, AdMemoryManager.MAX_STEP_DELAY_MS))
                }
                "back" -> {
                    if (captureAudit) {
                        CycleStateHolder.recordAuditEntry(
                            gameLabel = gameLabel,
                            screenState = "ruta_fija",
                            actionText = "BACK",
                            actionType = "back",
                            origin = origin,
                            reason = "Retroceso $stepNum/${steps.size} ejecutado localmente",
                            screenshot = thumb,
                        )
                    }
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    if (emergencyStopRequested) return false
                    delay(step.delayMs.coerceIn(600L, AdMemoryManager.MAX_STEP_DELAY_MS))
                }
                "home" -> {
                    if (captureAudit) {
                        CycleStateHolder.recordAuditEntry(
                            gameLabel = gameLabel,
                            screenState = "ruta_fija",
                            actionText = "HOME",
                            actionType = "home",
                            origin = origin,
                            reason = "Inicio global $stepNum/${steps.size} ejecutado localmente",
                            screenshot = thumb,
                        )
                    }
                    performGlobalAction(GLOBAL_ACTION_HOME)
                    if (emergencyStopRequested) return false
                    delay(step.delayMs.coerceIn(600L, AdMemoryManager.MAX_STEP_DELAY_MS))
                }
                "recent_close" -> {
                    if (captureAudit) {
                        CycleStateHolder.recordAuditEntry(
                            gameLabel = gameLabel,
                            screenState = "ruta_fija",
                            actionText = "RECENTS",
                            actionType = "recent_close",
                            origin = origin,
                            reason = "Cerrar app reciente $stepNum/${steps.size}",
                            screenshot = thumb,
                        )
                    }
                    closeCurrentGameViaRecents(gameLabel, 1)
                    if (emergencyStopRequested) return false
                    delay(step.delayMs.coerceIn(600L, AdMemoryManager.MAX_STEP_DELAY_MS))
                }
                "find_text" -> {
                    val query = step.queryText.trim()
                    if (query.isEmpty()) {
                        CycleStateHolder.appendLog("[$gameLabel] Búsqueda OCR sin texto configurado en paso $stepNum.")
                        if (!step.optionalSkip) return false
                    } else {
                        val timeoutMs = if (step.optionalSkip) {
                            OPTIONAL_IMAGE_TIMEOUT_MS
                        } else {
                            REQUIRED_IMAGE_TIMEOUT_MS
                        }
                        var deadlineMs = System.currentTimeMillis() + timeoutMs
                        var matched: OcrMatchResult? = null
                        var matchedScreenPreview: Bitmap? = null

                        while (currentCoroutineContext().isActive && !emergencyStopRequested) {
                            if (pendingStepJumpDelta != 0) {
                                idx = (idx + pendingStepJumpDelta).coerceIn(0, steps.lastIndex)
                                pendingStepJumpDelta = 0
                                jumpedStep = true
                                break
                            }
                            if (isExecutionPaused) {
                                liveAuditOverlay.updateExecutionState(
                                    step = stepNum,
                                    total = steps.size,
                                    statusLabel = "Pausado OCR \"$query\"",
                                    paused = true,
                                )
                                delay(200L)
                                deadlineMs += 200L
                                continue
                            }
                            val remainingSec = ((deadlineMs - System.currentTimeMillis()).coerceAtLeast(0L) + 999L) / 1_000L
                            liveAuditOverlay.updateExecutionState(
                                step = stepNum,
                                total = steps.size,
                                statusLabel = "OCR \"$query\" (${remainingSec}s)",
                                paused = false,
                            )
                            val screen = takeLiveScreenshot()
                            if (screen != null) {
                                val res = OcrTextMatcher.findText(screen, query)
                                if (res.found) {
                                    matched = res
                                    if (captureAudit) {
                                        matchedScreenPreview = createPreviewCopy(screen)
                                    }
                                    screen.recycle()
                                    break
                                }
                                screen.recycle()
                            }
                            if (System.currentTimeMillis() >= deadlineMs) break
                            delay(IMAGE_POLL_INTERVAL_MS)
                        }

                        if (emergencyStopRequested) {
                            matchedScreenPreview?.recycle()
                            return false
                        }

                        if (!jumpedStep) {
                            val hit = matched
                            if (hit == null) {
                                val modeTag = if (step.optionalSkip) "Opcional" else "Obligatorio"
                                val logMsg = "[$gameLabel] OCR $modeTag: \"$query\" no apareció en ${timeoutMs / 1_000L}s."
                                CycleStateHolder.appendLog(logMsg)
                                if (captureAudit) {
                                    val failThumb = takeLiveScreenshot()?.let { raw ->
                                        createPreviewCopy(raw).also { raw.recycle() }
                                    }
                                    CycleStateHolder.recordAuditEntry(
                                        gameLabel = gameLabel,
                                        screenState = if (step.optionalSkip) "ocr_omitido" else "ocr_no_encontrado",
                                        actionText = actionText,
                                        actionType = "wait",
                                        origin = origin,
                                        reason = logMsg,
                                        screenshot = failThumb,
                                    )
                                }
                                if (!step.optionalSkip) return false
                            } else {
                                val blockMsg = evaluateMillionLordsHardBlock(hit.centerX, hit.centerY)
                                if (blockMsg != null) {
                                    lastHardBlockMessage = blockMsg
                                    CycleStateHolder.appendLog("$blockMsg [OCR: \"$query\"]")
                                    CycleStateHolder.recordAuditEntry(
                                        gameLabel = gameLabel,
                                        screenState = "bloqueo_fisico",
                                        actionText = "OCR($query)->(${hit.centerX},${hit.centerY})",
                                        actionType = "blocked",
                                        x = hit.centerX,
                                        y = hit.centerY,
                                        origin = "Bloqueo Físico",
                                        reason = blockMsg,
                                        screenshot = matchedScreenPreview,
                                    )
                                    return false
                                }
                                liveAuditOverlay.updateExecutionState(
                                    step = stepNum,
                                    total = steps.size,
                                    statusLabel = "¡OCR! \"${hit.matchedText.take(20)}\" (${hit.centerX},${hit.centerY})",
                                    paused = isExecutionPaused,
                                )
                                CycleStateHolder.appendLog(
                                    "[$gameLabel] OCR encontró \"${hit.matchedText}\" en (${hit.centerX},${hit.centerY}) (0 tokens)."
                                )
                                if (captureAudit) {
                                    CycleStateHolder.recordAuditEntry(
                                        gameLabel = gameLabel,
                                        screenState = "find_text",
                                        actionText = "OCR($query)",
                                        actionType = "tap",
                                        x = hit.centerX,
                                        y = hit.centerY,
                                        origin = origin,
                                        reason = "ML Kit local encontró \"${hit.matchedText}\" en (${hit.centerX},${hit.centerY})",
                                        screenshot = matchedScreenPreview,
                                    )
                                }
                                liveAuditOverlay.showGestureIndicatorAndWait(
                                    normX = hit.centerX,
                                    normY = hit.centerY,
                                    isSwipe = false,
                                    durationMs = LiveAuditOverlay.FIND_IMAGE_INDICATOR_MS,
                                )
                                if (emergencyStopRequested) return false
                                performNormalizedTap(hit.centerX, hit.centerY, showIndicator = false)
                                if (emergencyStopRequested || lastHardBlockMessage != null) return false
                                delay(step.delayMs.coerceIn(600L, AdMemoryManager.MAX_STEP_DELAY_MS))
                            }
                        }
                    }
                }
                "path" -> {
                    val points = AdMemoryManager.parsePathPoints(step.pathPoints)
                    if (points.size < 2) {
                        CycleStateHolder.appendLog("[$gameLabel] Ruta multi-puntos inválida en paso $stepNum (mínimo 2 puntos).")
                        return false
                    }
                    for ((px, py) in points) {
                        val blockMsg = evaluateMillionLordsHardBlock(px, py)
                        if (blockMsg != null) {
                            lastHardBlockMessage = blockMsg
                            CycleStateHolder.appendLog("$blockMsg [Ruta multi-puntos]")
                            CycleStateHolder.recordAuditEntry(
                                gameLabel = gameLabel,
                                screenState = "bloqueo_fisico",
                                actionText = actionText,
                                actionType = "blocked",
                                x = px,
                                y = py,
                                origin = "Bloqueo Físico",
                                reason = blockMsg,
                                screenshot = thumb,
                            )
                            return false
                        }
                    }
                    if (captureAudit) {
                        CycleStateHolder.recordAuditEntry(
                            gameLabel = gameLabel,
                            screenState = "ruta_fija",
                            actionText = actionText,
                            actionType = "swipe",
                            x = points.first().first,
                            y = points.first().second,
                            x2 = points.last().first,
                            y2 = points.last().second,
                            origin = origin,
                            reason = "Trazado continuo de ${points.size} puntos (${step.durationMs}ms)",
                            screenshot = thumb,
                        )
                    }
                    performNormalizedPath(
                        points = points,
                        durationMs = step.durationMs.coerceIn(
                            LocalRouteStep.MIN_PATH_DURATION_MS,
                            LocalRouteStep.MAX_PATH_DURATION_MS,
                        ),
                    )
                    if (emergencyStopRequested) return false
                    delay(step.delayMs.coerceIn(600L, AdMemoryManager.MAX_STEP_DELAY_MS))
                }
                "open_app" -> {
                    val pkg = step.targetPackage.trim()
                    if (pkg.isEmpty() || packageManager.getLaunchIntentForPackage(pkg) == null) {
                        CycleStateHolder.appendLog("[$gameLabel] App no instalada o paquete vacío: $pkg")
                        return false
                    }
                    if (captureAudit) {
                        CycleStateHolder.recordAuditEntry(
                            gameLabel = gameLabel,
                            screenState = "ruta_fija",
                            actionText = actionText,
                            actionType = "open_app",
                            origin = origin,
                            reason = "Abrir app $pkg (Paso $stepNum/${steps.size})",
                            screenshot = thumb,
                        )
                    }
                    activePackageName = pkg
                    activeInShopContext = false
                    activeDuringAd = false
                    launchGame(pkg)
                    if (emergencyStopRequested) return false
                    delay(step.delayMs.coerceIn(600L, AdMemoryManager.MAX_STEP_DELAY_MS))
                }
                "paste_text" -> {
                    val clipboard = getSystemService(ClipboardManager::class.java)
                    if (step.queryText.isNotBlank()) {
                        clipboard?.setPrimaryClip(ClipData.newPlainText("AdAgent", step.queryText))
                    }
                    val inputNode = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    var pasted = inputNode?.performAction(AccessibilityNodeInfo.ACTION_PASTE) == true
                    if (!pasted && inputNode != null && step.queryText.isNotBlank()) {
                        val args = Bundle().apply {
                            putCharSequence(
                                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                                step.queryText,
                            )
                        }
                        pasted = inputNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    }
                    if (!pasted) {
                        CycleStateHolder.appendLog(
                            "[$gameLabel] No se encontró campo enfocado para pegar texto (Paso $stepNum)",
                        )
                    }
                    if (captureAudit) {
                        CycleStateHolder.recordAuditEntry(
                            gameLabel = gameLabel,
                            screenState = "ruta_fija",
                            actionText = actionText,
                            actionType = "paste_text",
                            origin = origin,
                            reason = if (pasted) {
                                "Texto pegado (Paso $stepNum/${steps.size})"
                            } else {
                                "Portapapeles actualizado; sin foco de entrada (Paso $stepNum/${steps.size})"
                            },
                            screenshot = thumb,
                        )
                    }
                    if (emergencyStopRequested) return false
                    delay(step.delayMs.coerceIn(500L, AdMemoryManager.MAX_STEP_DELAY_MS))
                }
                "copy_text" -> {
                    val clipboard = getSystemService(ClipboardManager::class.java)
                    var copiedText: String
                    if (step.queryText.isNotBlank()) {
                        copiedText = step.queryText
                        clipboard?.setPrimaryClip(ClipData.newPlainText("AdAgent", copiedText))
                    } else {
                        val focusedNode = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                            ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
                        val actionCopied = focusedNode?.performAction(AccessibilityNodeInfo.ACTION_COPY) == true
                        val nodeText = focusedNode?.text?.toString().orEmpty()
                        if (nodeText.isNotBlank()) {
                            clipboard?.setPrimaryClip(ClipData.newPlainText("AdAgent", nodeText))
                            copiedText = nodeText
                        } else if (actionCopied) {
                            copiedText = "(selección)"
                        } else {
                            copiedText = ""
                        }
                    }
                    if (copiedText.isEmpty()) {
                        CycleStateHolder.appendLog(
                            "[$gameLabel] No se encontró texto enfocado para copiar (Paso $stepNum)",
                        )
                    }
                    if (captureAudit) {
                        CycleStateHolder.recordAuditEntry(
                            gameLabel = gameLabel,
                            screenState = "ruta_fija",
                            actionText = actionText,
                            actionType = "copy_text",
                            origin = origin,
                            reason = if (copiedText.isNotEmpty()) {
                                "Copiado al portapapeles (Paso $stepNum/${steps.size})"
                            } else {
                                "Sin texto para copiar (Paso $stepNum/${steps.size})"
                            },
                            screenshot = thumb,
                        )
                    }
                    if (emergencyStopRequested) return false
                    delay(step.delayMs.coerceIn(500L, AdMemoryManager.MAX_STEP_DELAY_MS))
                }
                "random_tap" -> {
                    val minX = minOf(step.x, step.x2).coerceIn(0, 1000)
                    val maxX = maxOf(step.x, step.x2).coerceIn(0, 1000)
                    val minY = minOf(step.y, step.y2).coerceIn(0, 1000)
                    val maxY = maxOf(step.y, step.y2).coerceIn(0, 1000)
                    val rx = Random.nextInt(minX, maxX + 1).coerceIn(0, 1000)
                    val ry = Random.nextInt(minY, maxY + 1).coerceIn(0, 1000)
                    val blockMsg = evaluateMillionLordsHardBlock(rx, ry)
                    if (blockMsg != null) {
                        lastHardBlockMessage = blockMsg
                        CycleStateHolder.appendLog("[$gameLabel] $blockMsg")
                        CycleStateHolder.recordAuditEntry(
                            gameLabel = gameLabel,
                            screenState = "bloqueo_fisico",
                            actionText = actionText,
                            actionType = "blocked",
                            x = rx,
                            y = ry,
                            origin = "Bloqueo Físico",
                            reason = blockMsg,
                            screenshot = thumb,
                        )
                        return false
                    }
                    if (captureAudit) {
                        CycleStateHolder.recordAuditEntry(
                            gameLabel = gameLabel,
                            screenState = "ruta_fija",
                            actionText = actionText,
                            actionType = "random_tap",
                            x = rx,
                            y = ry,
                            origin = origin,
                            reason = "Toque aleatorio ($rx, $ry) en Paso $stepNum/${steps.size}",
                            screenshot = thumb,
                        )
                    }
                    performNormalizedTap(rx, ry)
                    if (emergencyStopRequested || lastHardBlockMessage != null) return false
                    delay(step.delayMs.coerceIn(600L, AdMemoryManager.MAX_STEP_DELAY_MS))
                }
                "wait" -> {
                    if (captureAudit) {
                        CycleStateHolder.recordAuditEntry(
                            gameLabel = gameLabel,
                            screenState = "ruta_fija",
                            actionText = actionText,
                            actionType = "wait",
                            origin = origin,
                            reason = "Espera $stepNum/${steps.size}",
                            screenshot = thumb,
                        )
                    }
                    delay(step.delayMs.coerceIn(500L, AdMemoryManager.MAX_STEP_DELAY_MS))
                }
                else -> {
                    CycleStateHolder.appendLog("[$gameLabel] Paso local desconocido: ${step.action}")
                }
            }

            if (!jumpedStep) {
                idx++
            }
        }
        return !emergencyStopRequested && lastHardBlockMessage == null
    }

    private fun formatStepShortLabel(step: LocalRouteStep): String = when (step.action) {
        "tap" -> "TAP(${step.x},${step.y})"
        "swipe" -> "SWIPE(${step.x},${step.y}->${step.x2},${step.y2})"
        "path" -> {
            val count = AdMemoryManager.parsePathPoints(step.pathPoints).size
            "RUTA($count pts)"
        }
        "open_app" -> "APP(${step.targetPackage.substringAfterLast('.')})"
        "back" -> "BACK"
        "home" -> "HOME"
        "recent_close" -> "RECIENTES"
        "find_image" -> {
            val name = step.label.ifBlank { "imagen" }
            "IMG($name, ${step.similarityPercent}%)"
        }
        "find_text" -> {
            val q = step.queryText.ifBlank { step.label }.take(18)
            "OCR(\"$q\")"
        }
        "paste_text" -> "PASTE"
        "copy_text" -> "COPY"
        "random_tap" -> "RAND(${step.x},${step.y}-${step.x2},${step.y2})"
        "wait" -> {
            val secs = step.delayMs / 1_000L
            if (step.delayMs % 1_000L == 0L) "WAIT ${secs}s" else "WAIT ${step.delayMs}ms"
        }
        else -> step.action.uppercase()
    }

    private fun evaluateMillionLordsHardBlock(normX: Int, normY: Int): String? {
        if (!activePackageName.equals(MILLION_LORDS_PACKAGE, ignoreCase = true)) return null
        val isAvatarInventoryZone = normX < 130 && normY < 235
        val isRecruiterClaimZone = !(activeInShopContext || activeDuringAd) &&
            normX in 380..620 && normY in 730..860
        return if (isAvatarInventoryZone || isRecruiterClaimZone) {
            "BLOQUEO FÍSICO: Intento de toque en zona prohibida ($normX, $normY) cancelado"
        } else {
            null
        }
    }

    private fun computeCooldownAlarmDelay(cooldownSecondsRemaining: Int): Long? {
        return if (cooldownSecondsRemaining > 0) {
            cooldownSecondsRemaining.toLong() + COOLDOWN_BUFFER_SECONDS
        } else {
            null
        }
    }

    private fun saveConfirmedSuccess(
        game: GameTarget,
        gameLabel: String,
        signature: String,
        successfulSteps: List<String>,
        navigationSteps: List<String>,
        localRouteSteps: List<LocalRouteStep>,
        adButtonTap: LocalRouteStep?,
        localCloseSteps: List<LocalRouteStep>,
        shopEntryCoords: String,
        adButtonCoords: String,
    ) {
        val adStepsText = successfulSteps.joinToString(" -> ").ifBlank { "esperar -> recompensa" }
        memoryManager.recordSuccess(
            adSignature = signature,
            stepDescription = adStepsText,
            localCloseSteps = localCloseSteps.take(MAX_LOCAL_STEPS),
        )

        val navStepsText = navigationSteps.joinToString(" -> ").ifBlank { adStepsText }
        memoryManager.recordGameRoute(
            packageName = game.packageName,
            gameName = gameLabel,
            navigationSteps = navStepsText,
            localRouteSteps = localRouteSteps.take(MAX_LOCAL_STEPS),
            adButtonTap = adButtonTap,
            shopEntryCoords = shopEntryCoords,
            adButtonCoords = adButtonCoords,
        )
        CycleStateHolder.appendLog(
            "Éxito guardado en ads_memory.json: [$gameLabel / $signature] (pasos_previos=${localRouteSteps.size}, cierre=${localCloseSteps.size})."
        )
    }

    private suspend fun executeDecisionAction(
        decision: VisionDecision,
        gameLabel: String,
        duringAd: Boolean,
        allowLocalNavRecording: Boolean,
        successfulSteps: MutableList<String>,
        localNavSteps: MutableList<LocalRouteStep>,
        localAdCloseSteps: MutableList<LocalRouteStep>,
        onGestureDispatched: (PendingGesture) -> Unit,
    ) {
        if (decision.screenState == "external_app") {
            CycleStateHolder.appendLog("[$gameLabel] App externa detectada -> GLOBAL_ACTION_BACK.")
            performGlobalAction(GLOBAL_ACTION_BACK)
            successfulSteps.add("atras (app externa)")
            delay(2_200L)
            return
        }

        when (decision.action) {
            "tap" -> {
                // Modal oscuro de premio (centro ~500,500) -> esperar 3s para capturar tienda limpia;
                // flecha/X en esquinas -> esperar 5s para verificar segunda etapa del anuncio.
                val lowerReason = decision.reason.lowercase()
                val looksLikeRewardModal = (decision.x in 300..700 && decision.y in 300..700) ||
                    lowerReason.contains("zafiro") ||
                    lowerReason.contains("bolsa") ||
                    lowerReason.contains("premio") ||
                    lowerReason.contains("modal") ||
                    lowerReason.contains("emergente") ||
                    lowerReason.contains("recompensa obtenida")
                val waitAfterTap = when {
                    decision.screenState == "ad_action_ready" && looksLikeRewardModal -> REWARD_MODAL_WAIT_MS
                    decision.screenState == "ad_action_ready" -> AD_STAGE_WAIT_MS
                    else -> AFTER_TAP_WAIT_MS
                }

                val tapped = performNormalizedTap(decision.x, decision.y)
                if (tapped) {
                    onGestureDispatched(
                        PendingGesture(
                            isSwipe = false,
                            x = decision.x,
                            y = decision.y,
                            x2 = decision.x,
                            y2 = decision.y,
                            signature = decision.adSignature,
                            state = decision.screenState,
                            reason = decision.reason,
                            delayMs = waitAfterTap,
                            duringAd = duringAd,
                        )
                    )
                } else {
                    CycleStateHolder.appendLog("[$gameLabel] Falló tap en (${decision.x},${decision.y}).")
                }
                delay(waitAfterTap)
            }

            "swipe" -> {
                val swiped = performNormalizedSwipe(
                    x = decision.x,
                    y = decision.y,
                    x2 = decision.x2,
                    y2 = decision.y2,
                    durationMs = SWIPE_DURATION_MS,
                )
                if (swiped) {
                    onGestureDispatched(
                        PendingGesture(
                            isSwipe = true,
                            x = decision.x,
                            y = decision.y,
                            x2 = decision.x2,
                            y2 = decision.y2,
                            signature = decision.adSignature,
                            state = decision.screenState,
                            reason = decision.reason,
                            delayMs = AFTER_SWIPE_WAIT_MS,
                            duringAd = duringAd,
                        )
                    )
                } else {
                    CycleStateHolder.appendLog(
                        "[$gameLabel] Falló swipe (${decision.x},${decision.y}->${decision.x2},${decision.y2})."
                    )
                }
                delay(AFTER_SWIPE_WAIT_MS)
            }

            "back" -> {
                performGlobalAction(GLOBAL_ACTION_BACK)
                successfulSteps.add("atras")
                val backStep = LocalRouteStep(action = "back", delayMs = 2_000L)
                if (duringAd) {
                    if (localAdCloseSteps.size < MAX_LOCAL_STEPS) localAdCloseSteps.add(backStep)
                } else if (allowLocalNavRecording) {
                    if (localNavSteps.size < MAX_LOCAL_STEPS) localNavSteps.add(backStep)
                }
                delay(2_000L)
            }

            else -> {
                val waitMs = when (decision.screenState) {
                    "ad_playing" -> 4_000L
                    "ad_action_ready" -> AD_STAGE_WAIT_MS
                    "loading" -> 3_000L
                    else -> 2_200L
                }
                successfulSteps.add("esperar ${waitMs / 1000}s")
                if (duringAd && localAdCloseSteps.size < MAX_LOCAL_STEPS) {
                    localAdCloseSteps.add(LocalRouteStep(action = "wait", delayMs = waitMs))
                }
                delay(waitMs)
            }
        }
    }

    private fun buildActionKey(d: VisionDecision): String = if (d.action == "swipe") {
        "${d.action}:${d.x},${d.y}->${d.x2},${d.y2}"
    } else {
        "${d.action}:${d.x},${d.y}"
    }

    private fun formatGestureStep(g: PendingGesture): String = if (g.isSwipe) {
        "swipe (${g.x},${g.y}->${g.x2},${g.y2})"
    } else {
        "tocar (${g.x},${g.y})"
    }

    private fun formatAttemptEntry(d: VisionDecision): String {
        val bal = if (d.currencyBalance >= 0) " bal=${d.currencyBalance}" else ""
        val cd = if (d.cooldownActive) " cd=true" else ""
        return if (d.action == "swipe") {
            "${d.screenState} -> swipe(${d.x},${d.y}->${d.x2},${d.y2})$bal$cd [${d.adSignature}]"
        } else {
            "${d.screenState} -> ${d.action}(${d.x},${d.y})$bal$cd [${d.adSignature}]"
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

    private suspend fun performNormalizedTap(
        normX: Int,
        normY: Int,
        showIndicator: Boolean = true,
        enforceHardBlock: Boolean = true,
    ): Boolean {
        if (emergencyStopRequested) return false
        if (enforceHardBlock) {
            val blockMsg = evaluateMillionLordsHardBlock(normX, normY)
            if (blockMsg != null) {
                lastHardBlockMessage = blockMsg
                CycleStateHolder.appendLog(blockMsg)
                return false
            }
        }
        if (showIndicator) {
            liveAuditOverlay.showGestureIndicatorAndWait(normX = normX, normY = normY, isSwipe = false)
            if (emergencyStopRequested) return false
        }
        val (screenW, screenH) = getDisplayDimensions()
        val px = (normX.coerceIn(0, 1000) / 1000f * screenW).coerceIn(1f, (screenW - 1).toFloat())
        val py = (normY.coerceIn(0, 1000) / 1000f * screenH).coerceIn(1f, (screenH - 1).toFloat())

        val path = Path().apply { moveTo(px, py) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, TAP_DURATION_MS)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureSuspended(gesture, timeoutMs = 3_000L)
    }

    private suspend fun performNormalizedPath(
        points: List<Pair<Int, Int>>,
        durationMs: Long,
        showIndicator: Boolean = true,
    ): Boolean {
        if (emergencyStopRequested || points.size < 2) return false
        if (showIndicator) {
            liveAuditOverlay.showGestureIndicatorAndWait(
                normX = points.first().first,
                normY = points.first().second,
                normX2 = points.last().first,
                normY2 = points.last().second,
                isSwipe = true,
            )
            if (emergencyStopRequested) return false
        }
        val (screenW, screenH) = getDisplayDimensions()
        val path = Path().apply {
            points.forEachIndexed { index, (nx, ny) ->
                val px = (nx.coerceIn(0, 1000) / 1000f * screenW).coerceIn(1f, (screenW - 1).toFloat())
                val py = (ny.coerceIn(0, 1000) / 1000f * screenH).coerceIn(1f, (screenH - 1).toFloat())
                if (index == 0) moveTo(px, py) else lineTo(px, py)
            }
        }
        val safeDuration = durationMs.coerceIn(
            LocalRouteStep.MIN_PATH_DURATION_MS,
            LocalRouteStep.MAX_PATH_DURATION_MS,
        )
        val stroke = GestureDescription.StrokeDescription(path, 0L, safeDuration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureSuspended(gesture, timeoutMs = safeDuration + 3_000L)
    }

    private suspend fun performNormalizedSwipe(
        x: Int,
        y: Int,
        x2: Int,
        y2: Int,
        durationMs: Long = SWIPE_DURATION_MS,
        showIndicator: Boolean = true,
    ): Boolean {
        if (emergencyStopRequested) return false
        if (showIndicator) {
            liveAuditOverlay.showGestureIndicatorAndWait(
                normX = x,
                normY = y,
                normX2 = x2,
                normY2 = y2,
                isSwipe = true,
            )
            if (emergencyStopRequested) return false
        }
        val (screenW, screenH) = getDisplayDimensions()
        val startX = (x.coerceIn(0, 1000) / 1000f * screenW).coerceIn(1f, (screenW - 1).toFloat())
        val startY = (y.coerceIn(0, 1000) / 1000f * screenH).coerceIn(1f, (screenH - 1).toFloat())
        val endX = (x2.coerceIn(0, 1000) / 1000f * screenW).coerceIn(1f, (screenW - 1).toFloat())
        val endY = (y2.coerceIn(0, 1000) / 1000f * screenH).coerceIn(1f, (screenH - 1).toFloat())

        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureSuspended(gesture, timeoutMs = 4_000L)
    }

    private suspend fun dispatchGestureSuspended(
        gesture: GestureDescription,
        timeoutMs: Long,
    ): Boolean = withTimeoutOrNull(timeoutMs) {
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

    private data class PendingGesture(
        val isSwipe: Boolean,
        val x: Int,
        val y: Int,
        val x2: Int,
        val y2: Int,
        val signature: String,
        val state: String,
        val reason: String,
        val delayMs: Long,
        val duringAd: Boolean,
    )

    companion object {
        private const val MILLION_LORDS_PACKAGE = "com.millionvictories.games.millionlords"
        private const val SAFETY_SHUTDOWN_MESSAGE =
            "SEGURIDAD: Ruta fija desfasada o pantalla prohibida detectada 2 veces. Agente apagado para proteger la cuenta."
        private const val GAME_SAFETY_TIMEOUT_MS = 5 * 60_000L
        private const val STUCK_REPEAT_LIMIT = 8
        private const val MAX_LOCAL_STEPS = 15
        private const val MAX_LOCAL_LOADING_CHECKS = 2
        private const val COOLDOWN_BUFFER_SECONDS = 10L
        private const val TAP_DURATION_MS = 90L
        private const val SWIPE_DURATION_MS = 400L
        private const val SCREENSHOT_TIMEOUT_MS = 8_000L
        private const val INITIAL_LAUNCH_WAIT_MS = 4_500L
        private const val AFTER_AD_TRIGGER_WAIT_MS = 3_500L
        private const val AFTER_TAP_WAIT_MS = 3_200L
        private const val AFTER_SWIPE_WAIT_MS = 2_000L
        private const val REWARD_MODAL_WAIT_MS = 3_000L
        private const val AD_STAGE_WAIT_MS = 5_000L
        private const val BETWEEN_GAMES_WAIT_MS = 1_500L
        private const val RECENTS_OPEN_WAIT_MS = 1_200L
        private const val RECENTS_SWIPE_DURATION_MS = 250L
        private const val AFTER_RECENTS_CLOSE_WAIT_MS = 800L
        private const val OPTIONAL_IMAGE_TIMEOUT_MS = 3_000L
        private const val REQUIRED_IMAGE_TIMEOUT_MS = 15_000L
        private const val IMAGE_POLL_INTERVAL_MS = 600L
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
