package com.example.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.network.VisionDecision
import com.example.service.CycleSnapshot
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun VisionScreen(
    cycleState: CycleSnapshot,
    accessibilityEnabled: Boolean,
    modelName: String,
    onOpenAccessibilitySettings: () -> Unit,
    onRunCycleNow: () -> Unit,
    onStopCycle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val statusColor = if (accessibilityEnabled) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.tertiary
    }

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
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.vision_title),
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    text = stringResource(R.string.vision_subtitle, modelName),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Live service status bar
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp)),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .background(statusColor, CircleShape)
                        )
                        Text(
                            text = stringResource(
                                if (accessibilityEnabled) R.string.live_service_on else R.string.live_service_off
                            ),
                            style = MaterialTheme.typography.titleSmall,
                            color = statusColor,
                        )
                    }

                    val balText = if (cycleState.currentBalance >= 0) cycleState.currentBalance.toString() else "—"
                    val runLabel = if (cycleState.isRunning) "Ejecutando" else "En espera"
                    Text(
                        text = stringResource(R.string.live_progress_format, runLabel, cycleState.stepIndex, balText),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
            }

            // Quick autonomous action row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!accessibilityEnabled) {
                    Button(
                        onClick = onOpenAccessibilitySettings,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("live_open_accessibility_button"),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Icon(Icons.Outlined.AccessibilityNew, contentDescription = null)
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(stringResource(R.string.btn_open_accessibility))
                    }
                } else {
                    FilledTonalButton(
                        onClick = onRunCycleNow,
                        enabled = !cycleState.isRunning,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("live_run_cycle_button"),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null)
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(stringResource(R.string.btn_test_cycle))
                    }
                    OutlinedButton(
                        onClick = onStopCycle,
                        enabled = cycleState.isRunning,
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                        modifier = Modifier
                            .weight(0.75f)
                            .testTag("live_stop_cycle_button"),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Icon(Icons.Filled.Stop, contentDescription = null)
                        Spacer(modifier = Modifier.size(4.dp))
                        Text(stringResource(R.string.btn_stop_cycle))
                    }
                }
            }

            LiveScreenshotCard(
                bitmap = cycleState.latestScreenshot,
                decision = cycleState.latestDecision,
            )

            if (cycleState.latestDecision != null) {
                LiveDecisionCard(decision = cycleState.latestDecision)
            }

            ShortTermAttemptsCard(attempts = cycleState.recentAttempts)

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun LiveScreenshotCard(
    bitmap: Bitmap?,
    decision: VisionDecision?,
) {
    val targetColor = MaterialTheme.colorScheme.primary
    val secondaryColor = MaterialTheme.colorScheme.secondary

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(22.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(22.dp)),
    ) {
        if (bitmap == null || bitmap.isRecycled) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 40.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Radar,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(14.dp)
                            .size(32.dp),
                    )
                }
                Text(
                    text = stringResource(R.string.vision_empty_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = stringResource(R.string.vision_empty_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            val aspectRatio = remember(bitmap) {
                (bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1).toFloat()).coerceIn(0.45f, 2.2f)
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.background)
                    .aspectRatio(aspectRatio),
            ) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = stringResource(R.string.cd_screenshot_preview),
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize(),
                )
                if (decision != null && decision.action == "tap") {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val cx = (decision.x / 1000f) * size.width
                        val cy = (decision.y / 1000f) * size.height
                        val center = Offset(cx, cy)
                        drawCircle(
                            color = targetColor.copy(alpha = 0.25f),
                            radius = 34.dp.toPx(),
                            center = center,
                        )
                        drawCircle(
                            color = targetColor,
                            radius = 18.dp.toPx(),
                            center = center,
                            style = Stroke(width = 3.dp.toPx()),
                        )
                        drawCircle(
                            color = secondaryColor,
                            radius = 5.dp.toPx(),
                            center = center,
                        )
                        drawLine(
                            color = targetColor,
                            start = Offset(cx - 28.dp.toPx(), cy),
                            end = Offset(cx + 28.dp.toPx(), cy),
                            strokeWidth = 2.dp.toPx(),
                        )
                        drawLine(
                            color = targetColor,
                            start = Offset(cx, cy - 28.dp.toPx()),
                            end = Offset(cx, cy + 28.dp.toPx()),
                            strokeWidth = 2.dp.toPx(),
                        )
                    }
                } else if (decision != null && decision.action == "swipe") {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val start = Offset(
                            x = (decision.x / 1000f) * size.width,
                            y = (decision.y / 1000f) * size.height,
                        )
                        val end = Offset(
                            x = (decision.x2 / 1000f) * size.width,
                            y = (decision.y2 / 1000f) * size.height,
                        )
                        drawLine(
                            color = secondaryColor,
                            start = start,
                            end = end,
                            strokeWidth = 5.dp.toPx(),
                        )
                        drawCircle(
                            color = secondaryColor,
                            radius = 10.dp.toPx(),
                            center = start,
                        )
                        drawCircle(
                            color = targetColor,
                            radius = 14.dp.toPx(),
                            center = end,
                            style = Stroke(width = 3.dp.toPx()),
                        )
                        drawCircle(
                            color = targetColor,
                            radius = 5.dp.toPx(),
                            center = end,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveDecisionCard(decision: VisionDecision) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f), RoundedCornerShape(20.dp)),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.vision_result_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(999.dp),
                ) {
                    Text(
                        text = decision.action.uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            Text(
                text = decision.reason,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val balLabel = if (decision.currencyBalance >= 0) "${decision.currencyBalance}" else "—"
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                    shape = RoundedCornerShape(999.dp),
                ) {
                    Text(
                        text = "Saldo: $balLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
                if (decision.cooldownActive) {
                    val cdText = if (decision.cooldownSecondsRemaining > 0) {
                        val mins = decision.cooldownSecondsRemaining / 60
                        val secs = decision.cooldownSecondsRemaining % 60
                        if (mins > 0) "Enfriamiento: ${mins}m ${secs}s" else "Enfriamiento: ${secs}s"
                    } else {
                        "Enfriamiento activo"
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f),
                        shape = RoundedCornerShape(999.dp),
                    ) {
                        Text(
                            text = cdText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (decision.action == "swipe") {
                        stringResource(
                            R.string.analysis_swipe_coords,
                            decision.x,
                            decision.y,
                            decision.x2,
                            decision.y2,
                        )
                    } else {
                        stringResource(R.string.analysis_coords, decision.x, decision.y)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary,
                )
                Text(
                    text = stringResource(R.string.compressed_info, decision.compressedSizeKb),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Surface(
                color = MaterialTheme.colorScheme.background,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = decision.rawJson,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
    }
}

@Composable
private fun ShortTermAttemptsCard(attempts: List<String>) {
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
            Text(
                text = stringResource(R.string.short_term_memory_title),
                style = MaterialTheme.typography.titleSmall,
            )
            if (attempts.isEmpty()) {
                Text(
                    text = stringResource(R.string.short_term_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                attempts.forEachIndexed { idx, attempt ->
                    Text(
                        text = "${idx + 1}. $attempt",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}
