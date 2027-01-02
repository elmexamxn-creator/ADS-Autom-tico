package com.example.ui

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AdMemoryManager
import com.example.data.AdPattern
import com.example.data.AgentConfig
import com.example.data.GameRouteMemory
import com.example.data.GameTarget
import com.example.data.LocalRouteStep
import com.example.data.PreferencesManager
import com.example.receiver.HourlyAlarmReceiver
import com.example.service.AdAgentAccessibilityService
import com.example.service.CycleForegroundService
import com.example.service.CycleSnapshot
import com.example.service.CycleStateHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AdAgentTab { CONTROL, VISION, AUDIT, MEMORY }

data class LaunchableApp(
    val label: String,
    val packageName: String,
    val icon: ImageBitmap?,
)

data class AdAgentUiState(
    val selectedTab: AdAgentTab = AdAgentTab.CONTROL,
    val apiKeyInput: String = "",
    val selectedModel: String = PreferencesManager.DEFAULT_MODEL_NAME,
    val config: AgentConfig = AgentConfig(),
    val patterns: List<AdPattern> = emptyList(),
    val gameRoutes: List<GameRouteMemory> = emptyList(),
    val rawMemoryJson: String = "{}",
    val accessibilityEnabled: Boolean = false,
    val canDrawOverlays: Boolean = false,
    val canScheduleExactAlarm: Boolean = true,
    val ignoringBatteryOptimizations: Boolean = false,
    val notificationsGranted: Boolean = true,
    val installedApps: List<LaunchableApp> = emptyList(),
    val appIcons: Map<String, ImageBitmap> = emptyMap(),
    val editingRouteGame: GameTarget? = null,
    val snackbarMessage: String? = null,
)

class AdAgentViewModel(application: Application) : AndroidViewModel(application) {

    private val prefsManager = PreferencesManager(application)
    private val memoryManager = AdMemoryManager(application)

    private val _uiState = MutableStateFlow(AdAgentUiState())
    val uiState: StateFlow<AdAgentUiState> = _uiState.asStateFlow()

    val cycleState: StateFlow<CycleSnapshot> = CycleStateHolder.state

    init {
        refreshAll()
        loadInstalledApps()
    }

    fun selectTab(tab: AdAgentTab) {
        _uiState.update { it.copy(selectedTab = tab) }
        if (tab == AdAgentTab.MEMORY) refreshMemory()
    }

    fun onApiKeyChanged(value: String) {
        _uiState.update { it.copy(apiKeyInput = value) }
    }

    fun onModelSelected(modelName: String) {
        prefsManager.saveModelName(modelName)
        val cfg = prefsManager.loadConfig()
        _uiState.update {
            it.copy(
                selectedModel = cfg.modelName,
                config = cfg,
                snackbarMessage = "Modelo actualizado: ${cfg.modelName}",
            )
        }
    }

    fun clearSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun showMessage(message: String) {
        _uiState.update { it.copy(snackbarMessage = message) }
    }

    fun refreshAll() {
        val cfg = prefsManager.loadConfig()
        _uiState.update { current ->
            current.copy(
                config = cfg,
                apiKeyInput = current.apiKeyInput.ifEmpty { cfg.apiKey },
                selectedModel = cfg.modelName,
            )
        }
        refreshPermissions()
        refreshMemory()
    }

    fun refreshPermissions() {
        val app = getApplication<Application>()
        val cfg = prefsManager.loadConfig()
        val accEnabled = AdAgentAccessibilityService.isServiceEnabled(app)
        CycleStateHolder.setAccessibilityConnected(accEnabled)
        _uiState.update {
            it.copy(
                config = cfg,
                accessibilityEnabled = accEnabled,
                canDrawOverlays = Settings.canDrawOverlays(app),
                canScheduleExactAlarm = HourlyAlarmReceiver.canScheduleExact(app),
                ignoringBatteryOptimizations = isIgnoringBatteryOptimizations(app),
                notificationsGranted = hasNotificationPermission(app),
            )
        }
    }

    fun refreshMemory() {
        val patterns = memoryManager.getAllPatterns()
        val routes = memoryManager.getAllGameRoutes()
        val raw = memoryManager.getRawJson()
        _uiState.update { it.copy(patterns = patterns, gameRoutes = routes, rawMemoryJson = raw) }
    }

    fun saveApiKey() {
        prefsManager.saveApiKey(_uiState.value.apiKeyInput)
        prefsManager.saveModelName(_uiState.value.selectedModel)
        _uiState.update {
            it.copy(
                config = prefsManager.loadConfig(),
                snackbarMessage = "Configuración guardada",
            )
        }
    }

    fun addGame(packageName: String, displayName: String): Boolean {
        val added = prefsManager.addGame(packageName, displayName)
        val updated = prefsManager.loadConfig()
        _uiState.update {
            it.copy(
                config = updated,
                snackbarMessage = if (added) "Juego agregado a la lista" else "Ese paquete ya está en la lista",
            )
        }
        return added
    }

    fun toggleGame(game: GameTarget, enabled: Boolean) {
        prefsManager.toggleGame(game.packageName, enabled)
        _uiState.update { it.copy(config = prefsManager.loadConfig()) }
    }

    fun updateGameInstructions(game: GameTarget, instructions: String) {
        prefsManager.updateGameInstructions(game.packageName, instructions)
        _uiState.update {
            it.copy(
                config = prefsManager.loadConfig(),
                snackbarMessage = "Reglas guardadas para ${game.displayName}",
            )
        }
    }

    fun updateGameProfileSettings(
        game: GameTarget,
        repeatCount: Int,
        defaultDelayMs: Long,
        instructions: String,
    ) {
        prefsManager.updateGameProfileSettings(
            packageName = game.packageName,
            repeatCount = repeatCount,
            defaultDelayMs = defaultDelayMs,
            instructions = instructions,
        )
        val updatedConfig = prefsManager.loadConfig()
        _uiState.update { state ->
            val updatedEditing = state.editingRouteGame?.let { current ->
                if (current.packageName.equals(game.packageName, ignoreCase = true)) {
                    updatedConfig.games.firstOrNull {
                        it.packageName.equals(game.packageName, ignoreCase = true)
                    } ?: current
                } else {
                    current
                }
            }
            state.copy(
                config = updatedConfig,
                editingRouteGame = updatedEditing,
                snackbarMessage = "Ajustes guardados para ${game.displayName} (x$repeatCount)",
            )
        }
    }

    fun deleteGameRoute(packageName: String) {
        memoryManager.deleteGameRoute(packageName)
        refreshMemory()
    }

    fun startRecordingRoute(game: GameTarget) {
        val app = getApplication<Application>()
        val service = AdAgentAccessibilityService.instance
        if (!AdAgentAccessibilityService.isServiceEnabled(app) || service == null) {
            _uiState.update {
                it.copy(snackbarMessage = "Activa el Servicio de Accesibilidad antes de grabar una ruta.")
            }
            return
        }
        val launched = service.startRecordingRoute(game.packageName, game.displayName)
        if (!launched) {
            _uiState.update {
                it.copy(snackbarMessage = "No se pudo abrir ${game.displayName} para grabar la ruta.")
            }
        }
    }

    fun testFixedRoute(game: GameTarget) {
        val app = getApplication<Application>()
        val service = AdAgentAccessibilityService.instance
        if (!AdAgentAccessibilityService.isServiceEnabled(app) || service == null) {
            _uiState.update {
                it.copy(snackbarMessage = "Activa el Servicio de Accesibilidad antes de probar la ruta.")
            }
            return
        }
        val steps = memoryManager.getFixedUserRoute(game.packageName)
        if (steps.isEmpty()) {
            _uiState.update {
                it.copy(snackbarMessage = "Configura o graba una ruta fija primero para ${game.displayName}.")
            }
            return
        }
        val launched = service.testFixedRoute(game.packageName, game.displayName)
        _uiState.update {
            it.copy(
                snackbarMessage = if (launched) {
                    "Probando ruta fija de ${game.displayName} (${steps.size} pasos, 0 llamadas IA)…"
                } else {
                    "No se pudo abrir ${game.displayName} para probar la ruta."
                }
            )
        }
    }

    fun saveFixedUserRoute(
        game: GameTarget,
        scriptRaw: String,
        adCoordsRaw: String,
    ): String? {
        val parsed = AdMemoryManager.parseRouteScript(scriptRaw)
        val steps = parsed.getOrElse { err ->
            return err.message ?: "Sintaxis de ruta inválida."
        }
        if (steps.isEmpty()) {
            return "Agrega al menos un paso en la ruta (ej. WAIT 15s -> BACK -> TAP(144,270))."
        }
        val normalizedAdCoords = if (adCoordsRaw.isBlank()) {
            ""
        } else {
            AdMemoryManager.normalizeCoordsInput(adCoordsRaw).ifBlank {
                return "Coordenadas de \"Ver anuncio\" inválidas. Usa el formato (x,y), ej. (760,420)."
            }
        }
        memoryManager.saveFixedUserRoute(
            packageName = game.packageName,
            gameName = game.displayName,
            steps = steps,
            adButtonCoords = normalizedAdCoords,
        )
        refreshMemory()
        _uiState.update {
            it.copy(snackbarMessage = "Ruta fija guardada para ${game.displayName} (${steps.size} pasos)")
        }
        return null
    }

    fun openRouteEditor(game: GameTarget) {
        refreshMemory()
        _uiState.update { it.copy(editingRouteGame = game) }
    }

    fun closeRouteEditor() {
        refreshMemory()
        _uiState.update { it.copy(editingRouteGame = null) }
    }

    fun loadTemplateBitmap(imagePath: String): Bitmap? {
        return memoryManager.loadTemplateBitmap(imagePath)
    }

    fun deleteTemplateFile(imagePath: String) {
        memoryManager.deleteTemplateFile(imagePath)
    }

    fun saveFixedRouteSteps(
        game: GameTarget,
        steps: List<LocalRouteStep>,
        adCoordsRaw: String,
    ): String? {
        val normalizedAdCoords = if (adCoordsRaw.isBlank()) {
            ""
        } else {
            AdMemoryManager.normalizeCoordsInput(adCoordsRaw).ifBlank {
                return "Coordenadas de \"Ver anuncio\" inválidas. Usa el formato (x,y), ej. (760,420)."
            }
        }
        memoryManager.saveFixedUserRoute(
            packageName = game.packageName,
            gameName = game.displayName,
            steps = steps,
            adButtonCoords = normalizedAdCoords,
        )
        refreshMemory()
        return null
    }

    fun testSingleRouteStep(game: GameTarget, step: LocalRouteStep) {
        val app = getApplication<Application>()
        val service = AdAgentAccessibilityService.instance
        if (!AdAgentAccessibilityService.isServiceEnabled(app) || service == null) {
            _uiState.update {
                it.copy(snackbarMessage = "Activa el Servicio de Accesibilidad antes de probar este paso.")
            }
            return
        }
        val launched = service.testSingleRouteStep(game.packageName, game.displayName, step)
        val stepName = step.label.ifBlank { step.action.uppercase() }
        _uiState.update {
            it.copy(
                snackbarMessage = if (launched) {
                    "Probando \"$stepName\" en ${game.displayName} (0 tokens)…"
                } else {
                    "No se pudo abrir ${game.displayName} para probar el paso."
                }
            )
        }
    }

    fun deleteFixedUserRoute(game: GameTarget) {
        memoryManager.deleteFixedUserRoute(game.packageName)
        refreshMemory()
        _uiState.update {
            it.copy(snackbarMessage = "Ruta fija eliminada de ${game.displayName}")
        }
    }

    fun removeGame(game: GameTarget) {
        prefsManager.removeGame(game.packageName)
        _uiState.update {
            it.copy(
                config = prefsManager.loadConfig(),
                snackbarMessage = "Juego eliminado de la lista",
            )
        }
    }

    fun enableHourlyCycle() {
        prefsManager.saveApiKey(_uiState.value.apiKeyInput)
        val app = getApplication<Application>()
        val cfg = prefsManager.loadConfig()
        if (cfg.enabledGames.isEmpty()) {
            _uiState.update { it.copy(snackbarMessage = "Activa o agrega al menos un juego en la lista.") }
            return
        }
        val exact = HourlyAlarmReceiver.scheduleNextCycle(app, HourlyAlarmReceiver.INTERVAL_MINUTES)
        val updated = prefsManager.loadConfig()
        _uiState.update {
            it.copy(
                config = updated,
                canScheduleExactAlarm = HourlyAlarmReceiver.canScheduleExact(app),
                snackbarMessage = if (exact) {
                    "Alarma horaria programada cada 60 min"
                } else {
                    "Alarma programada (activa Alarma exacta para precisión)"
                },
            )
        }
    }

    fun stopHourlyCycle() {
        val app = getApplication<Application>()
        HourlyAlarmReceiver.cancelCycle(app)
        val stopIntent = Intent(app, CycleForegroundService::class.java).apply {
            action = CycleForegroundService.ACTION_STOP_CYCLE
        }
        runCatching { app.startService(stopIntent) }
        _uiState.update {
            it.copy(
                config = prefsManager.loadConfig(),
                snackbarMessage = "Ciclo detenido y alarma cancelada",
            )
        }
    }

    fun runSingleCycleNow() {
        prefsManager.saveApiKey(_uiState.value.apiKeyInput)
        val app = getApplication<Application>()
        val cfg = prefsManager.loadConfig()

        if (cfg.apiKey.isBlank()) {
            _uiState.update { it.copy(snackbarMessage = "Guarda tu Gemini API Key primero.") }
            return
        }
        if (cfg.enabledGames.isEmpty()) {
            _uiState.update { it.copy(snackbarMessage = "Activa o agrega al menos un juego en la lista.") }
            return
        }
        if (!AdAgentAccessibilityService.isServiceEnabled(app) || AdAgentAccessibilityService.instance == null) {
            _uiState.update {
                it.copy(snackbarMessage = "Activa el Servicio de Accesibilidad de AdAgent antes de ejecutar un ciclo.")
            }
            return
        }

        val intent = Intent(app, CycleForegroundService::class.java).apply {
            action = CycleForegroundService.ACTION_RUN_CYCLE
            putExtra(CycleForegroundService.EXTRA_SOURCE, "manual")
        }
        runCatching {
            ContextCompat.startForegroundService(app, intent)
            _uiState.update {
                it.copy(
                    config = cfg,
                    snackbarMessage = "Iniciando ciclo autónomo en primer plano…",
                )
            }
        }.onFailure { err ->
            _uiState.update {
                it.copy(snackbarMessage = "Error iniciando ciclo: ${err.localizedMessage}")
            }
        }
    }

    fun launchGame(packageName: String) {
        val cleanPkg = packageName.trim()
        if (cleanPkg.isEmpty()) return
        val app = getApplication<Application>()
        val intent = app.packageManager.getLaunchIntentForPackage(cleanPkg)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            app.startActivity(intent)
        } else {
            _uiState.update { it.copy(snackbarMessage = "No se encontró una app lanzable para $cleanPkg") }
        }
    }

    fun openAccessibilitySettings() {
        val app = getApplication<Application>()
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { app.startActivity(intent) }
    }

    fun openOverlaySettings() {
        val app = getApplication<Application>()
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${app.packageName}"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { app.startActivity(intent) }.onFailure {
            val fallback = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { app.startActivity(fallback) }
        }
    }

    fun clearAllHistoryAndOldRoutes() {
        CycleStateHolder.clearAuditHistory()
        memoryManager.clearMemory()
        prefsManager.clearAllSavedInstructionsAndLegacyKeys()
        refreshAll()
        _uiState.update {
            it.copy(snackbarMessage = "Historial de auditoría, rutas viejas y memoria borrados.")
        }
    }

    fun openExactAlarmSettings() {
        val app = getApplication<Application>()
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                data = Uri.parse("package:${app.packageName}")
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${app.packageName}")
            }
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { app.startActivity(intent) }
    }

    fun openBatteryOptimizationSettings() {
        val app = getApplication<Application>()
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${app.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { app.startActivity(intent) }.onFailure {
            val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { app.startActivity(fallback) }
        }
    }

    fun deletePattern(signature: String) {
        memoryManager.deletePattern(signature)
        refreshMemory()
    }

    fun clearAllMemory() {
        memoryManager.clearMemory()
        refreshMemory()
        _uiState.update { it.copy(snackbarMessage = "Memoria borrada correctamente") }
    }

    private fun loadInstalledApps() {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val pm = app.packageManager
            val queryIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(queryIntent, PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(queryIntent, 0)
            }

            val iconMap = HashMap<String, ImageBitmap>()
            val apps = resolved
                .mapNotNull { info ->
                    val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                    if (pkg == app.packageName) return@mapNotNull null
                    val label = info.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { pkg }
                    val iconBitmap = runCatching { drawableToImageBitmap(info.loadIcon(pm)) }.getOrNull()
                    if (iconBitmap != null) {
                        iconMap[pkg] = iconBitmap
                    }
                    LaunchableApp(label = label, packageName = pkg, icon = iconBitmap)
                }
                .distinctBy { it.packageName }
                .sortedBy { it.label.lowercase() }

            withContext(Dispatchers.Main) {
                _uiState.update { it.copy(installedApps = apps, appIcons = iconMap) }
            }
        }
    }

    private fun drawableToImageBitmap(drawable: Drawable, sizePx: Int = 96): ImageBitmap {
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(canvas)
        return bitmap.asImageBitmap()
    }

    private fun isIgnoringBatteryOptimizations(app: Application): Boolean {
        val pm = app.getSystemService(PowerManager::class.java) ?: return false
        return pm.isIgnoringBatteryOptimizations(app.packageName)
    }

    private fun hasNotificationPermission(app: Application): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                app,
                android.Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }
}
