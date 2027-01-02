package com.example.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.AltRoute
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.GameRouteMemory
import com.example.data.GameTarget
import com.example.data.PreferencesManager
import com.example.network.GeminiVisionClient
import com.example.service.CycleSnapshot
import com.example.ui.AdAgentUiState
import com.example.ui.theme.JetBrainsMonoFontFamily
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ControlScreen(
    state: AdAgentUiState,
    cycleState: CycleSnapshot,
    onApiKeyChanged: (String) -> Unit,
    onModelSelected: (String) -> Unit,
    onSaveApiKey: () -> Unit,
    onOpenAddGameDialog: () -> Unit,
    onToggleGame: (GameTarget, Boolean) -> Unit,
    onUpdateGameProfileSettings: (GameTarget, Int, Long, String) -> Unit,
    onOpenRouteEditor: (GameTarget) -> Unit,
    onTestRoute: (GameTarget) -> Unit,
    onRemoveGame: (GameTarget) -> Unit,
    onLaunchGame: (String) -> Unit,
    onEnableCycle: () -> Unit,
    onStopCycle: () -> Unit,
    onRunCycleNow: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onRequestNotifications: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var apiKeyVisible by remember { mutableStateOf(false) }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            HeroStatusBanner(
                state = state,
                cycleState = cycleState,
            )

            CycleActionsCard(
                cycleEnabled = state.config.cycleEnabled,
                isRunning = cycleState.isRunning,
                onEnableCycle = onEnableCycle,
                onStopCycle = onStopCycle,
                onRunCycleNow = onRunCycleNow,
            )

            SystemPermissionsCard(
                accessibilityEnabled = state.accessibilityEnabled,
                overlayGranted = state.canDrawOverlays,
                exactAlarmGranted = state.canScheduleExactAlarm,
                batteryUnrestricted = state.ignoringBatteryOptimizations,
                notificationsGranted = state.notificationsGranted,
                onOpenAccessibility = onOpenAccessibilitySettings,
                onOpenOverlay = onOpenOverlaySettings,
                onOpenExactAlarm = onOpenExactAlarmSettings,
                onOpenBattery = onOpenBatterySettings,
                onRequestNotifications = onRequestNotifications,
            )

            DynamicGamesCard(
                games = state.config.games,
                gameRoutes = state.gameRoutes,
                appIcons = state.appIcons,
                onAddGameClick = onOpenAddGameDialog,
                onToggleGame = onToggleGame,
                onUpdateGameProfileSettings = onUpdateGameProfileSettings,
                onOpenRouteEditor = onOpenRouteEditor,
                onTestRoute = onTestRoute,
                onRemoveGame = onRemoveGame,
                onLaunchGame = onLaunchGame,
            )

            ApiKeyConfigCard(
                apiKey = state.apiKeyInput,
                selectedModel = state.selectedModel,
                apiKeyVisible = apiKeyVisible,
                onToggleApiKey = { apiKeyVisible = !apiKeyVisible },
                onApiKeyChanged = onApiKeyChanged,
                onModelSelected = onModelSelected,
                onSaveApiKey = onSaveApiKey,
            )

            LiveLogCard(cycleState = cycleState)

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun HeroStatusBanner(
    state: AdAgentUiState,
    cycleState: CycleSnapshot,
) {
    val isActive = state.config.cycleEnabled || cycleState.isRunning
    val accentColor by animateColorAsState(
        targetValue = when {
            cycleState.isRunning -> MaterialTheme.colorScheme.secondary
            state.config.cycleEnabled -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        label = "statusAccent",
    )

    val pulseAlpha = if (isActive) {
        val transition = rememberInfiniteTransition(label = "pulse")
        val anim by transition.animateFloat(
            initialValue = 0.4f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
            label = "pulseAlpha",
        )
        anim
    } else 1f

    val nextAlarmText = remember(state.config.cycleEnabled, state.config.nextAlarmEpochMs) {
        if (state.config.cycleEnabled && state.config.nextAlarmEpochMs > System.currentTimeMillis()) {
            SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(state.config.nextAlarmEpochMs))
        } else {
            null
        }
    }

    val statusText = when {
        cycleState.isRunning -> stringResource(R.string.status_running)
        state.config.cycleEnabled -> stringResource(R.string.status_active)
        else -> stringResource(R.string.status_idle)
    }

    val gradientBrush = Brush.linearGradient(
        colors = listOf(
            MaterialTheme.colorScheme.surfaceContainer,
            MaterialTheme.colorScheme.surface,
        )
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(gradientBrush)
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.7f),
                shape = RoundedCornerShape(24.dp),
            )
            .padding(20.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.displaySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.hero_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    color = accentColor.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier.padding(start = 8.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .alpha(pulseAlpha)
                                .background(accentColor, CircleShape)
                        )
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelMedium,
                            color = accentColor,
                            maxLines = 1,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                StatChip(
                    label = stringResource(R.string.next_alarm_label),
                    value = nextAlarmText ?: stringResource(R.string.no_alarm_scheduled),
                    modifier = Modifier.weight(1.3f),
                )
                StatChip(
                    label = stringResource(R.string.cycles_completed_label),
                    value = state.config.totalCyclesCompleted.toString(),
                    modifier = Modifier.weight(0.8f),
                )
                StatChip(
                    label = stringResource(R.string.patterns_label),
                    value = state.patterns.size.toString(),
                    modifier = Modifier.weight(0.9f),
                )
            }
        }
    }
}

@Composable
private fun StatChip(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.background.copy(alpha = 0.65f),
        shape = RoundedCornerShape(14.dp),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CycleActionsCard(
    cycleEnabled: Boolean,
    isRunning: Boolean,
    onEnableCycle: () -> Unit,
    onStopCycle: () -> Unit,
    onRunCycleNow: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(20.dp)),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.actions_title),
                style = MaterialTheme.typography.titleMedium,
            )

            Button(
                onClick = onEnableCycle,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("enable_cycle_button"),
                shape = RoundedCornerShape(14.dp),
            ) {
                Icon(imageVector = Icons.Filled.Schedule, contentDescription = null)
                Spacer(modifier = Modifier.size(8.dp))
                Text(text = stringResource(R.string.btn_enable_cycle))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FilledTonalButton(
                    onClick = onRunCycleNow,
                    enabled = !isRunning,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("test_cycle_button"),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Icon(imageVector = Icons.Filled.PlayArrow, contentDescription = null)
                    Spacer(modifier = Modifier.size(4.dp))
                    Text(
                        text = stringResource(R.string.btn_test_cycle),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                OutlinedButton(
                    onClick = onStopCycle,
                    enabled = cycleEnabled || isRunning,
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                    modifier = Modifier
                        .weight(0.85f)
                        .testTag("stop_cycle_button"),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Icon(imageVector = Icons.Filled.Stop, contentDescription = null)
                    Spacer(modifier = Modifier.size(4.dp))
                    Text(
                        text = stringResource(R.string.btn_stop_cycle),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun SystemPermissionsCard(
    accessibilityEnabled: Boolean,
    overlayGranted: Boolean,
    exactAlarmGranted: Boolean,
    batteryUnrestricted: Boolean,
    notificationsGranted: Boolean,
    onOpenAccessibility: () -> Unit,
    onOpenOverlay: () -> Unit,
    onOpenExactAlarm: () -> Unit,
    onOpenBattery: () -> Unit,
    onRequestNotifications: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(20.dp)),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.permissions_title),
                style = MaterialTheme.typography.titleMedium,
            )

            PermissionRow(
                icon = Icons.Outlined.AccessibilityNew,
                title = stringResource(R.string.accessibility_title),
                statusText = stringResource(
                    if (accessibilityEnabled) R.string.accessibility_active else R.string.accessibility_pending
                ),
                isGranted = accessibilityEnabled,
                onClick = onOpenAccessibility,
                testTag = "accessibility_shortcut_button",
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            PermissionRow(
                icon = Icons.Outlined.Layers,
                title = stringResource(R.string.overlay_title),
                statusText = stringResource(
                    if (overlayGranted) R.string.overlay_granted else R.string.overlay_pending
                ),
                isGranted = overlayGranted,
                onClick = onOpenOverlay,
                testTag = "overlay_shortcut_button",
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            PermissionRow(
                icon = Icons.Outlined.Alarm,
                title = stringResource(R.string.exact_alarm_title),
                statusText = stringResource(
                    if (exactAlarmGranted) R.string.exact_alarm_granted else R.string.exact_alarm_pending
                ),
                isGranted = exactAlarmGranted,
                onClick = onOpenExactAlarm,
                testTag = "exact_alarm_shortcut_button",
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            PermissionRow(
                icon = Icons.Outlined.BatteryChargingFull,
                title = stringResource(R.string.battery_title),
                statusText = stringResource(
                    if (batteryUnrestricted) R.string.battery_unrestricted else R.string.battery_desc
                ),
                isGranted = batteryUnrestricted,
                onClick = onOpenBattery,
                testTag = "battery_shortcut_button",
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            PermissionRow(
                icon = Icons.Outlined.Notifications,
                title = stringResource(R.string.notifications_title),
                statusText = stringResource(
                    if (notificationsGranted) R.string.notifications_granted else R.string.notifications_pending
                ),
                isGranted = notificationsGranted,
                onClick = onRequestNotifications,
                testTag = "notifications_shortcut_button",
            )
        }
    }
}

@Composable
private fun PermissionRow(
    icon: ImageVector,
    title: String,
    statusText: String,
    isGranted: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    val badgeColor = if (isGranted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            color = badgeColor.copy(alpha = 0.14f),
            shape = RoundedCornerShape(12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = badgeColor,
                modifier = Modifier.padding(10.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color = badgeColor,
            )
        }
        FilledTonalButton(
            onClick = onClick,
            modifier = Modifier.testTag(testTag),
            shape = RoundedCornerShape(12.dp),
        ) {
            Text(text = stringResource(R.string.launch_game))
        }
    }
}

@Composable
private fun DynamicGamesCard(
    games: List<GameTarget>,
    gameRoutes: List<GameRouteMemory>,
    appIcons: Map<String, ImageBitmap>,
    onAddGameClick: () -> Unit,
    onToggleGame: (GameTarget, Boolean) -> Unit,
    onUpdateGameProfileSettings: (GameTarget, Int, Long, String) -> Unit,
    onOpenRouteEditor: (GameTarget) -> Unit,
    onTestRoute: (GameTarget) -> Unit,
    onRemoveGame: (GameTarget) -> Unit,
    onLaunchGame: (String) -> Unit,
) {
    val enabledCount = remember(games) { games.count { it.enabled } }
    val routesByPkg = remember(gameRoutes) {
        gameRoutes.associateBy { it.packageName.lowercase() }
    }
    var editingGame by remember { mutableStateOf<GameTarget?>(null) }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(20.dp)),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.games_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = stringResource(R.string.games_count_format, enabledCount, games.size),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }

                FilledTonalButton(
                    onClick = onAddGameClick,
                    modifier = Modifier.testTag("add_game_button"),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.size(4.dp))
                    Text(text = stringResource(R.string.btn_add_game))
                }
            }

            if (games.isEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.SportsEsports,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp),
                        )
                        Text(
                            text = stringResource(R.string.games_empty_title),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            text = stringResource(R.string.games_empty_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                games.forEach { game ->
                    GameRowItem(
                        game = game,
                        route = routesByPkg[game.packageName.lowercase()],
                        icon = appIcons[game.packageName],
                        onToggle = { checked -> onToggleGame(game, checked) },
                        onTestRoute = { onTestRoute(game) },
                        onEditFixedRoute = { onOpenRouteEditor(game) },
                        onEditSettings = { editingGame = game },
                        onRemove = { onRemoveGame(game) },
                    )
                }
            }
        }
    }

    val target = editingGame
    if (target != null) {
        GameProfileSettingsDialog(
            game = target,
            onSave = { repeats, delayMs, newRules ->
                onUpdateGameProfileSettings(target, repeats, delayMs, newRules)
                editingGame = null
            },
            onLaunch = { onLaunchGame(target.packageName) },
            onDismiss = { editingGame = null },
        )
    }
}

@Composable
private fun GameRowItem(
    game: GameTarget,
    route: GameRouteMemory?,
    icon: ImageBitmap?,
    onToggle: (Boolean) -> Unit,
    onTestRoute: () -> Unit,
    onEditFixedRoute: () -> Unit,
    onEditSettings: () -> Unit,
    onRemove: () -> Unit,
) {
    val fixedStepsCount = route?.fixedUserRoute?.size ?: 0
    val adCoordsLabel = route?.adButtonCoords?.takeIf { it.isNotBlank() }
        ?: route?.adButtonTap?.let { "(${it.x},${it.y})" }.orEmpty()
    val borderColor = if (game.enabled) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }

    Surface(
        color = MaterialTheme.colorScheme.background.copy(alpha = 0.72f),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, borderColor, RoundedCornerShape(18.dp)),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .border(
                            width = 1.5.dp,
                            color = if (game.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            shape = CircleShape,
                        )
                        .background(MaterialTheme.colorScheme.surfaceContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    if (icon != null) {
                        Image(
                            bitmap = icon,
                            contentDescription = game.displayName,
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .alpha(if (game.enabled) 1f else 0.45f),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.SportsEsports,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .size(24.dp)
                                .alpha(if (game.enabled) 1f else 0.45f),
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = game.displayName,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (game.enabled) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = buildString {
                            if (fixedStepsCount == 1) {
                                append(stringResource(R.string.fixed_route_badge_single))
                            } else if (fixedStepsCount > 1) {
                                append(stringResource(R.string.fixed_route_badge_format, fixedStepsCount))
                            } else {
                                append(stringResource(R.string.profile_no_script))
                            }
                            if (game.repeatCount > 1) {
                                append(" · x${game.repeatCount}")
                            }
                            if (adCoordsLabel.isNotBlank()) {
                                append(" · $adCoordsLabel")
                            }
                        },
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = if (fixedStepsCount > 0) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Switch(
                    checked = game.enabled,
                    onCheckedChange = onToggle,
                    modifier = Modifier.testTag("game_switch_${game.packageName}"),
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            // Fila directa de iconos estilo Image Clicker: ▶ | ✎ | ⚙ | 🗑 (todos con target táctil 48.dp)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (game.instructions.isNotBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                            shape = RoundedCornerShape(999.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.rules_badge_short),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    } else {
                        Text(
                            text = game.packageName.substringAfterLast('.'),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 110.dp),
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onTestRoute,
                        enabled = fixedStepsCount > 0,
                        modifier = Modifier.testTag("test_route_button_${game.packageName}"),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(
                                    if (fixedStepsCount > 0) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerHighest
                                    }
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.PlayArrow,
                                contentDescription = stringResource(R.string.btn_test_route),
                                tint = if (fixedStepsCount > 0) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                },
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    IconButton(
                        onClick = onEditFixedRoute,
                        modifier = Modifier.testTag("fixed_route_button_${game.packageName}"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = stringResource(R.string.cd_edit_fixed_route),
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(
                        onClick = onEditSettings,
                        modifier = Modifier.testTag("game_rules_${game.packageName}"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = stringResource(R.string.cd_profile_settings),
                            tint = if (game.instructions.isNotBlank() || game.repeatCount > 1) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(
                        onClick = onRemove,
                        modifier = Modifier.testTag("game_delete_${game.packageName}"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = stringResource(R.string.cd_delete_game),
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GameProfileSettingsDialog(
    game: GameTarget,
    onSave: (repeatCount: Int, defaultDelayMs: Long, instructions: String) -> Unit,
    onLaunch: () -> Unit,
    onDismiss: () -> Unit,
) {
    var repeatText by remember(game.packageName) { mutableStateOf(game.repeatCount.toString()) }
    var delaySecText by remember(game.packageName) {
        val sec = game.defaultDelayMs / 1000.0
        mutableStateOf(if (sec % 1.0 == 0.0) sec.toInt().toString() else sec.toString())
    }
    var rulesText by remember(game.packageName) { mutableStateOf(game.instructions) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(text = stringResource(R.string.profile_settings_title))
                    Text(
                        text = game.displayName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                IconButton(onClick = onLaunch) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                        contentDescription = stringResource(R.string.cd_launch_game),
                        tint = MaterialTheme.colorScheme.secondary,
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = repeatText,
                        onValueChange = { repeatText = it.filter { ch -> ch.isDigit() } },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        label = { Text(stringResource(R.string.profile_repeats_label)) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("profile_repeats_input"),
                    )
                    OutlinedTextField(
                        value = delaySecText,
                        onValueChange = { delaySecText = it },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        label = { Text(stringResource(R.string.profile_delay_label)) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("profile_delay_input"),
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                OutlinedButton(
                    onClick = { rulesText = PreferencesManager.MILLION_LORDS_PRESET_RULES },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("load_million_lords_rules_button"),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text(stringResource(R.string.rules_preset_million_lords))
                }

                OutlinedTextField(
                    value = rulesText,
                    onValueChange = { rulesText = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(150.dp)
                        .testTag("game_instructions_input"),
                    label = { Text(stringResource(R.string.rules_field_label)) },
                    placeholder = { Text(stringResource(R.string.rules_field_hint)) },
                    maxLines = 8,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val repeats = (repeatText.toIntOrNull() ?: 1).coerceIn(1, 50)
                    val delayMs = ((delaySecText.replace(',', '.').toDoubleOrNull() ?: 1.5) * 1_000.0)
                        .toLong().coerceIn(200L, 60_000L)
                    onSave(repeats, delayMs, rulesText)
                },
                modifier = Modifier.testTag("save_game_rules_button"),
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
private fun ApiKeyConfigCard(
    apiKey: String,
    selectedModel: String,
    apiKeyVisible: Boolean,
    onToggleApiKey: () -> Unit,
    onApiKeyChanged: (String) -> Unit,
    onModelSelected: (String) -> Unit,
    onSaveApiKey: () -> Unit,
) {
    var modelMenuExpanded by remember { mutableStateOf(false) }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(20.dp)),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.config_title),
                style = MaterialTheme.typography.titleMedium,
            )

            Box(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = selectedModel,
                    onValueChange = {},
                    readOnly = true,
                    singleLine = true,
                    label = { Text(stringResource(R.string.model_label)) },
                    supportingText = { Text(stringResource(R.string.model_helper)) },
                    leadingIcon = { Icon(Icons.Outlined.AutoAwesome, contentDescription = null) },
                    trailingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.ArrowDropDown,
                            contentDescription = null,
                        )
                    },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = JetBrainsMonoFontFamily
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("model_dropdown"),
                )
                // Overlay transparent clickable target covering the full text field
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .padding(bottom = 20.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { modelMenuExpanded = true }
                )
                DropdownMenu(
                    expanded = modelMenuExpanded,
                    onDismissRequest = { modelMenuExpanded = false },
                ) {
                    GeminiVisionClient.SUPPORTED_MODELS.forEach { model ->
                        val isSelected = model == selectedModel
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = model,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontFamily = JetBrainsMonoFontFamily
                                    ),
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                )
                            },
                            trailingIcon = if (isSelected) {
                                {
                                    Icon(
                                        imageVector = Icons.Outlined.Check,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            } else null,
                            onClick = {
                                modelMenuExpanded = false
                                onModelSelected(model)
                            },
                            modifier = Modifier.testTag("model_option_$model"),
                        )
                    }
                }
            }

            OutlinedTextField(
                value = apiKey,
                onValueChange = onApiKeyChanged,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("api_key_input"),
                singleLine = true,
                label = { Text(stringResource(R.string.api_key_label)) },
                placeholder = { Text(stringResource(R.string.api_key_hint)) },
                supportingText = { Text(stringResource(R.string.api_key_helper)) },
                leadingIcon = { Icon(Icons.Outlined.Key, contentDescription = null) },
                trailingIcon = {
                    IconButton(onClick = onToggleApiKey) {
                        Icon(
                            imageVector = if (apiKeyVisible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = stringResource(R.string.cd_toggle_api_key),
                        )
                    }
                },
                visualTransformation = if (apiKeyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )

            FilledTonalButton(
                onClick = onSaveApiKey,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("save_config_button"),
                shape = RoundedCornerShape(14.dp),
            ) {
                Icon(imageVector = Icons.Outlined.Save, contentDescription = null)
                Spacer(modifier = Modifier.size(8.dp))
                Text(stringResource(R.string.save_api_key))
            }
        }
    }
}

@Composable
private fun LiveLogCard(cycleState: CycleSnapshot) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(20.dp)),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.live_log_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                if (cycleState.stepIndex > 0 || cycleState.currentBalance >= 0) {
                    val balText = if (cycleState.currentBalance >= 0) cycleState.currentBalance.toString() else "—"
                    val statePrefix = if (cycleState.isRunning) "Ejecutando • " else ""
                    Text(
                        text = "${statePrefix}Paso ${cycleState.stepIndex} • Saldo: $balText",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.background,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (cycleState.logs.isEmpty()) {
                    Text(
                        text = stringResource(R.string.live_log_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp),
                    )
                } else {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        cycleState.logs.reversed().take(10).forEach { entry ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = entry.timestamp,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = entry.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
