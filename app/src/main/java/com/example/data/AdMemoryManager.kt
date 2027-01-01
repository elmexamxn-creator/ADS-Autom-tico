package com.example.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class LocalRouteStep(
    val action: String,
    val x: Int = 0,
    val y: Int = 0,
    val x2: Int = 0,
    val y2: Int = 0,
    val delayMs: Long = 2_000L,
)

data class AdPattern(
    val adSignature: String,
    val successfulSteps: String,
    val localCloseSteps: List<LocalRouteStep> = emptyList(),
    val trapsToAvoid: List<String>,
    val successCount: Int,
    val failCount: Int,
    val lastUpdated: String,
)

data class LocalNavigationPlan(
    val preShopSteps: List<LocalRouteStep>,
    val adButtonTap: LocalRouteStep?,
)

data class GameRouteMemory(
    val packageName: String,
    val gameName: String,
    val navigationSteps: String,
    val localRouteSteps: List<LocalRouteStep> = emptyList(),
    val adButtonTap: LocalRouteStep? = null,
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
            val closeSteps = decodeRouteSteps(obj.optJSONArray(KEY_LOCAL_CLOSE_STEPS))
            result.add(
                AdPattern(
                    adSignature = signature,
                    successfulSteps = obj.optString(KEY_SUCCESSFUL_STEPS),
                    localCloseSteps = closeSteps,
                    trapsToAvoid = traps,
                    successCount = obj.optInt(KEY_SUCCESS_COUNT, 0),
                    failCount = obj.optInt(KEY_FAIL_COUNT, 0),
                    lastUpdated = obj.optString(KEY_LAST_UPDATED),
                )
            )
        }
        return result.sortedWith(
            compareByDescending<AdPattern> { it.successCount }
                .thenByDescending { it.lastUpdated }
                .thenBy { it.failCount }
        )
    }

    /**
     * Devuelve el patrón exitoso con mayor success_count que tenga pasos locales de cierre.
     */
    @Synchronized
    fun getBestAdPattern(): AdPattern? {
        return getAllPatterns().firstOrNull { pattern ->
            pattern.successCount > 0 && pattern.localCloseSteps.isNotEmpty()
        }
    }

    @Synchronized
    fun getTrustedAdPattern(adSignature: String): AdPattern? {
        val cleanSig = normalizeSignature(adSignature)
        return getAllPatterns().firstOrNull { pattern ->
            (pattern.adSignature.equals(cleanSig, ignoreCase = true) ||
                pattern.adSignature.equals(adSignature.trim(), ignoreCase = true)) &&
                pattern.successCount >= TRUSTED_SUCCESS_THRESHOLD &&
                pattern.localCloseSteps.isNotEmpty()
        }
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
                    localRouteSteps = decodeRouteSteps(obj.optJSONArray(KEY_LOCAL_ROUTE_STEPS)),
                    adButtonTap = decodeSingleStep(obj.optJSONObject(KEY_AD_BUTTON_TAP)),
                    shopEntryCoords = obj.optString(KEY_SHOP_ENTRY_COORDS),
                    adButtonCoords = obj.optString(KEY_AD_BUTTON_COORDS),
                    successCount = obj.optInt(KEY_SUCCESS_COUNT, 0),
                    lastUpdated = obj.optString(KEY_LAST_UPDATED),
                )
            )
        }
        return result.sortedWith(
            compareByDescending<GameRouteMemory> { it.successCount }
                .thenByDescending { it.lastUpdated }
        )
    }

    @Synchronized
    fun getGameRoute(packageName: String): GameRouteMemory? {
        val cleanPkg = packageName.trim()
        return getAllGameRoutes().firstOrNull { it.packageName.equals(cleanPkg, ignoreCase = true) }
    }

    @Synchronized
    fun getLocalRouteSteps(packageName: String): List<LocalRouteStep> {
        return getGameRoute(packageName)?.localRouteSteps.orEmpty()
    }

    /**
     * Separa los pasos previos (llegar hasta la tienda limpia) del toque final "Ver anuncio"
     * para poder leer initialBalance con Gemini justo antes de lanzar el anuncio.
     */
    @Synchronized
    fun getLocalNavigationPlan(packageName: String): LocalNavigationPlan? {
        val route = getGameRoute(packageName) ?: return null
        val steps = route.localRouteSteps
        val explicitAdTap = route.adButtonTap
        if (explicitAdTap != null) {
            return if (steps.isNotEmpty() || explicitAdTap.action == "tap") {
                LocalNavigationPlan(preShopSteps = steps, adButtonTap = explicitAdTap)
            } else {
                null
            }
        }

        if (steps.isEmpty()) return null
        // Compatibilidad con rutas guardadas antes de separar ad_button_tap
        val last = steps.last()
        return if (last.action == "tap") {
            LocalNavigationPlan(
                preShopSteps = steps.dropLast(1),
                adButtonTap = last,
            )
        } else {
            val parsedCoords = parseCoords(route.adButtonCoords)
            LocalNavigationPlan(
                preShopSteps = steps,
                adButtonTap = parsedCoords?.let { (x, y) ->
                    LocalRouteStep(action = "tap", x = x, y = y, delayMs = 3_200L)
                },
            )
        }
    }

    @Synchronized
    fun clearLocalRoute(packageName: String) {
        val cleanPkg = packageName.trim()
        val root = readRootObject()
        val routes = getAllGameRoutes().map { route ->
            if (route.packageName.equals(cleanPkg, ignoreCase = true)) {
                route.copy(localRouteSteps = emptyList(), adButtonTap = null)
            } else {
                route
            }
        }
        root.put(KEY_GAME_ROUTES, encodeGameRoutes(routes))
        writeRootObject(root)
    }

    @Synchronized
    fun getGameRouteSummary(packageName: String): String {
        val route = getGameRoute(packageName)
            ?: return "Sin ruta guardada aún para este juego."
        val shopPart = route.shopEntryCoords.ifBlank { "no registrado" }
        val adPart = route.adButtonCoords.ifBlank {
            route.adButtonTap?.let { "(${it.x},${it.y})" } ?: "no registrado"
        }
        val stepsPart = route.navigationSteps.ifBlank { "sin pasos" }
        return "Ruta aprendida (${route.gameName}, ok=${route.successCount}): abrir_tienda=$shopPart | boton_anuncio=$adPart | pasos_previos=${route.localRouteSteps.size} | secuencia=$stepsPart"
    }

    @Synchronized
    fun recordGameRoute(
        packageName: String,
        gameName: String,
        navigationSteps: String,
        localRouteSteps: List<LocalRouteStep> = emptyList(),
        adButtonTap: LocalRouteStep? = null,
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

        val cleanLocalSteps = stripTrailingAdButtonTap(
            steps = localRouteSteps,
            adButtonTap = adButtonTap,
            adButtonCoords = adButtonCoords,
        )

        val idx = routes.indexOfFirst { it.packageName.equals(cleanPkg, ignoreCase = true) }
        if (idx >= 0) {
            val existing = routes[idx]
            routes[idx] = existing.copy(
                gameName = cleanName,
                navigationSteps = cleanSteps.ifBlank { existing.navigationSteps },
                localRouteSteps = if (cleanLocalSteps.isNotEmpty()) cleanLocalSteps else existing.localRouteSteps,
                adButtonTap = adButtonTap ?: existing.adButtonTap,
                shopEntryCoords = shopEntryCoords.ifBlank { existing.shopEntryCoords },
                adButtonCoords = adButtonCoords.ifBlank {
                    adButtonTap?.let { "(${it.x},${it.y})" } ?: existing.adButtonCoords
                },
                successCount = existing.successCount + 1,
                lastUpdated = now,
            )
        } else {
            routes.add(
                GameRouteMemory(
                    packageName = cleanPkg,
                    gameName = cleanName,
                    navigationSteps = cleanSteps,
                    localRouteSteps = cleanLocalSteps,
                    adButtonTap = adButtonTap,
                    shopEntryCoords = shopEntryCoords,
                    adButtonCoords = adButtonCoords.ifBlank {
                        adButtonTap?.let { "(${it.x},${it.y})" }.orEmpty()
                    },
                    successCount = 1,
                    lastUpdated = now,
                )
            )
        }

        val sortedRoutes = routes.sortedWith(
            compareByDescending<GameRouteMemory> { it.successCount }.thenByDescending { it.lastUpdated }
        )
        root.put(KEY_GAME_ROUTES, encodeGameRoutes(sortedRoutes))
        writeRootObject(root)
    }

    private fun stripTrailingAdButtonTap(
        steps: List<LocalRouteStep>,
        adButtonTap: LocalRouteStep?,
        adButtonCoords: String,
    ): List<LocalRouteStep> {
        if (steps.isEmpty()) return emptyList()
        val target = adButtonTap?.let { it.x to it.y } ?: parseCoords(adButtonCoords) ?: return steps
        val mutable = steps.toMutableList()
        // Elimina únicamente si el último paso coincide con el toque que abre el anuncio ("Ver anuncio")
        while (mutable.isNotEmpty()) {
            val last = mutable.last()
            if (last.action == "tap" && last.x == target.first && last.y == target.second) {
                mutable.removeAt(mutable.lastIndex)
            } else {
                break
            }
        }
        return mutable
    }

    @Synchronized
    fun deleteGameRoute(packageName: String) {
        val root = readRootObject()
        val filtered = getAllGameRoutes().filterNot { it.packageName.equals(packageName, ignoreCase = true) }
        root.put(KEY_GAME_ROUTES, encodeGameRoutes(filtered))
        writeRootObject(root)
    }

    /**
     * Envía únicamente los 10 patrones más frecuentes para no gastar tokens innecesarios.
     */
    @Synchronized
    fun getCompactSummary(maxPatterns: Int = MAX_SUMMARY_PATTERNS): String {
        val patterns = getAllPatterns().take(maxPatterns.coerceAtLeast(1))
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
    fun incrementPatternSuccess(adSignature: String) {
        val cleanSig = normalizeSignature(adSignature)
        val patterns = getAllPatterns().toMutableList()
        val idx = patterns.indexOfFirst {
            it.adSignature.equals(cleanSig, ignoreCase = true) ||
                it.adSignature.equals(adSignature.trim(), ignoreCase = true)
        }
        if (idx < 0) return
        val existing = patterns[idx]
        patterns[idx] = existing.copy(
            successCount = existing.successCount + 1,
            lastUpdated = dateFormatter.format(Date()),
        )
        savePatterns(patterns)
    }

    @Synchronized
    fun recordSuccess(
        adSignature: String,
        stepDescription: String,
        localCloseSteps: List<LocalRouteStep> = emptyList(),
    ) {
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
                localCloseSteps = if (localCloseSteps.isNotEmpty()) localCloseSteps else existing.localCloseSteps,
                successCount = existing.successCount + 1,
                lastUpdated = now,
            )
        } else {
            patterns.add(
                AdPattern(
                    adSignature = cleanSig,
                    successfulSteps = cleanStep,
                    localCloseSteps = localCloseSteps,
                    trapsToAvoid = emptyList(),
                    successCount = 1,
                    failCount = 0,
                    lastUpdated = now,
                )
            )
        }

        // Memoria ilimitada: guarda todos los patrones sin truncar
        savePatterns(patterns)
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
                    localCloseSteps = emptyList(),
                    trapsToAvoid = if (cleanTrap.isNotEmpty()) listOf(cleanTrap) else emptyList(),
                    successCount = 0,
                    failCount = 1,
                    lastUpdated = now,
                )
            )
        }

        savePatterns(patterns)
    }

    @Synchronized
    fun deletePattern(adSignature: String) {
        val filtered = getAllPatterns().filterNot { it.adSignature.equals(adSignature, ignoreCase = true) }
        savePatterns(filtered)
    }

    @Synchronized
    fun clearMemory() {
        val emptyRoot = JSONObject().apply {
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

    private fun parseCoords(raw: String): Pair<Int, Int>? {
        val match = Regex("""\(\s*(\d+)\s*,\s*(\d+)\s*\)""").find(raw) ?: return null
        val x = match.groupValues[1].toIntOrNull()?.coerceIn(0, 1000) ?: return null
        val y = match.groupValues[2].toIntOrNull()?.coerceIn(0, 1000) ?: return null
        return x to y
    }

    private fun normalizeSignature(raw: String): String {
        val trimmed = raw.trim().replace(Regex("\\s+"), "_")
        return if (trimmed.isEmpty()) "anuncio_desconocido" else trimmed.take(48)
    }

    private fun readRootObject(): JSONObject {
        if (!memoryFile.exists()) {
            return JSONObject().apply {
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
            if (has(KEY_LEGACY_MAX_PATTERNS)) remove(KEY_LEGACY_MAX_PATTERNS)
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
                put(KEY_LOCAL_CLOSE_STEPS, encodeRouteSteps(pattern.localCloseSteps))
                put(KEY_TRAPS_TO_AVOID, JSONArray(pattern.trapsToAvoid))
                put(KEY_SUCCESS_COUNT, pattern.successCount)
                put(KEY_FAIL_COUNT, pattern.failCount)
                put(KEY_LAST_UPDATED, pattern.lastUpdated)
            }
            array.put(obj)
        }
        root.remove(KEY_LEGACY_MAX_PATTERNS)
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
                put(KEY_LOCAL_ROUTE_STEPS, encodeRouteSteps(route.localRouteSteps))
                if (route.adButtonTap != null) {
                    put(KEY_AD_BUTTON_TAP, encodeSingleStep(route.adButtonTap))
                }
                put(KEY_SHOP_ENTRY_COORDS, route.shopEntryCoords)
                put(KEY_AD_BUTTON_COORDS, route.adButtonCoords)
                put(KEY_SUCCESS_COUNT, route.successCount)
                put(KEY_LAST_UPDATED, route.lastUpdated)
            }
            array.put(obj)
        }
        return array
    }

    private fun encodeSingleStep(step: LocalRouteStep): JSONObject = JSONObject().apply {
        put("action", step.action)
        put("x", step.x)
        put("y", step.y)
        if (step.action == "swipe") {
            put("x2", step.x2)
            put("y2", step.y2)
        }
        put("delay_ms", step.delayMs)
    }

    private fun decodeSingleStep(obj: JSONObject?): LocalRouteStep? {
        if (obj == null) return null
        val action = obj.optString("action").trim().lowercase()
        if (action.isEmpty()) return null
        return LocalRouteStep(
            action = action,
            x = obj.optInt("x", 0).coerceIn(0, 1000),
            y = obj.optInt("y", 0).coerceIn(0, 1000),
            x2 = obj.optInt("x2", 0).coerceIn(0, 1000),
            y2 = obj.optInt("y2", 0).coerceIn(0, 1000),
            delayMs = obj.optLong("delay_ms", 2_000L).coerceIn(400L, 45_000L),
        )
    }

    private fun encodeRouteSteps(steps: List<LocalRouteStep>): JSONArray {
        val array = JSONArray()
        for (step in steps) {
            array.put(encodeSingleStep(step))
        }
        return array
    }

    private fun decodeRouteSteps(array: JSONArray?): List<LocalRouteStep> {
        if (array == null) return emptyList()
        val result = ArrayList<LocalRouteStep>(array.length())
        for (i in 0 until array.length()) {
            decodeSingleStep(array.optJSONObject(i))?.let { result.add(it) }
        }
        return result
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
        const val MAX_SUMMARY_PATTERNS = 10
        const val TRUSTED_SUCCESS_THRESHOLD = 1
        private const val MAX_TRAPS_PER_PATTERN = 12
        private const val KEY_LEGACY_MAX_PATTERNS = "max_patterns"
        private const val KEY_PATTERNS = "patterns"
        private const val KEY_GAME_ROUTES = "game_routes"
        private const val KEY_AD_SIGNATURE = "ad_signature"
        private const val KEY_SUCCESSFUL_STEPS = "successful_steps"
        private const val KEY_LOCAL_CLOSE_STEPS = "local_close_steps"
        private const val KEY_TRAPS_TO_AVOID = "traps_to_avoid"
        private const val KEY_SUCCESS_COUNT = "success_count"
        private const val KEY_FAIL_COUNT = "fail_count"
        private const val KEY_LAST_UPDATED = "last_updated"
        private const val KEY_PACKAGE_NAME = "package_name"
        private const val KEY_GAME_NAME = "game_name"
        private const val KEY_NAVIGATION_STEPS = "navigation_steps"
        private const val KEY_LOCAL_ROUTE_STEPS = "local_route_steps"
        private const val KEY_AD_BUTTON_TAP = "ad_button_tap"
        private const val KEY_SHOP_ENTRY_COORDS = "shop_entry_coords"
        private const val KEY_AD_BUTTON_COORDS = "ad_button_coords"
    }
}
