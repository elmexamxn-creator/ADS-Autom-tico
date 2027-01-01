package com.example.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FiberManualRecord
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.ImageSearch
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.LayersClear
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Swipe
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.AdMemoryManager
import com.example.data.GameRouteMemory
import com.example.data.GameTarget
import com.example.data.LocalRouteStep
import com.example.ui.theme.JetBrainsMonoFontFamily
import kotlin.math.roundToInt

/**
 * Editor visual de scripts inspirado en Image Clicker:
 * - Lista ordenada con miniaturas PNG recortadas, coordenadas y botones ▶ / ⚙ / 🗑 por fila.
 * - Barra inferior con borde lima (nombre del perfil, Ajustes y Guardar).
 * - Cuadrícula visual de 7 tipos de acción con íconos circulares con borde lima.
 */
@Composable
fun RouteEditorScreen(
    game: GameTarget,
    route: GameRouteMemory?,
    loadTemplateBitmap: (String) -> Bitmap?,
    onSaveSteps: (steps: List<LocalRouteStep>, adCoords: String) -> String?,
    onDeleteTemplateFile: (String) -> Unit,
    onDeleteRoute: () -> Unit,
    onRecordLive: () -> Unit,
    onTestRoute: () -> Unit,
    onTestSingleStep: (LocalRouteStep) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler { onBack() }

    val initialSteps = route?.fixedUserRoute.orEmpty()
    val initialAdCoords = route?.adButtonCoords?.takeIf { it.isNotBlank() }
        ?: route?.adButtonTap?.let { "(${it.x},${it.y})" }.orEmpty()

    var steps by remember(game.packageName, initialSteps) { mutableStateOf(initialSteps) }
    var adCoordsInput by remember(game.packageName, initialAdCoords) { mutableStateOf(initialAdCoords) }
    var adCoordsError by remember { mutableStateOf<String?>(null) }
    var configuringIndex by remember { mutableStateOf<Int?>(null) }
    var showActionGrid by remember { mutableStateOf(true) }
    var showScriptDialog by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(route?.lastUpdated, route?.fixedUserRoute?.size) {
        if (route != null) {
            steps = route.fixedUserRoute
        }
    }

    fun persistSteps(newSteps: List<LocalRouteStep>) {
        steps = newSteps
        adCoordsError = onSaveSteps(newSteps, adCoordsInput)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxSize(),
        ) {
            // Cabecera compacta "Actions in Script"
            Surface(
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier.testTag("route_editor_back_button"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.cd_back),
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.editor_actions_header),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${game.displayName} · ${steps.size} pasos",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        IconButton(
                            onClick = { showScriptDialog = true },
                            modifier = Modifier.testTag("route_editor_script_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Code,
                                contentDescription = stringResource(R.string.cd_import_export_script),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (steps.isNotEmpty()) {
                            IconButton(
                                onClick = { showClearConfirm = true },
                                modifier = Modifier.testTag("route_editor_clear_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Delete,
                                    contentDescription = stringResource(R.string.clear_fixed_route),
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilledTonalButton(
                            onClick = onRecordLive,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("route_editor_record_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.FiberManualRecord,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.size(6.dp))
                            Text(
                                text = stringResource(R.string.btn_record_live),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        OutlinedButton(
                            onClick = onTestRoute,
                            enabled = steps.isNotEmpty(),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(0.9f)
                                .testTag("route_editor_test_all_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.PlayArrow,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.size(4.dp))
                            Text(
                                text = stringResource(R.string.btn_test_route),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Lista de acciones del script
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item(key = "ad_coords_card") {
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp)),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = adCoordsInput,
                                onValueChange = {
                                    adCoordsInput = it
                                    adCoordsError = null
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("route_editor_ad_coords_input"),
                                singleLine = true,
                                label = { Text(stringResource(R.string.fixed_route_ad_coords_label)) },
                                placeholder = { Text(stringResource(R.string.fixed_route_ad_coords_hint)) },
                                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                isError = adCoordsError != null,
                                supportingText = adCoordsError?.let { err -> { Text(err) } },
                            )
                            FilledTonalButton(
                                onClick = { adCoordsError = onSaveSteps(steps, adCoordsInput) },
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.testTag("route_editor_save_ad_coords_button"),
                            ) {
                                Text(stringResource(R.string.btn_save_short))
                            }
                        }
                    }
                }

                if (steps.isEmpty()) {
                    item(key = "empty_steps") {
                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp)),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(22.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .border(1.5.dp, MaterialTheme.colorScheme.primary, CircleShape)
                                        .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.ImageSearch,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(24.dp),
                                    )
                                }
                                Text(
                                    text = stringResource(R.string.route_editor_empty_title),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    text = stringResource(R.string.route_editor_empty_body),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                } else {
                    itemsIndexed(
                        items = steps,
                        key = { index, step -> "${index}_${step.action}_${step.imagePath}_${step.x}_${step.y}" },
                    ) { index, step ->
                        VisualStepCard(
                            index = index,
                            total = steps.size,
                            step = step,
                            loadTemplateBitmap = loadTemplateBitmap,
                            onMoveUp = {
                                if (index > 0) {
                                    val mutable = steps.toMutableList()
                                    val item = mutable.removeAt(index)
                                    mutable.add(index - 1, item)
                                    persistSteps(mutable)
                                }
                            },
                            onMoveDown = {
                                if (index < steps.lastIndex) {
                                    val mutable = steps.toMutableList()
                                    val item = mutable.removeAt(index)
                                    mutable.add(index + 1, item)
                                    persistSteps(mutable)
                                }
                            },
                            onTest = { onTestSingleStep(step) },
                            onConfigure = { configuringIndex = index },
                            onDelete = {
                                if (step.imagePath.isNotBlank()) {
                                    onDeleteTemplateFile(step.imagePath)
                                }
                                val mutable = steps.toMutableList()
                                mutable.removeAt(index)
                                persistSteps(mutable)
                            },
                        )
                    }
                }
            }

            // Barra inferior con borde lima estilo Image Clicker + cuadrícula desplegable de 7 acciones
            Surface(
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // Pill lime-outlined: Nombre | + Nueva Acción | Guardar
                    Surface(
                        color = MaterialTheme.colorScheme.background,
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.5.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(999.dp)),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = game.displayName,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )

                            FilledTonalButton(
                                onClick = { showActionGrid = !showActionGrid },
                                shape = RoundedCornerShape(999.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.testTag("route_editor_add_action_button"),
                            ) {
                                Icon(
                                    imageVector = if (showActionGrid) Icons.Outlined.Close else Icons.Filled.Add,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.size(4.dp))
                                Text(
                                    text = stringResource(R.string.btn_new_action_short),
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                )
                            }

                            Button(
                                onClick = {
                                    adCoordsError = onSaveSteps(steps, adCoordsInput)
                                    if (adCoordsError == null) onBack()
                                },
                                shape = RoundedCornerShape(999.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                modifier = Modifier.testTag("route_editor_save_all_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.size(4.dp))
                                Text(
                                    text = stringResource(R.string.btn_save_short),
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                )
                            }
                        }
                    }

                    // Cuadrícula visual de las 7 acciones (Image Clicker style)
                    AnimatedVisibility(visible = showActionGrid) {
                        ActionPaletteGrid(
                            onSelectAction = { actionType ->
                                when (actionType) {
                                    "find_image" -> onRecordLive()
                                    "tap" -> {
                                        val updated = steps + LocalRouteStep(
                                            action = "tap",
                                            x = 500,
                                            y = 500,
                                            delayMs = game.defaultDelayMs,
                                            label = "Clic único",
                                        )
                                        persistSteps(updated)
                                        configuringIndex = updated.lastIndex
                                    }
                                    "swipe" -> {
                                        val updated = steps + LocalRouteStep(
                                            action = "swipe",
                                            x = 850,
                                            y = 500,
                                            x2 = 150,
                                            y2 = 500,
                                            delayMs = 1_200L,
                                            label = "Deslizar (Swipe)",
                                        )
                                        persistSteps(updated)
                                        configuringIndex = updated.lastIndex
                                    }
                                    "wait" -> {
                                        val updated = steps + LocalRouteStep(
                                            action = "wait",
                                            delayMs = 5_000L,
                                            label = "Retardo 5s",
                                        )
                                        persistSteps(updated)
                                        configuringIndex = updated.lastIndex
                                    }
                                    "back" -> {
                                        persistSteps(
                                            steps + LocalRouteStep(
                                                action = "back",
                                                delayMs = game.defaultDelayMs,
                                                label = "Atrás global (BACK)",
                                            )
                                        )
                                    }
                                    "home" -> {
                                        persistSteps(
                                            steps + LocalRouteStep(
                                                action = "home",
                                                delayMs = 1_200L,
                                                label = "Inicio global (HOME)",
                                            )
                                        )
                                    }
                                    "recent_close" -> {
                                        persistSteps(
                                            steps + LocalRouteStep(
                                                action = "recent_close",
                                                delayMs = 1_000L,
                                                label = "App reciente (Cerrar)",
                                            )
                                        )
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    val editIdx = configuringIndex
    if (editIdx != null && editIdx in steps.indices) {
        StepConfigDialog(
            step = steps[editIdx],
            loadTemplateBitmap = loadTemplateBitmap,
            onSave = { updated ->
                val mutable = steps.toMutableList()
                mutable[editIdx] = updated
                persistSteps(mutable)
                configuringIndex = null
            },
            onDismiss = { configuringIndex = null },
        )
    }

    if (showScriptDialog) {
        ScriptImportExportDialog(
            initialScript = AdMemoryManager.formatRouteScript(steps),
            onApplyScript = { raw ->
                val parsed = AdMemoryManager.parseRouteScript(raw)
                parsed.fold(
                    onSuccess = { parsedSteps ->
                        persistSteps(parsedSteps)
                        showScriptDialog = false
                        null
                    },
                    onFailure = { err -> err.message ?: "Sintaxis inválida" },
                )
            },
            onDismiss = { showScriptDialog = false },
        )
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text(stringResource(R.string.clear_fixed_route)) },
            text = { Text(stringResource(R.string.confirm_clear_route_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        showClearConfirm = false
                        onDeleteRoute()
                        steps = emptyList()
                    },
                ) {
                    Text(stringResource(R.string.confirm_clear_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

private data class PaletteActionItem(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val highlighted: Boolean = false,
)

@Composable
private fun ActionPaletteGrid(
    onSelectAction: (String) -> Unit,
) {
    val actions = listOf(
        PaletteActionItem("tap", stringResource(R.string.grid_action_tap), Icons.Outlined.TouchApp),
        PaletteActionItem("find_image", stringResource(R.string.grid_action_image), Icons.Outlined.ImageSearch, highlighted = true),
        PaletteActionItem("swipe", stringResource(R.string.grid_action_swipe), Icons.Outlined.Swipe),
        PaletteActionItem("wait", stringResource(R.string.grid_action_delay), Icons.Outlined.Schedule),
        PaletteActionItem("back", stringResource(R.string.grid_action_back), Icons.AutoMirrored.Outlined.Undo),
        PaletteActionItem("home", stringResource(R.string.grid_action_home), Icons.Outlined.Home),
        PaletteActionItem("recent_close", stringResource(R.string.grid_action_recent), Icons.Outlined.LayersClear),
    )

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.select_action_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        // Fila 1 (4 ítems)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            actions.take(4).forEach { item ->
                PaletteActionTile(
                    item = item,
                    onClick = { onSelectAction(item.id) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        // Fila 2 (3 ítems + espaciador equilibrado)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            actions.drop(4).forEach { item ->
                PaletteActionTile(
                    item = item,
                    onClick = { onSelectAction(item.id) },
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun PaletteActionTile(
    item: PaletteActionItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .border(
                width = if (item.highlighted) 1.5.dp else 1.dp,
                color = if (item.highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                shape = RoundedCornerShape(14.dp),
            )
            .clickable(onClick = onClick)
            .testTag("palette_action_${item.id}"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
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
                    contentDescription = item.label,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(
                text = item.label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun VisualStepCard(
    index: Int,
    total: Int,
    step: LocalRouteStep,
    loadTemplateBitmap: (String) -> Bitmap?,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onTest: () -> Unit,
    onConfigure: () -> Unit,
    onDelete: () -> Unit,
) {
    val actionTitle = when (step.action) {
        "find_image" -> stringResource(R.string.step_type_find_image)
        "tap" -> stringResource(R.string.step_type_tap, step.x, step.y)
        "swipe" -> stringResource(R.string.step_type_swipe)
        "back" -> stringResource(R.string.step_type_back)
        "home" -> stringResource(R.string.step_type_home)
        "recent_close" -> stringResource(R.string.step_type_recent_close)
        "wait" -> stringResource(R.string.step_type_wait)
        else -> step.action.uppercase()
    }
    val actionIcon = when (step.action) {
        "find_image" -> Icons.Outlined.ImageSearch
        "tap" -> Icons.Outlined.TouchApp
        "swipe" -> Icons.Outlined.Swipe
        "back" -> Icons.AutoMirrored.Outlined.Undo
        "home" -> Icons.Outlined.Home
        "recent_close" -> Icons.Outlined.LayersClear
        else -> Icons.Outlined.Schedule
    }
    val friendlyName = step.label.ifBlank { actionTitle }
    val detailLine = when (step.action) {
        "find_image" -> "(${step.x},${step.y}) · ≥${step.similarityPercent}%"
        "tap" -> "X:${step.x} Y:${step.y} · ${formatDelay(step.delayMs)}"
        "swipe" -> "(${step.x},${step.y})→(${step.x2},${step.y2}) · ${formatDelay(step.delayMs)}"
        "back" -> "GLOBAL_ACTION_BACK · ${formatDelay(step.delayMs)}"
        "home" -> "GLOBAL_ACTION_HOME · ${formatDelay(step.delayMs)}"
        "recent_close" -> "Recientes + Swipe arriba"
        "wait" -> "Retardo ${formatDelay(step.delayMs)}"
        else -> formatDelay(step.delayMs)
    }

    val thumbnailBitmap = remember(step.imagePath) {
        if (step.action == "find_image" && step.imagePath.isNotBlank()) {
            loadTemplateBitmap(step.imagePath)?.asImageBitmap()
        } else {
            null
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = if (step.action == "find_image") {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                },
                shape = RoundedCornerShape(16.dp),
            ),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = CircleShape,
                    modifier = Modifier.size(30.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = "${index + 1}",
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }

                if (thumbnailBitmap != null) {
                    Image(
                        bitmap = thumbnailBitmap,
                        contentDescription = stringResource(R.string.cd_step_thumbnail),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .size(50.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.background)
                            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f), RoundedCornerShape(10.dp)),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .border(1.2.dp, MaterialTheme.colorScheme.primary, CircleShape)
                            .background(MaterialTheme.colorScheme.background),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = actionIcon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = friendlyName,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = detailLine,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (step.action == "find_image") {
                        Surface(
                            color = if (step.optionalSkip) {
                                MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.8f)
                            } else {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.8f)
                            },
                            shape = RoundedCornerShape(999.dp),
                        ) {
                            Text(
                                text = if (step.optionalSkip) {
                                    stringResource(R.string.badge_optional_3s)
                                } else {
                                    stringResource(R.string.badge_required_15s)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (step.optionalSkip) {
                                    MaterialTheme.colorScheme.onTertiaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                },
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onMoveUp,
                        enabled = index > 0,
                        modifier = Modifier.testTag("step_up_$index"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.KeyboardArrowUp,
                            contentDescription = stringResource(R.string.cd_move_up),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(
                        onClick = onMoveDown,
                        enabled = index < total - 1,
                        modifier = Modifier.testTag("step_down_$index"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.KeyboardArrowDown,
                            contentDescription = stringResource(R.string.cd_move_down),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onConfigure,
                        modifier = Modifier.testTag("step_config_$index"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = stringResource(R.string.cd_configure_step),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.testTag("step_delete_$index"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = stringResource(R.string.cd_delete_step),
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(
                        onClick = onTest,
                        modifier = Modifier.testTag("step_test_$index"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = stringResource(R.string.cd_test_step),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StepConfigDialog(
    step: LocalRouteStep,
    loadTemplateBitmap: (String) -> Bitmap?,
    onSave: (LocalRouteStep) -> Unit,
    onDismiss: () -> Unit,
) {
    var label by remember(step) { mutableStateOf(step.label) }
    var xText by remember(step) { mutableStateOf(step.x.toString()) }
    var yText by remember(step) { mutableStateOf(step.y.toString()) }
    var x2Text by remember(step) { mutableStateOf(step.x2.toString()) }
    var y2Text by remember(step) { mutableStateOf(step.y2.toString()) }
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

                if (step.action == "tap" || step.action == "swipe") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = xText,
                            onValueChange = { xText = it },
                            label = { Text(if (step.action == "swipe") "X1" else "X (0-1000)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = yText,
                            onValueChange = { yText = it },
                            label = { Text(if (step.action == "swipe") "Y1" else "Y (0-1000)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                if (step.action == "swipe") {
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
                    onSave(
                        step.copy(
                            label = label.trim(),
                            x = xText.toIntOrNull()?.coerceIn(0, 1000) ?: step.x,
                            y = yText.toIntOrNull()?.coerceIn(0, 1000) ?: step.y,
                            x2 = x2Text.toIntOrNull()?.coerceIn(0, 1000) ?: step.x2,
                            y2 = y2Text.toIntOrNull()?.coerceIn(0, 1000) ?: step.y2,
                            delayMs = delayMs,
                            similarityPercent = similarity.roundToInt().coerceIn(
                                LocalRouteStep.MIN_SIMILARITY_PERCENT,
                                LocalRouteStep.MAX_SIMILARITY_PERCENT,
                            ),
                            optionalSkip = optionalSkip,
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
private fun ScriptImportExportDialog(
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

private fun formatDelay(ms: Long): String {
    return if (ms % 1_000L == 0L) "${ms / 1_000L}s" else "${ms}ms"
}
