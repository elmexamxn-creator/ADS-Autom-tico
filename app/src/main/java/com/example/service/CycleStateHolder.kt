package com.example.service

import android.graphics.Bitmap
import com.example.network.VisionDecision
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CycleLogEntry(
    val timestamp: String,
    val message: String,
)

data class AuditActionEntry(
    val id: Long,
    val timestamp: String,
    val gameLabel: String,
    val screenState: String,
    val actionText: String,
    val actionType: String,
    val x: Int = 0,
    val y: Int = 0,
    val x2: Int = 0,
    val y2: Int = 0,
    val origin: String,
    val reason: String,
    val screenshot: Bitmap? = null,
)

data class CycleSnapshot(
    val isRunning: Boolean = false,
    val isAccessibilityConnected: Boolean = false,
    val isRecordingRoute: Boolean = false,
    val recordingPackage: String = "",
    val recordingStepCount: Int = 0,
    val currentStatus: String = "En espera",
    val currentGameLabel: String = "",
    val activeGameIndex: Int = 0,
    val totalEnabledGames: Int = 0,
    val stepIndex: Int = 0,
    val currentBalance: Int = -1,
    val initialBalance: Int = -1,
    val sawAd: Boolean = false,
    val cooldownActive: Boolean = false,
    val latestDecision: VisionDecision? = null,
    val latestScreenshot: Bitmap? = null,
    val recentAttempts: List<String> = emptyList(),
    val logs: List<CycleLogEntry> = emptyList(),
    val auditEntries: List<AuditActionEntry> = emptyList(),
)

object CycleStateHolder {

    private val _state = MutableStateFlow(CycleSnapshot())
    val state: StateFlow<CycleSnapshot> = _state.asStateFlow()

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private var nextAuditId = 1L

    fun setAccessibilityConnected(connected: Boolean) {
        _state.update { it.copy(isAccessibilityConnected = connected) }
    }

    fun setRecordingState(recording: Boolean, packageName: String = "", stepCount: Int = 0) {
        _state.update {
            it.copy(
                isRecordingRoute = recording,
                recordingPackage = if (recording) packageName else "",
                recordingStepCount = if (recording) stepCount else 0,
            )
        }
    }

    fun startCycle(status: String, totalGames: Int) {
        _state.update { current ->
            CycleSnapshot(
                isRunning = true,
                isAccessibilityConnected = current.isAccessibilityConnected,
                currentStatus = status,
                activeGameIndex = 0,
                totalEnabledGames = totalGames,
                stepIndex = 0,
                currentBalance = -1,
                initialBalance = -1,
                sawAd = false,
                cooldownActive = false,
                latestDecision = null,
                latestScreenshot = current.latestScreenshot,
                recentAttempts = emptyList(),
                logs = listOf(CycleLogEntry(timeFormat.format(Date()), status)),
                auditEntries = emptyList(),
            )
        }
    }

    fun startAuditSession(clearPrevious: Boolean = true) {
        if (!clearPrevious) return
        _state.update { it.copy(auditEntries = emptyList()) }
    }

    fun recordAuditEntry(
        gameLabel: String,
        screenState: String,
        actionText: String,
        actionType: String,
        x: Int = 0,
        y: Int = 0,
        x2: Int = 0,
        y2: Int = 0,
        origin: String,
        reason: String,
        screenshot: Bitmap? = null,
    ) {
        val entry = AuditActionEntry(
            id = nextAuditId++,
            timestamp = timeFormat.format(Date()),
            gameLabel = gameLabel,
            screenState = screenState,
            actionText = actionText,
            actionType = actionType,
            x = x,
            y = y,
            x2 = x2,
            y2 = y2,
            origin = origin,
            reason = reason,
            screenshot = screenshot,
        )
        _state.update { current ->
            val updated = (current.auditEntries + entry).takeLast(MAX_AUDIT_ENTRIES)
            current.copy(auditEntries = updated)
        }
    }

    fun clearAuditHistory() {
        _state.update { current ->
            current.copy(
                auditEntries = emptyList(),
                recentAttempts = emptyList(),
                logs = emptyList(),
                latestDecision = null,
                latestScreenshot = null,
                currentBalance = -1,
                initialBalance = -1,
                stepIndex = 0,
                currentStatus = "Historial y rutas limpiados",
            )
        }
    }

    fun updateProgress(
        status: String,
        gameLabel: String = "",
        gameIndex: Int = -1,
        step: Int = -1,
    ) {
        _state.update { current ->
            val updatedLogs = (current.logs + CycleLogEntry(timeFormat.format(Date()), status))
                .takeLast(MAX_LOG_ENTRIES)
            current.copy(
                currentStatus = status,
                currentGameLabel = gameLabel.ifBlank { current.currentGameLabel },
                activeGameIndex = if (gameIndex >= 0) gameIndex else current.activeGameIndex,
                stepIndex = if (step >= 0) step else current.stepIndex,
                logs = updatedLogs,
            )
        }
    }

    fun updateLiveVision(
        screenshot: Bitmap,
        decision: VisionDecision,
        recentAttempts: List<String>,
        step: Int,
        gameLabel: String,
        initialBalance: Int,
        currentBalance: Int,
        sawAd: Boolean,
    ) {
        _state.update { current ->
            val actionPart = if (decision.action == "swipe") {
                "swipe(${decision.x},${decision.y}->${decision.x2},${decision.y2})"
            } else {
                "${decision.action}(${decision.x},${decision.y})"
            }
            val balanceTag = if (currentBalance >= 0) " • Saldo:$currentBalance" else ""
            val msg = "[$gameLabel #$step] ${decision.screenState} -> $actionPart$balanceTag · ${decision.adSignature}"
            val updatedLogs = (current.logs + CycleLogEntry(timeFormat.format(Date()), msg))
                .takeLast(MAX_LOG_ENTRIES)
            current.copy(
                currentStatus = decision.reason.ifBlank { msg },
                currentGameLabel = gameLabel,
                stepIndex = step,
                currentBalance = currentBalance,
                initialBalance = initialBalance,
                sawAd = sawAd,
                cooldownActive = decision.cooldownActive,
                latestScreenshot = screenshot,
                latestDecision = decision,
                recentAttempts = recentAttempts.takeLast(3),
                logs = updatedLogs,
            )
        }
    }

    fun finishCycle(summary: String) {
        _state.update { current ->
            val updatedLogs = (current.logs + CycleLogEntry(timeFormat.format(Date()), summary))
                .takeLast(MAX_LOG_ENTRIES)
            current.copy(
                isRunning = false,
                currentStatus = summary,
                logs = updatedLogs,
            )
        }
    }

    fun appendLog(message: String) {
        _state.update { current ->
            val updatedLogs = (current.logs + CycleLogEntry(timeFormat.format(Date()), message))
                .takeLast(MAX_LOG_ENTRIES)
            current.copy(logs = updatedLogs)
        }
    }

    private const val MAX_LOG_ENTRIES = 50
    private const val MAX_AUDIT_ENTRIES = 15
}
