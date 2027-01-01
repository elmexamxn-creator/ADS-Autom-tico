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

            if (currentCoroutineContext().isActive) {
                closeCurrentGameViaRecents(label, gamePosition)
            }
            delay(BETWEEN_GAMES_WAIT_MS)
        }

        return CycleOutcome(
            processedGames = processedGames,
            nextAlarmDelaySeconds = minCooldownDelaySeconds,
        )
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
                                return delaySec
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
                            return delaySec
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
                            return delaySec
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
                        return delaySec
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
                        return delaySec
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
                            return delaySec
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
                        allowLocalNavRecording = !localRouteRecordingStopped && !sawAd && !inAdNow,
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
        private const val AFTER_AD_TRIGGER_WAIT_MS = 3_500L
        private const val AFTER_TAP_WAIT_MS = 3_200L
        private const val AFTER_SWIPE_WAIT_MS = 2_000L
        private const val REWARD_MODAL_WAIT_MS = 3_000L
        private const val AD_STAGE_WAIT_MS = 5_000L
        private const val BETWEEN_GAMES_WAIT_MS = 1_500L
        private const val RECENTS_OPEN_WAIT_MS = 1_200L
        private const val RECENTS_SWIPE_DURATION_MS = 250L
        private const val AFTER_RECENTS_CLOSE_WAIT_MS = 800L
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
