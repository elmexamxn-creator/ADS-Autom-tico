package com.example.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.FiberManualRecord
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.ImageSearch
import androidx.compose.material.icons.outlined.LayersClear
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material.icons.outlined.Swipe
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.AdMemoryManager
import com.example.data.GameTarget
import com.example.data.LocalRouteStep
import com.example.ui.theme.JetBrainsMonoFontFamily
import kotlin.math.roundToInt

@Composable
internal fun ScriptStepConfigDialog(
    step: LocalRouteStep,
    loadTemplateBitmap: (String) -> Bitmap?,
    onRequestPickApp: () -> Unit = {},
    onSave: (LocalRouteStep) -> Unit,
    onDismiss: () -> Unit,
) {
    var label by remember(step) { mutableStateOf(step.label) }
    var xText by remember(step) { mutableStateOf(step.x.toString()) }
    var yText by remember(step) { mutableStateOf(step.y.toString()) }
    var x2Text by remember(step) { mutableStateOf(step.x2.toString()) }
    var y2Text by remember(step) { mutableStateOf(step.y2.toString()) }
    var queryText by remember(step) { mutableStateOf(step.queryText) }
    var pathPointsText by remember(step) { mutableStateOf(step.pathPoints) }
    var pathDurationSecText by remember(step) {
        val sec = step.durationMs / 1000.0
        mutableStateOf(if (sec % 1.0 == 0.0) sec.toInt().toString() else sec.toString())
    }
    var delaySecText by remember(step) {
        val sec = step.delayMs / 1000.0
        mutableStateOf(if (sec % 1.0 == 0.0) sec.toInt().toString() else sec.toString())
    }
    var similarity by remember(step) {
        mutableFloatStateOf(
            step.similarityPercent.coerceIn(
                LocalRouteStep.MIN_SIMILARITY_PERCENT,
                LocalRouteStep.MAX_SIMILARITY_PERCENT,
            ).toFloat()
        )
    }
    var optionalSkip by remember(step) { mutableStateOf(step.optionalSkip) }

    val preview = remember(step.imagePath) {
        if (step.action == "find_image" && step.imagePath.isNotBlank()) {
            loadTemplateBitmap(step.imagePath)?.asImageBitmap()
        } else {
            null
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.step_config_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.step_label_input)) },
                    modifier = Modifier.fillMaxWidth(),
                )

                if (step.action == "find_image") {
                    if (preview != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.background)
                                .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                                .padding(10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                bitmap = preview,
                                contentDescription = stringResource(R.string.cd_step_thumbnail),
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.height(72.dp),
                            )
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.similarity_label),
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text = "${similarity.roundToInt()}%",
                                style = MaterialTheme.typography.titleSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Slider(
                            value = similarity,
                            onValueChange = { similarity = it },
                            valueRange = LocalRouteStep.MIN_SIMILARITY_PERCENT.toFloat()..LocalRouteStep.MAX_SIMILARITY_PERCENT.toFloat(),
                            modifier = Modifier.testTag("similarity_slider"),
                        )
                    }
                }

                if (step.action == "find_text") {
                    OutlinedTextField(
                        value = queryText,
                        onValueChange = { queryText = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.ocr_query_label)) },
                        placeholder = { Text(stringResource(R.string.ocr_query_hint)) },
                        supportingText = { Text(stringResource(R.string.ocr_offline_helper)) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ocr_query_input"),
                    )
                }

                if (step.action == "paste_text") {
                    OutlinedTextField(
                        value = queryText,
                        onValueChange = { queryText = it },
                        singleLine = false,
                        maxLines = 3,
                        label = { Text(stringResource(R.string.paste_text_label)) },
                        placeholder = { Text(stringResource(R.string.paste_text_hint)) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("paste_text_input"),
                    )
                }

                if (step.action == "copy_text") {
                    OutlinedTextField(
                        value = queryText,
                        onValueChange = { queryText = it },
                        singleLine = false,
                        maxLines = 3,
                        label = { Text(stringResource(R.string.copy_text_label)) },
                        placeholder = { Text(stringResource(R.string.copy_text_hint)) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("copy_text_input"),
                    )
                }

                if (step.action == "find_image" || step.action == "find_text") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(R.string.missing_behavior_label),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { optionalSkip = true }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = optionalSkip,
                                onClick = { optionalSkip = true },
                                modifier = Modifier.testTag("behavior_optional_radio"),
                            )
                            Text(
                                text = stringResource(R.string.behavior_optional_3s),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { optionalSkip = false }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = !optionalSkip,
                                onClick = { optionalSkip = false },
                                modifier = Modifier.testTag("behavior_required_radio"),
                            )
                            Text(
                                text = stringResource(R.string.behavior_required_15s),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }

                if (step.action == "path") {
                    val parsedPoints = remember(pathPointsText) {
                        AdMemoryManager.parsePathPoints(pathPointsText)
                    }
                    Text(
                        text = stringResource(R.string.path_pad_label),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    val limeColor = MaterialTheme.colorScheme.primary
                    val gridColor = MaterialTheme.colorScheme.outlineVariant
                    val bgColor = MaterialTheme.colorScheme.background
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(164.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(bgColor)
                            .border(1.5.dp, limeColor.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                            .pointerInput(pathPointsText) {
                                detectTapGestures { offset ->
                                    val nx = ((offset.x / size.width.coerceAtLeast(1)) * 1000f)
                                        .roundToInt().coerceIn(0, 1000)
                                    val ny = ((offset.y / size.height.coerceAtLeast(1)) * 1000f)
                                        .roundToInt().coerceIn(0, 1000)
                                    val updated = parsedPoints + (nx to ny)
                                    pathPointsText = AdMemoryManager.formatPathPoints(updated)
                                }
                            }
                            .testTag("path_touch_pad"),
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            for (i in 1..3) {
                                val gx = size.width * i / 4f
                                val gy = size.height * i / 4f
                                drawLine(gridColor, Offset(gx, 0f), Offset(gx, size.height), strokeWidth = 1f)
                                drawLine(gridColor, Offset(0f, gy), Offset(size.width, gy), strokeWidth = 1f)
                            }
                            if (parsedPoints.size >= 2) {
                                val path = Path().apply {
                                    parsedPoints.forEachIndexed { i, (px, py) ->
                                        val sx = (px / 1000f) * size.width
                                        val sy = (py / 1000f) * size.height
                                        if (i == 0) moveTo(sx, sy) else lineTo(sx, sy)
                                    }
                                }
                                drawPath(
                                    path = path,
                                    color = limeColor,
                                    style = Stroke(width = 5f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                                )
                            }
                            parsedPoints.forEach { (px, py) ->
                                val sx = (px / 1000f) * size.width
                                val sy = (py / 1000f) * size.height
                                drawCircle(color = bgColor, radius = 11f, center = Offset(sx, sy))
                                drawCircle(color = limeColor, radius = 7f, center = Offset(sx, sy))
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.path_points_count_format, parsedPoints.size),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                onClick = {
                                    if (parsedPoints.isNotEmpty()) {
                                        pathPointsText = AdMemoryManager.formatPathPoints(parsedPoints.dropLast(1))
                                    }
                                },
                                enabled = parsedPoints.isNotEmpty(),
                            ) {
                                Text(stringResource(R.string.path_pad_undo))
                            }
                            TextButton(
                                onClick = { pathPointsText = "" },
                                enabled = parsedPoints.isNotEmpty(),
                            ) {
                                Text(stringResource(R.string.path_pad_clear))
                            }
                        }
                    }
                    OutlinedTextField(
                        value = pathPointsText,
                        onValueChange = { pathPointsText = it },
                        label = { Text(stringResource(R.string.path_points_label)) },
                        placeholder = { Text(stringResource(R.string.path_points_hint)) },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        maxLines = 3,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("path_points_input"),
                    )
                    OutlinedTextField(
                        value = pathDurationSecText,
                        onValueChange = { pathDurationSecText = it },
                        label = { Text(stringResource(R.string.path_duration_label)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (step.action == "open_app") {
                    Surface(
                        color = MaterialTheme.colorScheme.background,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp)),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = step.targetPackage.ifBlank { stringResource(R.string.open_app_none_selected) },
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = MaterialTheme.colorScheme.primary,
                            )
                            OutlinedButton(
                                onClick = onRequestPickApp,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.GridView,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.size(6.dp))
                                Text(stringResource(R.string.open_app_change_btn))
                            }
                        }
                    }
                }

                if (step.action == "random_tap") {
                    Text(
                        text = stringResource(R.string.random_zone_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (step.action == "tap" || step.action == "swipe" || step.action == "random_tap") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = xText,
                            onValueChange = { xText = it },
                            label = { Text(if (step.action == "tap") "X (0-1000)" else "X1") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = yText,
                            onValueChange = { yText = it },
                            label = { Text(if (step.action == "tap") "Y (0-1000)" else "Y1") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                if (step.action == "swipe" || step.action == "random_tap") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = x2Text,
                            onValueChange = { x2Text = it },
                            label = { Text("X2") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = y2Text,
                            onValueChange = { y2Text = it },
                            label = { Text("Y2") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                OutlinedTextField(
                    value = delaySecText,
                    onValueChange = { delaySecText = it },
                    label = { Text(stringResource(R.string.step_delay_seconds_label)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val delayMs = ((delaySecText.replace(',', '.').toDoubleOrNull() ?: (step.delayMs / 1000.0)) * 1_000.0)
                        .roundToInt().toLong().coerceIn(500L, AdMemoryManager.MAX_STEP_DELAY_MS)
                    val pathDurMs = ((pathDurationSecText.replace(',', '.').toDoubleOrNull() ?: (step.durationMs / 1000.0)) * 1_000.0)
                        .roundToInt().toLong().coerceIn(
                            LocalRouteStep.MIN_PATH_DURATION_MS,
                            LocalRouteStep.MAX_PATH_DURATION_MS,
                        )
                    val parsedPts = AdMemoryManager.parsePathPoints(pathPointsText)
                    val rawX1 = xText.toIntOrNull()?.coerceIn(0, 1000) ?: step.x
                    val rawY1 = yText.toIntOrNull()?.coerceIn(0, 1000) ?: step.y
                    val rawX2 = x2Text.toIntOrNull()?.coerceIn(0, 1000) ?: step.x2
                    val rawY2 = y2Text.toIntOrNull()?.coerceIn(0, 1000) ?: step.y2
                    val finalLabel = label.trim().ifBlank {
                        when (step.action) {
                            "find_text" -> if (queryText.isNotBlank()) "OCR: \"${queryText.trim()}\"" else "Búsqueda OCR"
                            "path" -> "Ruta (${parsedPts.size} puntos)"
                            "paste_text" -> if (queryText.isNotBlank()) "Pegar \"${queryText.trim()}\"" else "Pegar portapapeles"
                            "copy_text" -> if (queryText.isNotBlank()) "Copiar \"${queryText.trim()}\"" else "Copiar selección"
                            else -> step.label
                        }
                    }
                    onSave(
                        step.copy(
                            label = finalLabel,
                            x = when {
                                step.action == "path" && parsedPts.isNotEmpty() -> parsedPts.first().first
                                step.action == "random_tap" -> minOf(rawX1, rawX2)
                                else -> rawX1
                            },
                            y = when {
                                step.action == "path" && parsedPts.isNotEmpty() -> parsedPts.first().second
                                step.action == "random_tap" -> minOf(rawY1, rawY2)
                                else -> rawY1
                            },
                            x2 = when {
                                step.action == "path" && parsedPts.isNotEmpty() -> parsedPts.last().first
                                step.action == "random_tap" -> maxOf(rawX1, rawX2)
                                else -> rawX2
                            },
                            y2 = when {
                                step.action == "path" && parsedPts.isNotEmpty() -> parsedPts.last().second
                                step.action == "random_tap" -> maxOf(rawY1, rawY2)
                                else -> rawY2
                            },
                            delayMs = delayMs,
                            similarityPercent = similarity.roundToInt().coerceIn(
                                LocalRouteStep.MIN_SIMILARITY_PERCENT,
                                LocalRouteStep.MAX_SIMILARITY_PERCENT,
                            ),
                            optionalSkip = optionalSkip,
                            queryText = queryText.trim(),
                            pathPoints = if (step.action == "path") AdMemoryManager.formatPathPoints(parsedPts) else step.pathPoints,
                            durationMs = pathDurMs,
                        )
                    )
                },
                modifier = Modifier.testTag("step_config_save_button"),
            ) {
                Text(stringResource(R.string.btn_save_short))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
internal fun ScriptSettingsDialog(
    game: GameTarget,
    adCoordsInput: String,
    adCoordsError: String?,
    hasSteps: Boolean,
    onAdCoordsChange: (String) -> Unit,
    onSaveAdCoords: () -> Unit,
    onRecordLive: () -> Unit,
    onTestRoute: () -> Unit,
    onOpenImportExport: () -> Unit,
    onRequestClearAll: () -> Unit,
    onUpdateProfileSettings: (repeatCount: Int, defaultDelayMs: Long, instructions: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var repeatsText by remember(game.packageName, game.repeatCount) {
        mutableStateOf(game.repeatCount.toString())
    }
    var delaySecText by remember(game.packageName, game.defaultDelayMs) {
        val sec = game.defaultDelayMs / 1000.0
        mutableStateOf(if (sec % 1.0 == 0.0) sec.toInt().toString() else sec.toString())
    }
    var instructionsText by remember(game.packageName, game.instructions) {
        mutableStateOf(game.instructions)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${stringResource(R.string.profile_settings_title)} · ${game.displayName}") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = {
                            onDismiss()
                            onRecordLive()
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.FiberManualRecord,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.size(4.dp))
                        Text(stringResource(R.string.btn_record_live), maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = {
                            onDismiss()
                            onTestRoute()
                        },
                        enabled = hasSteps,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.size(4.dp))
                        Text(stringResource(R.string.btn_test_route), maxLines = 1)
                    }
                }

                OutlinedTextField(
                    value = adCoordsInput,
                    onValueChange = onAdCoordsChange,
                    singleLine = true,
                    label = { Text(stringResource(R.string.fixed_route_ad_coords_label)) },
                    placeholder = { Text(stringResource(R.string.fixed_route_ad_coords_hint)) },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    isError = adCoordsError != null,
                    supportingText = adCoordsError?.let { err -> { Text(err) } },
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = repeatsText,
                        onValueChange = { repeatsText = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.profile_repeats_label)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = delaySecText,
                        onValueChange = { delaySecText = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.profile_delay_label)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f),
                    )
                }

                OutlinedTextField(
                    value = instructionsText,
                    onValueChange = { instructionsText = it },
                    label = { Text(stringResource(R.string.rules_field_label)) },
                    placeholder = { Text(stringResource(R.string.rules_field_hint)) },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            onDismiss()
                            onOpenImportExport()
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.Code, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.size(4.dp))
                        Text("Script texto", maxLines = 1)
                    }
                    if (hasSteps) {
                        OutlinedButton(
                            onClick = {
                                onDismiss()
                                onRequestClearAll()
                            },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                Icons.Outlined.Delete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.size(4.dp))
                            Text(
                                text = stringResource(R.string.clear_fixed_route),
                                color = MaterialTheme.colorScheme.error,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val repeats = repeatsText.toIntOrNull()?.coerceIn(1, 50) ?: game.repeatCount
                    val delayMs = ((delaySecText.replace(',', '.').toDoubleOrNull() ?: (game.defaultDelayMs / 1000.0)) * 1_000.0)
                        .roundToInt().toLong().coerceIn(200L, 60_000L)
                    onUpdateProfileSettings(repeats, delayMs, instructionsText)
                    onSaveAdCoords()
                    onDismiss()
                },
            ) {
                Text(stringResource(R.string.btn_save_short))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
internal fun ScriptImportExportDialog(
    initialScript: String,
    onApplyScript: (String) -> String?,
    onDismiss: () -> Unit,
) {
    var scriptText by remember { mutableStateOf(initialScript) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.script_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.fixed_route_dialog_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = scriptText,
                    onValueChange = {
                        scriptText = it
                        errorMsg = null
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(150.dp),
                    label = { Text(stringResource(R.string.fixed_route_script_label)) },
                    placeholder = { Text(stringResource(R.string.fixed_route_script_placeholder)) },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    maxLines = 8,
                )
                if (!errorMsg.isNullOrBlank()) {
                    Text(
                        text = errorMsg.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = { errorMsg = onApplyScript(scriptText) }) {
                Text(stringResource(R.string.btn_apply_script))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

private data class GuideItem(val icon: ImageVector, val title: String, val description: String)

@Composable
internal fun FeatureGuideDialog(onDismiss: () -> Unit) {
    val items = remember {
        listOf(
            GuideItem(Icons.Outlined.TouchApp, "Clic único", "Toca coordenadas exactas (0–1000) con indicador rojo de 500 ms."),
            GuideItem(Icons.Outlined.ImageSearch, "Buscar imagen", "Recorta una miniatura PNG en vivo y la localiza offline (70–99% similitud)."),
            GuideItem(Icons.Outlined.Swipe, "Deslizar", "Ejecuta un deslizamiento lineal desde (X1,Y1) hasta (X2,Y2)."),
            GuideItem(Icons.Outlined.Schedule, "Retardo", "Pausa la ejecución durante los segundos indicados."),
            GuideItem(Icons.Outlined.Route, "Ruta", "Traza varios puntos conectados en un solo gesto continuo."),
            GuideItem(Icons.AutoMirrored.Outlined.Undo, "Atrás global", "Envía la acción del sistema GLOBAL_ACTION_BACK."),
            GuideItem(Icons.Outlined.GridView, "Abrir app", "Lanza cualquier app instalada como paso del script."),
            GuideItem(Icons.Outlined.Home, "Inicio global", "Regresa al escritorio (GLOBAL_ACTION_HOME)."),
            GuideItem(Icons.Outlined.DocumentScanner, "Búsqueda OCR", "Reconoce texto offline con ML Kit (0 tokens) y toca el centro."),
            GuideItem(Icons.Outlined.ContentPaste, "Pegar texto", "Pega texto fijo o el portapapeles en el campo enfocado."),
            GuideItem(Icons.Outlined.ContentCopy, "Copiar texto", "Copia el texto enfocado o una etiqueta al portapapeles."),
            GuideItem(Icons.Outlined.Shuffle, "Selección aleatoria", "Toca un punto al azar dentro del rectángulo configurado."),
            GuideItem(Icons.Outlined.LayersClear, "App reciente", "Abre Recientes y desliza hacia arriba para cerrar la app."),
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.feature_guide_title)) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items.forEachIndexed { idx, item ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .border(1.2.dp, MaterialTheme.colorScheme.primary, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.title,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            )
                            Text(
                                text = item.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (idx < items.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text(stringResource(R.string.close))
            }
        },
    )
}

internal fun formatStepDelay(ms: Long): String {
    return if (ms % 1_000L == 0L) "${ms / 1_000L}s" else "${ms}ms"
}
