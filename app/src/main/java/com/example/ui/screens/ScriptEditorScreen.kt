package com.example.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.AdsClick
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.ImageSearch
import androidx.compose.material.icons.outlined.LayersClear
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material.icons.outlined.Swipe
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.example.R
import com.example.data.AdMemoryManager
import com.example.data.GameRouteMemory
import com.example.data.GameTarget
import com.example.data.LocalRouteStep
import com.example.ui.LaunchableApp
import com.example.ui.components.AppPickerDialog
import com.example.ui.theme.JetBrainsMonoFontFamily

/**
 * Editor Visual de Script (pantalla completa):
 * - Lista inicial 100% limpia (0 pasos precargados para juegos nuevos).
 * - Nombre real del juego en la barra inferior con borde verde lima.
 * - Cabecera AdAgent + Actions in Script desplegable + pasos con Duplicar, Editar, Configurar,
 *   Eliminar, Probar y arrastrar para reordenar.
 * - Panel inferior Select an Action desplegable con cuadrícula de 3 columnas (13 acciones + Guía de funciones).
 */
@Composable
fun ScriptEditorScreen(
    game: GameTarget,
    route: GameRouteMemory?,
    installedApps: List<LaunchableApp>,
    loadTemplateBitmap: (String) -> Bitmap?,
    onSaveSteps: (steps: List<LocalRouteStep>, adCoords: String) -> String?,
    onUpdateProfileSettings: (repeatCount: Int, defaultDelayMs: Long, instructions: String) -> Unit,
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

    var steps by remember(game.packageName) { mutableStateOf(initialSteps) }
    var adCoordsInput by remember(game.packageName, initialAdCoords) { mutableStateOf(initialAdCoords) }
    var adCoordsError by remember { mutableStateOf<String?>(null) }

    var actionsExpanded by remember { mutableStateOf(true) }
    var showActionPanel by remember { mutableStateOf(true) }
    var showSearchBar by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    var configuringIndex by remember { mutableStateOf<Int?>(null) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showScriptDialog by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var showOpenAppPicker by remember { mutableStateOf(false) }
    var openAppEditIndex by remember { mutableStateOf<Int?>(null) }
    var showGuideDialog by remember { mutableStateOf(false) }

    var draggingStepId by remember { mutableStateOf<String?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }

    // Sincroniza cambios que llegan desde la grabación flotante en vivo (sin precargar jamás datos de ejemplo)
    LaunchedEffect(route?.lastUpdated, route?.fixedUserRoute?.size) {
        if (route != null) {
            steps = route.fixedUserRoute
        }
    }

    fun persistSteps(newSteps: List<LocalRouteStep>) {
        steps = newSteps
        adCoordsError = onSaveSteps(newSteps, adCoordsInput)
    }

    val filteredSteps = remember(steps, searchQuery) {
        if (searchQuery.isBlank()) {
            steps.mapIndexed { idx, s -> idx to s }
        } else {
            val q = searchQuery.trim()
            steps.mapIndexedNotNull { idx, s ->
                val matches = s.label.contains(q, ignoreCase = true) ||
                    s.action.contains(q, ignoreCase = true) ||
                    s.queryText.contains(q, ignoreCase = true) ||
                    s.targetPackage.contains(q, ignoreCase = true)
                if (matches) idx to s else null
            }
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.TopCenter,
    ) {
        val maxGridHeight = (maxHeight * 0.42f).coerceAtLeast(210.dp)
        Column(
            modifier = Modifier
                .widthIn(max = 720.dp)
                .fillMaxSize(),
        ) {
            // 1. Cabecera superior: ← | cursor + AdAgent | 🔍 | ⚙
            Surface(
                color = MaterialTheme.colorScheme.background,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier.testTag("script_editor_back_button"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.cd_back),
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Icon(
                            imageVector = Icons.Outlined.AdsClick,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(modifier = Modifier.size(8.dp))
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = {
                                showSearchBar = !showSearchBar
                                if (!showSearchBar) searchQuery = ""
                            },
                            modifier = Modifier.testTag("script_editor_search_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Search,
                                contentDescription = stringResource(R.string.cd_search_steps),
                                tint = if (showSearchBar) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(
                            onClick = { showSettingsDialog = true },
                            modifier = Modifier.testTag("script_editor_top_settings_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Settings,
                                contentDescription = stringResource(R.string.cd_profile_settings),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    AnimatedVisibility(visible = showSearchBar) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            placeholder = { Text(stringResource(R.string.search_steps_placeholder)) },
                            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 4.dp)
                                .testTag("script_editor_search_input"),
                        )
                    }
                }
            }

            // 2. Contenedor principal: Actions in Script + Lista limpia + botón verde lima "+ Agregar Acción"
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(22.dp),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f), RoundedCornerShape(22.dp)),
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    // Barra desplegable "Actions in Script"
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.background.copy(alpha = 0.55f))
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                            .clickable { actionsExpanded = !actionsExpanded }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (actionsExpanded) Icons.Filled.KeyboardArrowDown
                                else Icons.Filled.KeyboardArrowUp,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Text(
                            text = stringResource(R.string.actions_in_script_header),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        if (steps.isNotEmpty()) {
                            Surface(
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                                shape = RoundedCornerShape(999.dp),
                            ) {
                                Text(
                                    text = "${steps.size}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Icon(
                            imageVector = Icons.Outlined.AccountTree,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp),
                        )
                    }

                    // Cuerpo: lista vacía limpia o pasos del usuario
                    if (actionsExpanded) {
                        if (filteredSteps.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(horizontal = 24.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(52.dp)
                                            .clip(CircleShape)
                                            .border(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f), CircleShape)
                                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.AccountTree,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(24.dp),
                                        )
                                    }
                                    Text(
                                        text = stringResource(R.string.script_empty_message),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.testTag("script_empty_state_text"),
                                    )
                                }
                            }
                        } else {
                            val swapThresholdPx = with(LocalDensity.current) { 78.dp.toPx() }
                            LazyColumn(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                itemsIndexed(
                                    items = filteredSteps,
                                    key = { _, pair -> pair.second.stepId },
                                ) { _, (realIndex, step) ->
                                    val isDragging = draggingStepId == step.stepId
                                    val currentRealIndex by rememberUpdatedState(realIndex)
                                    val currentSteps by rememberUpdatedState(steps)

                                    ScriptStepCard(
                                        displayIndex = realIndex + 1,
                                        step = step,
                                        isDragging = isDragging,
                                        dragOffsetY = if (isDragging) dragOffsetY else 0f,
                                        loadTemplateBitmap = loadTemplateBitmap,
                                        canDragReorder = searchQuery.isBlank() && steps.size > 1,
                                        onDuplicate = {
                                            val copy = step.copy(stepId = LocalRouteStep.generateStepId())
                                            val mutable = steps.toMutableList()
                                            mutable.add((realIndex + 1).coerceAtMost(mutable.size), copy)
                                            persistSteps(mutable)
                                        },
                                        onEdit = { configuringIndex = realIndex },
                                        onConfigure = { configuringIndex = realIndex },
                                        onDelete = {
                                            if (step.imagePath.isNotBlank()) {
                                                onDeleteTemplateFile(step.imagePath)
                                            }
                                            val mutable = steps.toMutableList()
                                            mutable.removeAt(realIndex)
                                            persistSteps(mutable)
                                        },
                                        onTest = { onTestSingleStep(step) },
                                        onDragStart = {
                                            draggingStepId = step.stepId
                                            dragOffsetY = 0f
                                        },
                                        onDragDelta = { dy ->
                                            dragOffsetY += dy
                                            val idx = currentRealIndex
                                            val list = currentSteps
                                            if (dragOffsetY > swapThresholdPx && idx < list.lastIndex) {
                                                val mutable = list.toMutableList()
                                                val moved = mutable.removeAt(idx)
                                                mutable.add(idx + 1, moved)
                                                steps = mutable
                                                dragOffsetY -= swapThresholdPx
                                            } else if (dragOffsetY < -swapThresholdPx && idx > 0) {
                                                val mutable = list.toMutableList()
                                                val moved = mutable.removeAt(idx)
                                                mutable.add(idx - 1, moved)
                                                steps = mutable
                                                dragOffsetY += swapThresholdPx
                                            }
                                        },
                                        onDragEnd = {
                                            draggingStepId = null
                                            dragOffsetY = 0f
                                            persistSteps(steps)
                                        },
                                    )
                                }
                            }
                        }
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }

                    // Botón verde lima "+ Agregar Acción" alineado a la derecha
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        Button(
                            onClick = { showActionPanel = !showActionPanel },
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                            modifier = Modifier.testTag("script_add_action_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.size(6.dp))
                            Text(
                                text = stringResource(R.string.btn_add_action_lime),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            )
                        }
                    }
                }
            }

            // 3. Panel inferior "Select an Action"
            Surface(
                color = MaterialTheme.colorScheme.background,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (!adCoordsError.isNullOrBlank()) {
                        Text(
                            text = adCoordsError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp),
                        )
                    }

                    // Barra superior con borde verde lima: [nombre real del juego] | [⚙ Ajustes] | [✓ Guardar]
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.5.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(999.dp)),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 18.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = game.displayName,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("script_game_name_pill"),
                            )

                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                shape = RoundedCornerShape(999.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable { showSettingsDialog = true }
                                    .testTag("script_bottom_settings_button"),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Settings,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = stringResource(R.string.btn_settings_short),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                    )
                                }
                            }

                            Button(
                                onClick = {
                                    adCoordsError = onSaveSteps(steps, adCoordsInput)
                                    if (adCoordsError == null) onBack()
                                },
                                shape = RoundedCornerShape(999.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary,
                                ),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                                modifier = Modifier.testTag("script_save_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.size(4.dp))
                                Text(
                                    text = stringResource(R.string.btn_save_short),
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                    maxLines = 1,
                                )
                            }
                        }
                    }

                    // Encabezado "Select an Action" + chevron
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { showActionPanel = !showActionPanel }
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.select_action_en_header),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surface)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (showActionPanel) Icons.Filled.KeyboardArrowUp
                                else Icons.Filled.KeyboardArrowDown,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    // Cuadrícula de 3 columnas (13 acciones + botón destacado "Guía de funciones >")
                    AnimatedVisibility(visible = showActionPanel) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = maxGridHeight)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            SelectActionGrid3Col(
                                onOpenGuide = { showGuideDialog = true },
                                onSelectAction = { actionType ->
                                when (actionType) {
                                    "find_image" -> onRecordLive()
                                    "open_app" -> {
                                        openAppEditIndex = null
                                        showOpenAppPicker = true
                                    }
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
                                            label = "Deslizar",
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
                                    "path" -> {
                                        val updated = steps + LocalRouteStep(
                                            action = "path",
                                            x = 200,
                                            y = 700,
                                            x2 = 800,
                                            y2 = 300,
                                            pathPoints = "200,700 -> 500,500 -> 800,300",
                                            durationMs = LocalRouteStep.DEFAULT_PATH_DURATION_MS,
                                            delayMs = game.defaultDelayMs,
                                            label = "Ruta (3 puntos)",
                                        )
                                        persistSteps(updated)
                                        configuringIndex = updated.lastIndex
                                    }
                                    "back" -> persistSteps(
                                        steps + LocalRouteStep(
                                            action = "back",
                                            delayMs = game.defaultDelayMs,
                                            label = "Atrás global (BACK)",
                                        )
                                    )
                                    "home" -> persistSteps(
                                        steps + LocalRouteStep(
                                            action = "home",
                                            delayMs = 1_200L,
                                            label = "Inicio global (HOME)",
                                        )
                                    )
                                    "find_text" -> {
                                        val updated = steps + LocalRouteStep(
                                            action = "find_text",
                                            queryText = "",
                                            optionalSkip = false,
                                            delayMs = game.defaultDelayMs,
                                            label = "Búsqueda OCR",
                                        )
                                        persistSteps(updated)
                                        configuringIndex = updated.lastIndex
                                    }
                                    "paste_text" -> {
                                        val updated = steps + LocalRouteStep(
                                            action = "paste_text",
                                            queryText = "",
                                            delayMs = 1_000L,
                                            label = "Pegar texto",
                                        )
                                        persistSteps(updated)
                                        configuringIndex = updated.lastIndex
                                    }
                                    "copy_text" -> {
                                        val updated = steps + LocalRouteStep(
                                            action = "copy_text",
                                            queryText = "",
                                            delayMs = 1_000L,
                                            label = "Copiar texto",
                                        )
                                        persistSteps(updated)
                                        configuringIndex = updated.lastIndex
                                    }
                                    "random_tap" -> {
                                        val updated = steps + LocalRouteStep(
                                            action = "random_tap",
                                            x = 300,
                                            y = 400,
                                            x2 = 700,
                                            y2 = 600,
                                            delayMs = game.defaultDelayMs,
                                            label = "Selección aleatoria",
                                        )
                                        persistSteps(updated)
                                        configuringIndex = updated.lastIndex
                                    }
                                    "recent_close" -> persistSteps(
                                        steps + LocalRouteStep(
                                            action = "recent_close",
                                            delayMs = 1_000L,
                                            label = "App reciente (Cerrar)",
                                        )
                                    )
                                }
                            },
                        )
                        }
                    }
                }
            }
        }
    }

    val editIdx = configuringIndex
    if (editIdx != null && editIdx in steps.indices) {
        ScriptStepConfigDialog(
            step = steps[editIdx],
            loadTemplateBitmap = loadTemplateBitmap,
            onRequestPickApp = {
                openAppEditIndex = editIdx
                showOpenAppPicker = true
            },
            onSave = { updated ->
                val mutable = steps.toMutableList()
                mutable[editIdx] = updated
                persistSteps(mutable)
                configuringIndex = null
            },
            onDismiss = { configuringIndex = null },
        )
    }

    if (showSettingsDialog) {
        ScriptSettingsDialog(
            game = game,
            adCoordsInput = adCoordsInput,
            adCoordsError = adCoordsError,
            hasSteps = steps.isNotEmpty(),
            onAdCoordsChange = {
                adCoordsInput = it
                adCoordsError = null
            },
            onSaveAdCoords = { adCoordsError = onSaveSteps(steps, adCoordsInput) },
            onRecordLive = onRecordLive,
            onTestRoute = onTestRoute,
            onOpenImportExport = { showScriptDialog = true },
            onRequestClearAll = { showClearConfirm = true },
            onUpdateProfileSettings = onUpdateProfileSettings,
            onDismiss = { showSettingsDialog = false },
        )
    }

    if (showOpenAppPicker) {
        AppPickerDialog(
            apps = installedApps,
            title = stringResource(R.string.open_app_picker_title),
            onAddGame = { pkg, name ->
                val targetEdit = openAppEditIndex
                if (targetEdit != null && targetEdit in steps.indices) {
                    val mutable = steps.toMutableList()
                    mutable[targetEdit] = mutable[targetEdit].copy(
                        targetPackage = pkg,
                        label = "Abrir $name",
                    )
                    persistSteps(mutable)
                } else {
                    persistSteps(
                        steps + LocalRouteStep(
                            action = "open_app",
                            targetPackage = pkg,
                            delayMs = 2_500L,
                            label = "Abrir $name",
                        )
                    )
                }
                showOpenAppPicker = false
                openAppEditIndex = null
            },
            onDismiss = {
                showOpenAppPicker = false
                openAppEditIndex = null
            },
        )
    }

    if (showScriptDialog) {
        ScriptImportExportDialog(
            initialScript = AdMemoryManager.formatRouteScript(steps),
            onApplyScript = { raw ->
                AdMemoryManager.parseRouteScript(raw).fold(
                    onSuccess = { parsed ->
                        persistSteps(parsed)
                        showScriptDialog = false
                        null
                    },
                    onFailure = { err -> err.message ?: "Sintaxis inválida" },
                )
            },
            onDismiss = { showScriptDialog = false },
        )
    }

    if (showGuideDialog) {
        FeatureGuideDialog(onDismiss = { showGuideDialog = false })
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

@Composable
private fun ScriptStepCard(
    displayIndex: Int,
    step: LocalRouteStep,
    isDragging: Boolean,
    dragOffsetY: Float,
    loadTemplateBitmap: (String) -> Bitmap?,
    canDragReorder: Boolean,
    onDuplicate: () -> Unit,
    onEdit: () -> Unit,
    onConfigure: () -> Unit,
    onDelete: () -> Unit,
    onTest: () -> Unit,
    onDragStart: () -> Unit,
    onDragDelta: (Float) -> Unit,
    onDragEnd: () -> Unit,
) {
    val actionTitle = when (step.action) {
        "find_image" -> stringResource(R.string.step_type_find_image)
        "find_text" -> stringResource(R.string.step_type_find_text)
        "tap" -> stringResource(R.string.step_type_tap, step.x, step.y)
        "swipe" -> stringResource(R.string.step_type_swipe)
        "path" -> stringResource(R.string.step_type_path)
        "open_app" -> stringResource(R.string.step_type_open_app)
        "paste_text" -> stringResource(R.string.step_type_paste_text)
        "copy_text" -> stringResource(R.string.step_type_copy_text)
        "random_tap" -> stringResource(R.string.step_type_random_tap)
        "back" -> stringResource(R.string.step_type_back)
        "home" -> stringResource(R.string.step_type_home)
        "recent_close" -> stringResource(R.string.step_type_recent_close)
        "wait" -> stringResource(R.string.step_type_wait)
        else -> step.action.uppercase()
    }
    val actionIcon = when (step.action) {
        "find_image" -> Icons.Outlined.ImageSearch
        "find_text" -> Icons.Outlined.DocumentScanner
        "tap" -> Icons.Outlined.TouchApp
        "swipe" -> Icons.Outlined.Swipe
        "path" -> Icons.Outlined.Route
        "open_app" -> Icons.Outlined.GridView
        "paste_text" -> Icons.Outlined.ContentPaste
        "copy_text" -> Icons.Outlined.ContentCopy
        "random_tap" -> Icons.Outlined.Shuffle
        "back" -> Icons.AutoMirrored.Outlined.Undo
        "home" -> Icons.Outlined.Home
        "recent_close" -> Icons.Outlined.LayersClear
        else -> Icons.Outlined.Schedule
    }
    val subtitle = when (step.action) {
        "find_image" -> "image: (${step.x},${step.y}) · ≥${step.similarityPercent}%"
        "find_text" -> "ocr: \"${step.queryText.ifBlank { "sin texto" }}\""
        "tap" -> "coords: (${step.x},${step.y}) · ${formatStepDelay(step.delayMs)}"
        "swipe" -> "swipe: (${step.x},${step.y})→(${step.x2},${step.y2})"
        "path" -> "path: ${AdMemoryManager.parsePathPoints(step.pathPoints).size} pts · ${formatStepDelay(step.durationMs)}"
        "open_app" -> "package: ${step.targetPackage.ifBlank { "sin seleccionar" }}"
        "paste_text" -> if (step.queryText.isNotBlank()) "paste: \"${step.queryText}\"" else "paste: portapapeles"
        "copy_text" -> if (step.queryText.isNotBlank()) "copy: \"${step.queryText}\"" else "copy: nodo enfocado"
        "random_tap" -> "zona: (${step.x},${step.y})–(${step.x2},${step.y2})"
        "back" -> "GLOBAL_ACTION_BACK · ${formatStepDelay(step.delayMs)}"
        "home" -> "GLOBAL_ACTION_HOME · ${formatStepDelay(step.delayMs)}"
        "recent_close" -> "Recientes + swipe arriba"
        "wait" -> "retardo: ${formatStepDelay(step.delayMs)}"
        else -> formatStepDelay(step.delayMs)
    }

    val thumbnail = remember(step.imagePath) {
        if (step.action == "find_image" && step.imagePath.isNotBlank()) {
            loadTemplateBitmap(step.imagePath)?.asImageBitmap()
        } else {
            null
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.background.copy(alpha = if (isDragging) 0.96f else 0.72f),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .zIndex(if (isDragging) 10f else 0f)
            .graphicsLayer {
                translationY = dragOffsetY
                scaleX = if (isDragging) 1.02f else 1f
                scaleY = if (isDragging) 1.02f else 1f
            }
            .border(
                width = if (isDragging) 1.5.dp else 1.dp,
                color = if (isDragging) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(16.dp),
            ),
    ) {
        Column(modifier = Modifier.padding(top = 8.dp, bottom = 2.dp, start = 10.dp, end = 4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "$displayIndex",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.Bold,
                    )
                }

                if (thumbnail != null) {
                    Image(
                        bitmap = thumbnail,
                        contentDescription = stringResource(R.string.cd_step_thumbnail),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .border(1.5.dp, MaterialTheme.colorScheme.primary, CircleShape),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .border(1.5.dp, MaterialTheme.colorScheme.primary, CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)),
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
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = step.label.ifBlank { actionTitle },
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Text(
                            text = step.stepId.take(8),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            maxLines = 1,
                        )
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                modifier = Modifier.padding(top = 6.dp, end = 6.dp),
            )

            // Controles de la fila: Duplicar | Editar | Configurar | Eliminar | Probar | Arrastrar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDuplicate, modifier = Modifier.testTag("step_dup_${displayIndex - 1}")) {
                        Icon(
                            imageVector = Icons.Outlined.ContentCopy,
                            contentDescription = stringResource(R.string.cd_duplicate_step),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(onClick = onEdit, modifier = Modifier.testTag("step_edit_${displayIndex - 1}")) {
                        Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = stringResource(R.string.cd_edit_step),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(onClick = onConfigure, modifier = Modifier.testTag("step_config_${displayIndex - 1}")) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = stringResource(R.string.cd_configure_step),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.testTag("step_delete_${displayIndex - 1}")) {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = stringResource(R.string.cd_delete_step),
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(onClick = onTest, modifier = Modifier.testTag("step_test_${displayIndex - 1}")) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = stringResource(R.string.cd_test_step),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .pointerInput(canDragReorder, step.stepId) {
                            if (!canDragReorder) return@pointerInput
                            detectDragGestures(
                                onDragStart = { onDragStart() },
                                onDragEnd = { onDragEnd() },
                                onDragCancel = { onDragEnd() },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    onDragDelta(dragAmount.y)
                                },
                            )
                        }
                        .testTag("step_drag_${displayIndex - 1}"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DragHandle,
                        contentDescription = stringResource(R.string.cd_drag_reorder),
                        tint = if (canDragReorder) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }
}

private data class GridActionSpec(
    val id: String,
    val labelRes: Int,
    val icon: ImageVector,
)

@Composable
private fun SelectActionGrid3Col(
    onSelectAction: (String) -> Unit,
    onOpenGuide: () -> Unit,
) {
    val rows = listOf(
        listOf(
            GridActionSpec("tap", R.string.grid_action_tap, Icons.Outlined.TouchApp),
            GridActionSpec("find_image", R.string.grid_action_image, Icons.Outlined.ImageSearch),
            GridActionSpec("swipe", R.string.grid_action_swipe, Icons.Outlined.Swipe),
        ),
        listOf(
            GridActionSpec("wait", R.string.grid_action_delay, Icons.Outlined.Schedule),
            GridActionSpec("path", R.string.grid_action_path, Icons.Outlined.Route),
            GridActionSpec("back", R.string.grid_action_back, Icons.AutoMirrored.Outlined.Undo),
        ),
        listOf(
            GridActionSpec("open_app", R.string.grid_action_open_app, Icons.Outlined.GridView),
            GridActionSpec("home", R.string.grid_action_home, Icons.Outlined.Home),
            GridActionSpec("find_text", R.string.grid_action_ocr, Icons.Outlined.DocumentScanner),
        ),
        listOf(
            GridActionSpec("paste_text", R.string.grid_action_paste, Icons.Outlined.ContentPaste),
            GridActionSpec("copy_text", R.string.grid_action_copy, Icons.Outlined.ContentCopy),
            GridActionSpec("random_tap", R.string.grid_action_random, Icons.Outlined.Shuffle),
        ),
    )

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowItems.forEach { item ->
                    DarkLimeActionCard(
                        label = stringResource(item.labelRes),
                        icon = item.icon,
                        onClick = { onSelectAction(item.id) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("script_palette_${item.id}"),
                    )
                }
            }
        }
        // Fila 5: App reciente (1 col) + Guía de funciones > (2 cols destacada en verde lima)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DarkLimeActionCard(
                label = stringResource(R.string.grid_action_recent),
                icon = Icons.Outlined.LayersClear,
                onClick = { onSelectAction("recent_close") },
                modifier = Modifier
                    .weight(1f)
                    .testTag("script_palette_recent_close"),
            )
            GuideHighlightCard(
                onClick = onOpenGuide,
                modifier = Modifier
                    .weight(2f)
                    .testTag("script_palette_feature_guide"),
            )
        }
    }
}

@Composable
private fun DarkLimeActionCard(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
            .height(78.dp)
            .clip(RoundedCornerShape(14.dp))
            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 4.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .border(1.2.dp, MaterialTheme.colorScheme.primary, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun GuideHighlightCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val primary = MaterialTheme.colorScheme.primary
    val surface = MaterialTheme.colorScheme.surface
    Box(
        modifier = modifier
            .height(78.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(
                Brush.horizontalGradient(
                    colors = listOf(
                        primary.copy(alpha = 0.22f),
                        surface,
                    )
                )
            )
            .border(1.5.dp, primary, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.MenuBook,
                contentDescription = null,
                tint = primary,
                modifier = Modifier.size(28.dp),
            )
            Text(
                text = stringResource(R.string.grid_action_guide),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Start,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
            )
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}
