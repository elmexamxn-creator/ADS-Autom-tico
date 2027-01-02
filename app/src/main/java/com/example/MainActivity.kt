package com.example

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FactCheck
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.FactCheck
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.AdAgentTab
import com.example.ui.AdAgentViewModel
import com.example.ui.components.AppPickerDialog
import com.example.ui.screens.AuditScreen
import com.example.ui.screens.ControlScreen
import com.example.ui.screens.MemoryScreen
import com.example.ui.screens.ScriptEditorScreen
import com.example.ui.screens.VisionScreen
import com.example.ui.theme.AdAgentTheme
import com.example.ui.theme.ObsidianBg

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(ObsidianBg.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb()),
        )
        setContent {
            AdAgentTheme(darkTheme = true) {
                AdAgentApp()
            }
        }
    }
}

@Composable
fun AdAgentApp(
    viewModel: AdAgentViewModel = viewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val cycleState by viewModel.cycleState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showAddGameDialog by remember { mutableStateOf(false) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermissions()
                viewModel.refreshMemory()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = { viewModel.refreshPermissions() },
    )

    LaunchedEffect(uiState.snackbarMessage) {
        val msg = uiState.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearSnackbar()
    }

    val editingGame = uiState.editingRouteGame

    BackHandler(enabled = editingGame != null) {
        viewModel.closeRouteEditor()
    }

    BackHandler(enabled = editingGame == null && uiState.selectedTab != AdAgentTab.CONTROL) {
        viewModel.selectTab(AdAgentTab.CONTROL)
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                if (!useRail && editingGame == null) {
                    AdAgentBottomBar(
                        selectedTab = uiState.selectedTab,
                        onSelectTab = viewModel::selectTab,
                    )
                }
            },
        ) { innerPadding ->
            if (editingGame != null) {
                val activeRoute = remember(uiState.gameRoutes, editingGame.packageName) {
                    uiState.gameRoutes.firstOrNull {
                        it.packageName.equals(editingGame.packageName, ignoreCase = true)
                    }
                }
                ScriptEditorScreen(
                    game = editingGame,
                    route = activeRoute,
                    installedApps = uiState.installedApps,
                    loadTemplateBitmap = viewModel::loadTemplateBitmap,
                    onSaveSteps = { steps, adCoords ->
                        viewModel.saveFixedRouteSteps(editingGame, steps, adCoords)
                    },
                    onUpdateProfileSettings = { repeatCount, defaultDelayMs, instructions ->
                        viewModel.updateGameProfileSettings(
                            editingGame,
                            repeatCount,
                            defaultDelayMs,
                            instructions,
                        )
                    },
                    onDeleteTemplateFile = viewModel::deleteTemplateFile,
                    onDeleteRoute = { viewModel.deleteFixedUserRoute(editingGame) },
                    onRecordLive = { viewModel.startRecordingRoute(editingGame) },
                    onTestRoute = { viewModel.testFixedRoute(editingGame) },
                    onTestSingleStep = { step -> viewModel.testSingleRouteStep(editingGame, step) },
                    onBack = viewModel::closeRouteEditor,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                )
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    if (useRail) {
                        AdAgentNavRail(
                            selectedTab = uiState.selectedTab,
                            onSelectTab = viewModel::selectTab,
                        )
                    }
                    Box(modifier = Modifier.weight(1f)) {
                        when (uiState.selectedTab) {
                            AdAgentTab.CONTROL -> ControlScreen(
                                state = uiState,
                                cycleState = cycleState,
                                onApiKeyChanged = viewModel::onApiKeyChanged,
                                onModelSelected = viewModel::onModelSelected,
                                onSaveApiKey = viewModel::saveApiKey,
                                onOpenAddGameDialog = { showAddGameDialog = true },
                                onToggleGame = viewModel::toggleGame,
                                onUpdateGameProfileSettings = viewModel::updateGameProfileSettings,
                                onOpenRouteEditor = viewModel::openRouteEditor,
                                onTestRoute = viewModel::testFixedRoute,
                                onRemoveGame = viewModel::removeGame,
                                onLaunchGame = viewModel::launchGame,
                                onEnableCycle = viewModel::enableHourlyCycle,
                                onStopCycle = viewModel::stopHourlyCycle,
                                onRunCycleNow = viewModel::runSingleCycleNow,
                            onOpenAccessibilitySettings = viewModel::openAccessibilitySettings,
                            onOpenOverlaySettings = viewModel::openOverlaySettings,
                            onOpenExactAlarmSettings = viewModel::openExactAlarmSettings,
                            onOpenBatterySettings = viewModel::openBatteryOptimizationSettings,
                            onRequestNotifications = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    viewModel.refreshPermissions()
                                }
                            },
                        )

                        AdAgentTab.VISION -> VisionScreen(
                            cycleState = cycleState,
                            accessibilityEnabled = uiState.accessibilityEnabled,
                            modelName = uiState.selectedModel,
                            onOpenAccessibilitySettings = viewModel::openAccessibilitySettings,
                            onRunCycleNow = viewModel::runSingleCycleNow,
                            onStopCycle = viewModel::stopHourlyCycle,
                        )

                        AdAgentTab.AUDIT -> AuditScreen(
                            entries = cycleState.auditEntries,
                            onClearAllHistoryAndRoutes = viewModel::clearAllHistoryAndOldRoutes,
                        )

                        AdAgentTab.MEMORY -> MemoryScreen(
                            patterns = uiState.patterns,
                            gameRoutes = uiState.gameRoutes,
                            rawJson = uiState.rawMemoryJson,
                            onDeletePattern = viewModel::deletePattern,
                            onDeleteRoute = viewModel::deleteGameRoute,
                            onClearMemory = viewModel::clearAllMemory,
                            onJsonCopied = {
                                viewModel.showMessage("JSON copiado al portapapeles")
                            },
                        )
                        }
                    }
                }
            }
        }
    }

    if (showAddGameDialog) {
        AppPickerDialog(
            apps = uiState.installedApps,
            onAddGame = { pkg, name ->
                val added = viewModel.addGame(pkg, name)
                if (added) showAddGameDialog = false
            },
            onDismiss = { showAddGameDialog = false },
        )
    }
}

@Composable
private fun AdAgentBottomBar(
    selectedTab: AdAgentTab,
    onSelectTab: (AdAgentTab) -> Unit,
) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
        AdAgentTab.entries.forEach { tab ->
            val selected = selectedTab == tab
            NavigationBarItem(
                selected = selected,
                onClick = { onSelectTab(tab) },
                icon = {
                    Icon(
                        imageVector = tabIcon(tab, selected),
                        contentDescription = tabLabel(tab),
                    )
                },
                label = { Text(tabLabel(tab)) },
                modifier = Modifier.testTag("nav_${tab.name.lowercase()}"),
            )
        }
    }
}

@Composable
private fun AdAgentNavRail(
    selectedTab: AdAgentTab,
    onSelectTab: (AdAgentTab) -> Unit,
) {
    NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
        AdAgentTab.entries.forEach { tab ->
            val selected = selectedTab == tab
            NavigationRailItem(
                selected = selected,
                onClick = { onSelectTab(tab) },
                icon = {
                    Icon(
                        imageVector = tabIcon(tab, selected),
                        contentDescription = tabLabel(tab),
                    )
                },
                label = { Text(tabLabel(tab)) },
                modifier = Modifier.testTag("rail_${tab.name.lowercase()}"),
            )
        }
    }
}

@Composable
private fun tabLabel(tab: AdAgentTab): String = when (tab) {
    AdAgentTab.CONTROL -> stringResource(R.string.nav_control)
    AdAgentTab.VISION -> stringResource(R.string.nav_vision)
    AdAgentTab.AUDIT -> stringResource(R.string.nav_audit)
    AdAgentTab.MEMORY -> stringResource(R.string.nav_memory)
}

private fun tabIcon(tab: AdAgentTab, selected: Boolean) = when (tab) {
    AdAgentTab.CONTROL -> if (selected) Icons.Filled.Tune else Icons.Outlined.Tune
    AdAgentTab.VISION -> if (selected) Icons.Filled.Radar else Icons.Outlined.Radar
    AdAgentTab.AUDIT -> if (selected) Icons.Filled.FactCheck else Icons.Outlined.FactCheck
    AdAgentTab.MEMORY -> if (selected) Icons.Filled.Memory else Icons.Outlined.Memory
}
