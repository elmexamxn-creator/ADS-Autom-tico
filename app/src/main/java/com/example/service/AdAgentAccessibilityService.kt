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
import com.example.data.LocalRouteStep
import com.example.network.GeminiVisionClient
import com.example.network.VisionDecision
import com.example.network.VisionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.abs

data class CycleOutcome(
    val processedGames: Int,
    val nextAlarmDelaySeconds: Long? = null,
)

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

    fun returnHome() {
        performGlobalAction(GLOBAL_ACTION_HOME)
    }

    /**
     * Recorre secuencialmente únicamente los juegos activados en [games].
     * Usa piloto automático local para rutas guardadas y cierre local en anuncios conocidos
     * para reducir el consumo de tokens de Gemini.
     */
    suspend fun runAutonomousCycle(
        games: List<GameTarget>,
        apiKey: String,
        modelName: String,
        onStatusUpdate: (notificationText: String) -> Unit,
    ): CycleOutcome {
        var processedGames = 0
        var minCooldownDelaySeconds: Long? = null

        for ((index, game) in games.withIndex()) {
            if (!currentCoroutineContext().isActive) break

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

            launchGame(game.packageName)
            delay(INITIAL_LAUNCH_WAIT_MS)

            val gameCooldownDelay = runSingleGameLoop(
                game = game,
                gameLabel = label,
                gameIndex = gamePosition,
                totalGames = games.size,
                apiKey = apiKey,
                modelName = modelName,
                onStatusUpdate = onStatusUpdate,
            )

            if (gameCooldownDelay != null && gameCooldownDelay > 0L) {
                minCooldownDelaySeconds = if (minCooldownDelaySeconds == null) {
                    gameCooldownDelay
                } else {
                    minOf(minCooldownDelaySeconds, gameCooldownDelay)
                }
            }

            CycleStateHolder.updateProgress(
                status = "Cerrando $label y volviendo a Inicio…",
                gameLabel = label,
                gameIndex = gamePosition,
            )
            performGlobalAction(GLOBAL_ACTION_HOME)
            delay(BETWEEN_GAMES_WAIT_MS)
        }

        return CycleOutcome(
            processedGames = processedGames,
            nextAlarmDelaySeconds = minCooldownDelaySeconds,
        )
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
    ): Long? {
        val startTimeMs = System.currentTimeMillis()
        var step = 0
        var rewardClaimed = false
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
        var shopEntryCoords = ""
        var adButtonCoords = ""

        var previousFingerprint: IntArray? = null
        var pendingAction: PendingGesture? = null

        var lastActionKey = ""
        var sameActionNoChangeCount = 0
        var stallRecoveries = 0

        var triedLocalAdReplay = false
        var awaitingLocalRouteCheck = false
        var localRouteLoadingChecks = 0

        // --- PILOTO AUTOMÁTICO LOCAL (0 llamadas a Gemini para navegar hasta el anuncio) ---
        val savedRoute = memoryManager.getLocalRouteSteps(game.packageName)
        if (savedRoute.isNotEmpty() && currentCoroutineContext().isActive) {
            CycleStateHolder.appendLog(
                "[$gameLabel] Piloto automático local: ejecutando ${savedRoute.size} pasos sin Gemini."
            )
            onStatusUpdate("$gameLabel ($gameIndex/$totalGames) · Piloto local (${savedRoute.size} pasos)")
            replayLocalSteps(savedRoute, gameLabel)
            localNavSteps.addAll(savedRoute.take(MAX_LOCAL_STEPS))
            awaitingLocalRouteCheck = true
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
                return null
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
                    navigationSteps.add(stepDesc)

                    val localStep = LocalRouteStep(
                        action = if (gesture.isSwipe) "swipe" else "tap",
                        x = gesture.x,
                        y = gesture.y,
                        x2 = gesture.x2,
                        y2 = gesture.y2,
                        delayMs = gesture.delayMs,
                    )
                    if (gesture.duringAd) {
                        if (localAdCloseSteps.size < MAX_LOCAL_STEPS) {
                            localAdCloseSteps.add(localStep)
                        }
                    } else if (!awaitingLocalRouteCheck) {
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

            val knownSummary = memoryManager.getCompactSummary()
            val gameRouteSummary = memoryManager.getGameRouteSummary(game.packageName)
            val balDisplay = if (latestBalance >= 0) "$latestBalance" else "—"
            onStatusUpdate("$gameLabel ($gameIndex/$totalGames) · Paso $step · Saldo: $balDisplay")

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
                        // Guardamos el saldo inicial mientras aún no hemos visto el anuncio
                        if (!sawAd) {
                            initialBalance = decision.currencyBalance
                        }
                    }

                    val inAdNow = decision.screenState == "ad_playing" || decision.screenState == "ad_action_ready"

                    // --- VALIDACIÓN DEL PILOTO AUTOMÁTICO LOCAL ---
                    if (awaitingLocalRouteCheck) {
                        when {
                            inAdNow -> {
                                awaitingLocalRouteCheck = false
                                CycleStateHolder.appendLog(
                                    "[$gameLabel] Ruta local exitosa: anuncio abierto con 0 llamadas de navegación."
                                )
                            }
                            decision.cooldownActive && decision.screenState == "lobby" -> {
                                awaitingLocalRouteCheck = false
                                val delaySec = computeCooldownAlarmDelay(decision.cooldownSecondsRemaining)
                                val logText = if (delaySec != null) {
                                    "[$gameLabel] Ruta local llegó a enfriamiento (${decision.cooldownSecondsRemaining}s). Programando alarma en ${delaySec}s."
                                } else {
                                    "[$gameLabel] Ruta local llegó a enfriamiento activo. Saliendo del juego."
                                }
                                CycleStateHolder.appendLog(logText)
                                bitmap.recycle()
                                return delaySec
                            }
                            decision.screenState == "loading" && localRouteLoadingChecks < MAX_LOCAL_LOADING_CHECKS -> {
                                localRouteLoadingChecks++
                                CycleStateHolder.appendLog(
                                    "[$gameLabel] Pantalla cargando tras ruta local ($localRouteLoadingChecks/$MAX_LOCAL_LOADING_CHECKS). Esperando 3s…"
                                )
                                delay(3_000L)
                                bitmap.recycle()
                                continue
                            }
                            else -> {
                                awaitingLocalRouteCheck = false
                                memoryManager.clearLocalRoute(game.packageName)
                                localNavSteps.clear()
                                CycleStateHolder.appendLog(
                                    "[$gameLabel] Ruta local no abrió anuncio (${decision.screenState}). Borrada; volviendo a exploración con Gemini."
                                )
                            }
                        }
                    }

                    if (inAdNow) {
                        sawAd = true
                    }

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

                    // --- EJECUCIÓN LOCAL DE ANUNCIOS CONOCIDOS (success_count >= 2) ---
                    if (inAdNow && !triedLocalAdReplay) {
                        val trusted = memoryManager.getTrustedAdPattern(decision.adSignature)
                        if (trusted != null) {
                            triedLocalAdReplay = true
                            CycleStateHolder.appendLog(
                                "[$gameLabel] Anuncio conocido [${trusted.adSignature}] (ok=${trusted.successCount}): ejecutando ${trusted.localCloseSteps.size} pasos locales."
                            )
                            onStatusUpdate("$gameLabel · Cierre local [${trusted.adSignature}]")
                            replayLocalSteps(trusted.localCloseSteps, gameLabel)
                            localAdCloseSteps.clear()
                            localAdCloseSteps.addAll(trusted.localCloseSteps.take(MAX_LOCAL_STEPS))
                            bitmap.recycle()
                            continue
                        }
                    }

                    // --- VERIFICACIÓN SOBRE LA TIENDA LIMPIA (No salir sobre modal oscuro de "10 zafiros") ---
                    val balanceIncreased = initialBalance >= 0 && decision.currencyBalance > initialBalance
                    val isCleanShop = sawAd && decision.screenState == "lobby"

                    if (isCleanShop && (balanceIncreased || decision.cooldownActive)) {
                        val reasonTag = if (balanceIncreased) {
                            "Saldo aumentó: $initialBalance → ${decision.currencyBalance}"
                        } else {
                            "Enfriamiento activo detectado"
                        }
                        val delaySec = if (decision.cooldownActive) {
                            computeCooldownAlarmDelay(decision.cooldownSecondsRemaining)
                        } else {
                            null
                        }
                        CycleStateHolder.appendLog("[$gameLabel] Tienda limpia verificada ($reasonTag). Guardando éxito…")
                        saveConfirmedSuccess(
                            game = game,
                            gameLabel = gameLabel,
                            signature = lastSignature,
                            successfulSteps = successfulSteps,
                            navigationSteps = navigationSteps,
                            localRouteSteps = localNavSteps,
                            localCloseSteps = localAdCloseSteps,
                            shopEntryCoords = shopEntryCoords,
                            adButtonCoords = adButtonCoords,
                        )
                        rewardClaimed = true
                        bitmap.recycle()
                        return delaySec
                    }

                    // Si el modelo dijo reward_confirmed pero aún vemos un saldo igual o sin cooldown,
                    // NO salir todavía: verificar primero una captura limpia de la tienda.
                    if (decision.screenState == "reward_confirmed" && sawAd) {
                        if (balanceIncreased || decision.cooldownActive) {
                            val reasonTag = if (balanceIncreased) {
                                "Saldo aumentó: $initialBalance → ${decision.currencyBalance}"
                            } else {
                                "Enfriamiento activo confirmado"
                            }
                            val delaySec = if (decision.cooldownActive) {
                                computeCooldownAlarmDelay(decision.cooldownSecondsRemaining)
                            } else {
                                null
                            }
                            CycleStateHolder.appendLog("[$gameLabel] Recompensa verificada ($reasonTag). Guardando éxito…")
                            saveConfirmedSuccess(
                                game = game,
                                gameLabel = gameLabel,
                                signature = lastSignature,
                                successfulSteps = successfulSteps,
                                navigationSteps = navigationSteps,
                                localRouteSteps = localNavSteps,
                                localCloseSteps = localAdCloseSteps,
                                shopEntryCoords = shopEntryCoords,
                                adButtonCoords = adButtonCoords,
                            )
                            rewardClaimed = true
                            bitmap.recycle()
                            return delaySec
                        } else {
                            CycleStateHolder.appendLog(
                                "[$gameLabel] Modal o confirmación sin tienda limpia verificada. Tocando (500,500) y esperando 3s…"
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
                        triedLocalAdReplay = false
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
                        return delaySec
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

                    // --- EJECUCIÓN DE ACCIÓN (Nunca salir ni presionar Recientes durante un anuncio) ---
                    executeDecisionAction(
                        decision = decision,
                        gameLabel = gameLabel,
                        duringAd = inAdNow,
                        successfulSteps = successfulSteps,
                        localNavSteps = localNavSteps,
                        localAdCloseSteps = localAdCloseSteps,
                    ) { gesture ->
                        pendingAction = gesture
                    }
                }
            }

            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
        return null
    }

    private suspend fun replayLocalSteps(steps: List<LocalRouteStep>, gameLabel: String) {
        for (step in steps) {
            if (!currentCoroutineContext().isActive) return
            when (step.action) {
                "tap" -> {
                    performNormalizedTap(step.x, step.y)
                    delay(step.delayMs.coerceIn(600L, 12_000L))
                }
                "swipe" -> {
                    performNormalizedSwipe(step.x, step.y, step.x2, step.y2, SWIPE_DURATION_MS)
                    delay(step.delayMs.coerceIn(600L, 12_000L))
                }
                "back" -> {
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    delay(step.delayMs.coerceIn(600L, 10_000L))
                }
                "wait" -> {
                    delay(step.delayMs.coerceIn(500L, 45_000L))
                }
                else -> {
                    CycleStateHolder.appendLog("[$gameLabel] Paso local desconocido: ${step.action}")
                }
            }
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
            shopEntryCoords = shopEntryCoords,
            adButtonCoords = adButtonCoords,
        )
        CycleStateHolder.appendLog(
            "Éxito guardado en ads_memory.json: [$gameLabel / $signature] (ruta=${localRouteSteps.size}, cierre=${localCloseSteps.size})."
        )
    }

    private suspend fun executeDecisionAction(
        decision: VisionDecision,
        gameLabel: String,
        duringAd: Boolean,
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
                } else {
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

    private suspend fun performNormalizedTap(normX: Int, normY: Int): Boolean {
        val (screenW, screenH) = getDisplayDimensions()
        val px = (normX.coerceIn(0, 1000) / 1000f * screenW).coerceIn(1f, (screenW - 1).toFloat())
        val py = (normY.coerceIn(0, 1000) / 1000f * screenH).coerceIn(1f, (screenH - 1).toFloat())

        val path = Path().apply { moveTo(px, py) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, TAP_DURATION_MS)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureSuspended(gesture, timeoutMs = 3_000L)
    }

    private suspend fun performNormalizedSwipe(
        x: Int,
        y: Int,
        x2: Int,
        y2: Int,
        durationMs: Long = SWIPE_DURATION_MS,
    ): Boolean {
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
        private const val GAME_SAFETY_TIMEOUT_MS = 5 * 60_000L
        private const val STUCK_REPEAT_LIMIT = 8
        private const val MAX_LOCAL_STEPS = 15
        private const val MAX_LOCAL_LOADING_CHECKS = 2
        private const val COOLDOWN_BUFFER_SECONDS = 10L
        private const val TAP_DURATION_MS = 90L
        private const val SWIPE_DURATION_MS = 400L
        private const val SCREENSHOT_TIMEOUT_MS = 8_000L
        private const val INITIAL_LAUNCH_WAIT_MS = 4_500L
        private const val AFTER_TAP_WAIT_MS = 3_200L
        private const val AFTER_SWIPE_WAIT_MS = 2_000L
        private const val REWARD_MODAL_WAIT_MS = 3_000L
        private const val AD_STAGE_WAIT_MS = 5_000L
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
