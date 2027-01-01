package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.data.PreferencesManager
import com.example.receiver.HourlyAlarmReceiver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class CycleForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null
    private var partialWakeLock: PowerManager.WakeLock? = null
    private var screenWakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_CYCLE -> {
                activeJob?.cancel()
                releaseAllWakeLocks()
                CycleStateHolder.finishCycle("Ciclo autónomo detenido. WakeLocks liberados.")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RUN_CYCLE, null -> {
                val source = intent?.getStringExtra(EXTRA_SOURCE) ?: "manual"
                promoteToForeground("Despertando pantalla e iniciando ciclo ($source)…")
                startAutonomousCycleJob(source)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        activeJob?.cancel()
        releaseAllWakeLocks()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startAutonomousCycleJob(source: String) {
        if (activeJob?.isActive == true) {
            CycleStateHolder.appendLog("Ya hay un ciclo autónomo en curso.")
            return
        }

        activeJob = serviceScope.launch {
            acquireCycleWakeLocks(launchBridge = source == "alarm")
            try {
                val prefs = PreferencesManager(this@CycleForegroundService)
                val config = prefs.loadConfig()
                val enabledGames = config.enabledGames

                if (config.apiKey.isBlank()) {
                    val msg = "Falta la Gemini API Key. Configúrala en Control."
                    CycleStateHolder.finishCycle(msg)
                    postCompletionNotification(msg)
                    return@launch
                }

                if (enabledGames.isEmpty()) {
                    val msg = "No hay juegos activos en la lista. Agrega o activa al menos uno."
                    CycleStateHolder.finishCycle(msg)
                    postCompletionNotification(msg)
                    return@launch
                }

                val accessibilityService = AdAgentAccessibilityService.instance
                if (accessibilityService == null) {
                    val msg = "Servicio de Accesibilidad inactivo. Actívalo en Ajustes de Accesibilidad."
                    CycleStateHolder.finishCycle(msg)
                    postCompletionNotification(msg)
                    return@launch
                }

                val header = if (source == "alarm") {
                    "Ciclo horario autónomo iniciado"
                } else {
                    "Ciclo autónomo de prueba iniciado"
                }
                CycleStateHolder.startCycle(
                    status = "$header (${enabledGames.size} juegos · ${config.modelName})",
                    totalGames = enabledGames.size,
                )
                updateNotification("$header…")

                val outcome = accessibilityService.runAutonomousCycle(
                    games = enabledGames,
                    apiKey = config.apiKey,
                    modelName = config.modelName,
                    onStatusUpdate = { status -> updateNotification(status) },
                )

                // Si se activó apagado de seguridad por ruta fija desfasada / pantalla prohibida 2 veces,
                // NO reprogramar alarmas y liberar WakeLocks inmediatamente.
                if (outcome.safetyShutdown) {
                    HourlyAlarmReceiver.cancelCycle(this@CycleForegroundService)
                    accessibilityService.returnHome()
                    releaseAllWakeLocks()
                    val safetyMsg = outcome.safetyMessage.ifBlank {
                        "SEGURIDAD: Ruta fija desfasada o pantalla prohibida detectada 2 veces. Agente apagado para proteger la cuenta."
                    }
                    CycleStateHolder.finishCycle(safetyMsg)
                    postCompletionNotification(safetyMsg)
                    return@launch
                }

                // Salida limpia al escritorio + reprogramación exacta + liberación inmediata de WakeLocks
                accessibilityService.returnHome()
                val totalCycles = prefs.recordCycleCompleted()
                val dynamicDelay = outcome.nextAlarmDelaySeconds
                val nextLabel = if (dynamicDelay != null && dynamicDelay > 0L) {
                    HourlyAlarmReceiver.scheduleNextCycleInSeconds(this@CycleForegroundService, dynamicDelay)
                    val mins = dynamicDelay / 60L
                    val secs = dynamicDelay % 60L
                    if (mins > 0L) "${mins}m ${secs}s" else "${secs}s"
                } else {
                    HourlyAlarmReceiver.scheduleNextCycle(
                        this@CycleForegroundService,
                        HourlyAlarmReceiver.INTERVAL_MINUTES,
                    )
                    "60 min"
                }
                releaseAllWakeLocks()

                val summary = "Ciclo #$totalCycles completado (${outcome.processedGames}/${enabledGames.size} juegos). Pantalla liberada · próxima alarma en $nextLabel."
                CycleStateHolder.finishCycle(summary)
                postCompletionNotification(summary)
            } catch (_: CancellationException) {
                CycleStateHolder.finishCycle("Ciclo autónomo cancelado. Pantalla liberada.")
            } catch (e: Exception) {
                val errMsg = "Error en ciclo autónomo: ${e.localizedMessage ?: "desconocido"}"
                CycleStateHolder.finishCycle(errMsg)
                postCompletionNotification(errMsg)
            } finally {
                releaseAllWakeLocks()
                stopForeground(STOP_FOREGROUND_DETACH)
                stopSelf()
            }
        }
    }

    private fun promoteToForeground(text: String) {
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun postCompletionNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.notif_title_ready))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openAppPendingIntent())
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        manager.notify(NOTIFICATION_DONE_ID, notification)
    }

    private fun buildNotification(text: String): Notification {
        val stopIntent = Intent(this, CycleForegroundService::class.java).apply {
            action = ACTION_STOP_CYCLE
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            STOP_REQUEST_CODE,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.notif_title_running))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppPendingIntent())
            .addAction(0, getString(R.string.notif_action_stop), stopPendingIntent)
            .build()
    }

    private fun openAppPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this,
            OPEN_APP_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.notif_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = getString(R.string.notif_channel_desc)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    private fun acquireCycleWakeLocks(launchBridge: Boolean) {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return

        if (partialWakeLock?.isHeld != true) {
            partialWakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "AdAgent::AutonomousPartialWakeLock",
            ).apply {
                setReferenceCounted(false)
                acquire(WAKELOCK_TIMEOUT_MS)
            }
        }

        if (screenWakeLock?.isHeld != true) {
            @Suppress("DEPRECATION")
            screenWakeLock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "AdAgent::AutonomousScreenWakeLock",
            ).apply {
                setReferenceCounted(false)
                acquire(WAKELOCK_TIMEOUT_MS)
            }
        }

        if (launchBridge) {
            runCatching {
                val wakeIntent = Intent(this, WakeScreenActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION
                    )
                }
                startActivity(wakeIntent)
            }
        }
    }

    private fun releaseAllWakeLocks() {
        runCatching {
            if (screenWakeLock?.isHeld == true) screenWakeLock?.release()
        }
        screenWakeLock = null

        runCatching {
            if (partialWakeLock?.isHeld == true) partialWakeLock?.release()
        }
        partialWakeLock = null
    }

    companion object {
        const val ACTION_RUN_CYCLE = "com.example.action.RUN_CYCLE"
        const val ACTION_STOP_CYCLE = "com.example.action.STOP_CYCLE"
        const val EXTRA_SOURCE = "extra_source"
        private const val CHANNEL_ID = "ad_agent_cycle_channel"
        private const val NOTIFICATION_ID = 4101
        private const val NOTIFICATION_DONE_ID = 4102
        private const val OPEN_APP_REQUEST_CODE = 4201
        private const val STOP_REQUEST_CODE = 4202
        private const val WAKELOCK_TIMEOUT_MS = 15 * 60_000L
    }
}
