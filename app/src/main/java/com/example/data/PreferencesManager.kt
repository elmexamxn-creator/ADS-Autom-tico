package com.example.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

data class GameTarget(
    val packageName: String,
    val displayName: String,
    val enabled: Boolean = true,
    val instructions: String = "",
    val repeatCount: Int = 1,
    val defaultDelayMs: Long = 1_500L,
)

data class AgentConfig(
    val apiKey: String = "",
    val modelName: String = PreferencesManager.DEFAULT_MODEL_NAME,
    val games: List<GameTarget> = emptyList(),
    val cycleEnabled: Boolean = false,
    val nextAlarmEpochMs: Long = 0L,
    val lastCycleEpochMs: Long = 0L,
    val totalCyclesCompleted: Int = 0,
) {
    val enabledGames: List<GameTarget>
        get() = games.filter { it.enabled && it.packageName.isNotBlank() }
}

class PreferencesManager(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadConfig(): AgentConfig = AgentConfig(
        apiKey = prefs.getString(KEY_API_KEY, "") ?: "",
        modelName = loadModelName(),
        games = loadGames(),
        cycleEnabled = prefs.getBoolean(KEY_CYCLE_ENABLED, false),
        nextAlarmEpochMs = prefs.getLong(KEY_NEXT_ALARM_MS, 0L),
        lastCycleEpochMs = prefs.getLong(KEY_LAST_CYCLE_MS, 0L),
        totalCyclesCompleted = prefs.getInt(KEY_TOTAL_CYCLES, 0),
    )

    fun saveApiKey(apiKey: String) {
        prefs.edit().putString(KEY_API_KEY, apiKey.trim()).apply()
    }

    fun loadModelName(): String {
        val stored = prefs.getString(KEY_MODEL_NAME, null)?.trim().orEmpty()
        return if (stored.isEmpty() || stored == "gemini-2.5-flash-lite") {
            DEFAULT_MODEL_NAME
        } else {
            stored
        }
    }

    fun saveModelName(modelName: String) {
        val clean = modelName.trim().ifEmpty { DEFAULT_MODEL_NAME }
        prefs.edit().putString(KEY_MODEL_NAME, clean).apply()
    }

    fun loadGames(): List<GameTarget> {
        val raw = prefs.getString(KEY_GAMES_JSON, null)
        if (raw.isNullOrBlank()) {
            val migrated = buildList {
                val g1 = prefs.getString(LEGACY_KEY_GAME_1, "").orEmpty().trim()
                val g2 = prefs.getString(LEGACY_KEY_GAME_2, "").orEmpty().trim()
                if (g1.isNotEmpty()) add(GameTarget(g1, g1.substringAfterLast('.'), true))
                if (g2.isNotEmpty() && !g2.equals(g1, ignoreCase = true)) {
                    add(GameTarget(g2, g2.substringAfterLast('.'), true))
                }
            }
            if (migrated.isNotEmpty()) {
                saveGames(migrated)
            }
            return migrated
        }

        return runCatching {
            val array = JSONArray(raw)
            buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val pkg = obj.optString(FIELD_PACKAGE).trim()
                    if (pkg.isEmpty()) continue
                    val name = obj.optString(FIELD_NAME).trim().ifEmpty { pkg.substringAfterLast('.') }
                    val enabled = obj.optBoolean(FIELD_ENABLED, true)
                    val instructions = obj.optString(FIELD_INSTRUCTIONS, "").trim()
                    val repeatCount = obj.optInt(FIELD_REPEAT_COUNT, 1).coerceIn(1, 50)
                    val defaultDelayMs = obj.optLong(FIELD_DEFAULT_DELAY_MS, 1_500L).coerceIn(200L, 60_000L)
                    add(
                        GameTarget(
                            packageName = pkg,
                            displayName = name,
                            enabled = enabled,
                            instructions = instructions,
                            repeatCount = repeatCount,
                            defaultDelayMs = defaultDelayMs,
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveGames(games: List<GameTarget>) {
        val array = JSONArray()
        for (game in games) {
            val obj = JSONObject().apply {
                put(FIELD_PACKAGE, game.packageName.trim())
                put(FIELD_NAME, game.displayName.trim().ifEmpty { game.packageName.substringAfterLast('.') })
                put(FIELD_ENABLED, game.enabled)
                put(FIELD_INSTRUCTIONS, game.instructions.trim())
                put(FIELD_REPEAT_COUNT, game.repeatCount.coerceIn(1, 50))
                put(FIELD_DEFAULT_DELAY_MS, game.defaultDelayMs.coerceIn(200L, 60_000L))
            }
            array.put(obj)
        }
        prefs.edit().putString(KEY_GAMES_JSON, array.toString()).apply()
    }

    fun addGame(packageName: String, displayName: String, instructions: String = ""): Boolean {
        val cleanPkg = packageName.trim()
        if (cleanPkg.isEmpty()) return false
        val current = loadGames().toMutableList()
        if (current.any { it.packageName.equals(cleanPkg, ignoreCase = true) }) {
            return false
        }
        val cleanName = displayName.trim().ifEmpty { cleanPkg.substringAfterLast('.') }
        current.add(
            GameTarget(
                packageName = cleanPkg,
                displayName = cleanName,
                enabled = true,
                instructions = instructions.trim(),
            )
        )
        saveGames(current)
        return true
    }

    fun toggleGame(packageName: String, enabled: Boolean) {
        val updated = loadGames().map { game ->
            if (game.packageName.equals(packageName, ignoreCase = true)) {
                game.copy(enabled = enabled)
            } else {
                game
            }
        }
        saveGames(updated)
    }

    fun updateGameInstructions(packageName: String, instructions: String) {
        val updated = loadGames().map { game ->
            if (game.packageName.equals(packageName, ignoreCase = true)) {
                game.copy(instructions = instructions.trim())
            } else {
                game
            }
        }
        saveGames(updated)
    }

    fun updateGameProfileSettings(
        packageName: String,
        repeatCount: Int,
        defaultDelayMs: Long,
        instructions: String,
    ) {
        val updated = loadGames().map { game ->
            if (game.packageName.equals(packageName, ignoreCase = true)) {
                game.copy(
                    repeatCount = repeatCount.coerceIn(1, 50),
                    defaultDelayMs = defaultDelayMs.coerceIn(200L, 60_000L),
                    instructions = instructions.trim(),
                )
            } else {
                game
            }
        }
        saveGames(updated)
    }

    fun removeGame(packageName: String) {
        val updated = loadGames().filterNot { it.packageName.equals(packageName, ignoreCase = true) }
        saveGames(updated)
    }

    fun setCycleSchedule(enabled: Boolean, nextAlarmEpochMs: Long) {
        prefs.edit()
            .putBoolean(KEY_CYCLE_ENABLED, enabled)
            .putLong(KEY_NEXT_ALARM_MS, nextAlarmEpochMs)
            .apply()
    }

    fun recordCycleCompleted(epochMs: Long = System.currentTimeMillis()): Int {
        val updatedCount = prefs.getInt(KEY_TOTAL_CYCLES, 0) + 1
        prefs.edit()
            .putLong(KEY_LAST_CYCLE_MS, epochMs)
            .putInt(KEY_TOTAL_CYCLES, updatedCount)
            .apply()
        return updatedCount
    }

    /**
     * Limpia reglas antiguas y claves legadas en SharedPreferences conservando API Key, modelo y lista de juegos.
     */
    fun clearAllSavedInstructionsAndLegacyKeys() {
        val cleanedGames = loadGames().map { it.copy(instructions = "") }
        saveGames(cleanedGames)
        prefs.edit()
            .remove(LEGACY_KEY_GAME_1)
            .remove(LEGACY_KEY_GAME_2)
            .apply()
    }

    companion object {
        const val DEFAULT_MODEL_NAME = "gemini-3.5-flash-lite"
        val MILLION_LORDS_PRESET_RULES = """
            - Pantalla de Carga: si ves "Million Victories" o "Synchronizing game and player Data...", devuelve "screen_state": "loading" y "action": "wait".
            - Ventana de Evento (ej. "Frost Festivities"): ciérrala tocando únicamente la X roja arriba a la derecha (x=965, y=75) o con "action": "back".
            - "Recompensas diarias" (Calendario): PROHIBIDO tocar casillas. Usa "action": "back" o toca el margen inferior vacío (x=500, y=965).
            - "Bonificación de reclutador": PROHIBIDO tocar el botón verde "Reclamar". Usa "action": "back" o toca fuera del cuadro morado (x=100, y=500).
            - Mapa Principal: PROHIBIDO tocar el avatar/perfil (x < 125, y < 235). Toca únicamente el "+" verde junto a los zafiros (x=144, y=270), pestaña "Zafiros" (x=760, y=65) o swipe (850,500 -> 150,500).
            - Inventario/Equipamiento: devuelve "screen_state": "forbidden_screen" sin tocar nada.
            - Modal oscuro de premio ("10 zafiros"): toca (500, 500), espera 3s y verifica tienda limpia con nuevo saldo o cooldown.
        """.trimIndent()

        private const val PREFS_NAME = "ad_agent_prefs"
        private const val KEY_API_KEY = "api_key"
        private const val KEY_MODEL_NAME = "gemini_model_name"
        private const val KEY_GAMES_JSON = "games_list_json"
        private const val LEGACY_KEY_GAME_1 = "game_1_package"
        private const val LEGACY_KEY_GAME_2 = "game_2_package"
        private const val KEY_CYCLE_ENABLED = "cycle_enabled"
        private const val KEY_NEXT_ALARM_MS = "next_alarm_epoch_ms"
        private const val KEY_LAST_CYCLE_MS = "last_cycle_epoch_ms"
        private const val KEY_TOTAL_CYCLES = "total_cycles_completed"
        private const val FIELD_PACKAGE = "package_name"
        private const val FIELD_NAME = "display_name"
        private const val FIELD_ENABLED = "enabled"
        private const val FIELD_INSTRUCTIONS = "instructions"
        private const val FIELD_REPEAT_COUNT = "repeat_count"
        private const val FIELD_DEFAULT_DELAY_MS = "default_delay_ms"
    }
}
