package com.example.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class AdPattern(
    val adSignature: String,
    val successfulSteps: String,
    val trapsToAvoid: List<String>,
    val successCount: Int,
    val failCount: Int,
    val lastUpdated: String,
)

data class GameRouteMemory(
    val packageName: String,
    val gameName: String,
    val navigationSteps: String,
    val shopEntryCoords: String,
    val adButtonCoords: String,
    val successCount: Int,
    val lastUpdated: String,
)

class AdMemoryManager(context: Context) {

    private val memoryFile = File(context.applicationContext.filesDir, MEMORY_FILE_NAME)
    private val dateFormatter = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())

    @Synchronized
    fun getAllPatterns(): List<AdPattern> {
        val root = readRootObject()
        val array = root.optJSONArray(KEY_PATTERNS) ?: return emptyList()
        val result = ArrayList<AdPattern>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val signature = obj.optString(KEY_AD_SIGNATURE).trim()
            if (signature.isEmpty()) continue
            val trapsArray = obj.optJSONArray(KEY_TRAPS_TO_AVOID) ?: JSONArray()
            val traps = ArrayList<String>(trapsArray.length())
            for (t in 0 until trapsArray.length()) {
                val trap = trapsArray.optString(t).trim()
                if (trap.isNotEmpty()) traps.add(trap)
            }
            result.add(
                AdPattern(
                    adSignature = signature,
                    successfulSteps = obj.optString(KEY_SUCCESSFUL_STEPS),
                    trapsToAvoid = traps,
                    successCount = obj.optInt(KEY_SUCCESS_COUNT, 0),
                    failCount = obj.optInt(KEY_FAIL_COUNT, 0),
                    lastUpdated = obj.optString(KEY_LAST_UPDATED),
                )
            )
        }
        return result.sortedByDescending { it.successCount * 2 - it.failCount }
    }

    @Synchronized
    fun getAllGameRoutes(): List<GameRouteMemory> {
        val root = readRootObject()
        val array = root.optJSONArray(KEY_GAME_ROUTES) ?: return emptyList()
        val result = ArrayList<GameRouteMemory>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val pkg = obj.optString(KEY_PACKAGE_NAME).trim()
            if (pkg.isEmpty()) continue
            result.add(
                GameRouteMemory(
                    packageName = pkg,
                    gameName = obj.optString(KEY_GAME_NAME).ifBlank { pkg.substringAfterLast('.') },
                    navigationSteps = obj.optString(KEY_NAVIGATION_STEPS),
                    shopEntryCoords = obj.optString(KEY_SHOP_ENTRY_COORDS),
                    adButtonCoords = obj.optString(KEY_AD_BUTTON_COORDS),
                    successCount = obj.optInt(KEY_SUCCESS_COUNT, 0),
                    lastUpdated = obj.optString(KEY_LAST_UPDATED),
                )
            )
        }
        return result.sortedByDescending { it.successCount }
    }

    @Synchronized
    fun getGameRouteSummary(packageName: String): String {
        val cleanPkg = packageName.trim()
        val route = getAllGameRoutes().firstOrNull { it.packageName.equals(cleanPkg, ignoreCase = true) }
            ?: return "Sin ruta guardada aún para este juego."
        val shopPart = route.shopEntryCoords.ifBlank { "no registrado" }
        val adPart = route.adButtonCoords.ifBlank { "no registrado" }
        val stepsPart = route.navigationSteps.ifBlank { "sin pasos" }
        return "Ruta aprendida (${route.gameName}, ok=${route.successCount}): abrir_tienda=$shopPart | boton_anuncio=$adPart | secuencia=$stepsPart"
    }

    @Synchronized
    fun recordGameRoute(
        packageName: String,
        gameName: String,
        navigationSteps: String,
        shopEntryCoords: String = "",
        adButtonCoords: String = "",
    ) {
        val cleanPkg = packageName.trim()
        if (cleanPkg.isEmpty()) return
        val cleanName = gameName.trim().ifEmpty { cleanPkg.substringAfterLast('.') }
        val cleanSteps = navigationSteps.trim()
        val root = readRootObject()
        val routes = getAllGameRoutes().toMutableList()
        val now = dateFormatter.format(Date())

        val idx = routes.indexOfFirst { it.packageName.equals(cleanPkg, ignoreCase = true) }
        if (idx >= 0) {
            val existing = routes[idx]
            routes[idx] = existing.copy(
                gameName = cleanName,
                navigationSteps = cleanSteps.ifBlank { existing.navigationSteps },
                shopEntryCoords = shopEntryCoords.ifBlank { existing.shopEntryCoords },
                adButtonCoords = adButtonCoords.ifBlank { existing.adButtonCoords },
                successCount = existing.successCount + 1,
                lastUpdated = now,
            )
        } else {
            routes.add(
                GameRouteMemory(
                    packageName = cleanPkg,
                    gameName = cleanName,
                    navigationSteps = cleanSteps,
                    shopEntryCoords = shopEntryCoords,
                    adButtonCoords = adButtonCoords,
                    successCount = 1,
                    lastUpdated = now,
                )
            )
        }

        val limitedRoutes = routes
            .sortedWith(compareByDescending<GameRouteMemory> { it.successCount }.thenByDescending { it.lastUpdated })
            .take(MAX_GAME_ROUTES)
        root.put(KEY_GAME_ROUTES, encodeGameRoutes(limitedRoutes))
        writeRootObject(root)
    }

    @Synchronized
    fun deleteGameRoute(packageName: String) {
        val root = readRootObject()
        val filtered = getAllGameRoutes().filterNot { it.packageName.equals(packageName, ignoreCase = true) }
        root.put(KEY_GAME_ROUTES, encodeGameRoutes(filtered))
        writeRootObject(root)
    }

    @Synchronized
    fun getCompactSummary(): String {
        val patterns = getAllPatterns()
        if (patterns.isEmpty()) {
            return "Sin patrones previos guardados."
        }
        return patterns.joinToString(separator = "\n") { pattern ->
            val trapsText = if (pattern.trapsToAvoid.isEmpty()) {
                "ninguna"
            } else {
                pattern.trapsToAvoid.joinToString(", ")
            }
            val stepsText = pattern.successfulSteps.ifBlank { "sin pasos" }
            "- [${pattern.adSignature}] ok=${pattern.successCount} fail=${pattern.failCount} | pasos: $stepsText | evitar: $trapsText"
        }
    }

    @Synchronized
    fun recordSuccess(adSignature: String, stepDescription: String) {
        val cleanSig = normalizeSignature(adSignature)
        val cleanStep = stepDescription.trim()
        val patterns = getAllPatterns().toMutableList()
        val now = dateFormatter.format(Date())

        val idx = patterns.indexOfFirst { it.adSignature.equals(cleanSig, ignoreCase = true) }
        if (idx >= 0) {
            val existing = patterns[idx]
            val mergedSteps = when {
                cleanStep.isBlank() -> existing.successfulSteps
                existing.successfulSteps.isBlank() -> cleanStep
                existing.successfulSteps.contains(cleanStep) -> existing.successfulSteps
                else -> "${existing.successfulSteps} -> $cleanStep"
            }
            patterns[idx] = existing.copy(
                successfulSteps = mergedSteps,
                successCount = existing.successCount + 1,
                lastUpdated = now,
            )
        } else {
            patterns.add(
                AdPattern(
                    adSignature = cleanSig,
                    successfulSteps = cleanStep,
                    trapsToAvoid = emptyList(),
                    successCount = 1,
                    failCount = 0,
                    lastUpdated = now,
                )
            )
        }

        savePatterns(enforceLimit(patterns))
    }

    @Synchronized
    fun recordTrap(adSignature: String, trapCoordinateOrNote: String) {
        val cleanSig = normalizeSignature(adSignature)
        val cleanTrap = trapCoordinateOrNote.trim()
        val patterns = getAllPatterns().toMutableList()
        val now = dateFormatter.format(Date())

        val idx = patterns.indexOfFirst { it.adSignature.equals(cleanSig, ignoreCase = true) }
        if (idx >= 0) {
            val existing = patterns[idx]
            val updatedTraps = existing.trapsToAvoid.toMutableList()
            if (cleanTrap.isNotEmpty() && updatedTraps.none { it.equals(cleanTrap, ignoreCase = true) }) {
                updatedTraps.add(cleanTrap)
            }
            patterns[idx] = existing.copy(
                trapsToAvoid = updatedTraps.takeLast(MAX_TRAPS_PER_PATTERN),
                failCount = existing.failCount + 1,
                lastUpdated = now,
            )
        } else {
            patterns.add(
                AdPattern(
                    adSignature = cleanSig,
                    successfulSteps = "",
                    trapsToAvoid = if (cleanTrap.isNotEmpty()) listOf(cleanTrap) else emptyList(),
                    successCount = 0,
                    failCount = 1,
                    lastUpdated = now,
                )
            )
        }

        savePatterns(enforceLimit(patterns))
    }

    @Synchronized
    fun deletePattern(adSignature: String) {
        val filtered = getAllPatterns().filterNot { it.adSignature.equals(adSignature, ignoreCase = true) }
        savePatterns(filtered)
    }

    @Synchronized
    fun clearMemory() {
        val emptyRoot = JSONObject().apply {
            put(KEY_MAX_PATTERNS, MAX_PATTERNS)
            put(KEY_PATTERNS, JSONArray())
            put(KEY_GAME_ROUTES, JSONArray())
        }
        writeRootObject(emptyRoot)
    }

    @Synchronized
    fun getRawJson(): String {
        val root = readRootObject()
        return root.toString(2)
    }

    private fun enforceLimit(patterns: List<AdPattern>): List<AdPattern> {
        if (patterns.size <= MAX_PATTERNS) return patterns
        return patterns
            .sortedWith(
                compareByDescending<AdPattern> { it.successCount - it.failCount }
                    .thenByDescending { it.lastUpdated }
            )
            .take(MAX_PATTERNS)
    }

    private fun normalizeSignature(raw: String): String {
        val trimmed = raw.trim().replace(Regex("\\s+"), "_")
        return if (trimmed.isEmpty()) "anuncio_desconocido" else trimmed.take(48)
    }

    private fun readRootObject(): JSONObject {
        if (!memoryFile.exists()) {
            return JSONObject().apply {
                put(KEY_MAX_PATTERNS, MAX_PATTERNS)
                put(KEY_PATTERNS, JSONArray())
                put(KEY_GAME_ROUTES, JSONArray())
            }
        }
        return runCatching {
            val text = memoryFile.readText(Charsets.UTF_8)
            if (text.isBlank()) JSONObject() else JSONObject(text)
        }.getOrElse {
            JSONObject()
        }.apply {
            if (!has(KEY_MAX_PATTERNS)) put(KEY_MAX_PATTERNS, MAX_PATTERNS)
            if (!has(KEY_PATTERNS)) put(KEY_PATTERNS, JSONArray())
            if (!has(KEY_GAME_ROUTES)) put(KEY_GAME_ROUTES, JSONArray())
        }
    }

    private fun savePatterns(patterns: List<AdPattern>) {
        val root = readRootObject()
        val array = JSONArray()
        for (pattern in patterns) {
            val obj = JSONObject().apply {
                put(KEY_AD_SIGNATURE, pattern.adSignature)
                put(KEY_SUCCESSFUL_STEPS, pattern.successfulSteps)
                put(KEY_TRAPS_TO_AVOID, JSONArray(pattern.trapsToAvoid))
                put(KEY_SUCCESS_COUNT, pattern.successCount)
                put(KEY_FAIL_COUNT, pattern.failCount)
                put(KEY_LAST_UPDATED, pattern.lastUpdated)
            }
            array.put(obj)
        }
        root.put(KEY_MAX_PATTERNS, MAX_PATTERNS)
        root.put(KEY_PATTERNS, array)
        writeRootObject(root)
    }

    private fun encodeGameRoutes(routes: List<GameRouteMemory>): JSONArray {
        val array = JSONArray()
        for (route in routes) {
            val obj = JSONObject().apply {
                put(KEY_PACKAGE_NAME, route.packageName)
                put(KEY_GAME_NAME, route.gameName)
                put(KEY_NAVIGATION_STEPS, route.navigationSteps)
                put(KEY_SHOP_ENTRY_COORDS, route.shopEntryCoords)
                put(KEY_AD_BUTTON_COORDS, route.adButtonCoords)
                put(KEY_SUCCESS_COUNT, route.successCount)
                put(KEY_LAST_UPDATED, route.lastUpdated)
            }
            array.put(obj)
        }
        return array
    }

    private fun writeRootObject(root: JSONObject) {
        val tempFile = File(memoryFile.parentFile, "$MEMORY_FILE_NAME.tmp")
        tempFile.writeText(root.toString(2), Charsets.UTF_8)
        if (!tempFile.renameTo(memoryFile)) {
            memoryFile.writeText(root.toString(2), Charsets.UTF_8)
            tempFile.delete()
        }
    }

    companion object {
        const val MEMORY_FILE_NAME = "ads_memory.json"
        const val MAX_PATTERNS = 25
        private const val MAX_GAME_ROUTES = 20
        private const val MAX_TRAPS_PER_PATTERN = 12
        private const val KEY_MAX_PATTERNS = "max_patterns"
        private const val KEY_PATTERNS = "patterns"
        private const val KEY_GAME_ROUTES = "game_routes"
        private const val KEY_AD_SIGNATURE = "ad_signature"
        private const val KEY_SUCCESSFUL_STEPS = "successful_steps"
        private const val KEY_TRAPS_TO_AVOID = "traps_to_avoid"
        private const val KEY_SUCCESS_COUNT = "success_count"
        private const val KEY_FAIL_COUNT = "fail_count"
        private const val KEY_LAST_UPDATED = "last_updated"
        private const val KEY_PACKAGE_NAME = "package_name"
        private const val KEY_GAME_NAME = "game_name"
        private const val KEY_NAVIGATION_STEPS = "navigation_steps"
        private const val KEY_SHOP_ENTRY_COORDS = "shop_entry_coords"
        private const val KEY_AD_BUTTON_COORDS = "ad_button_coords"
    }
}
