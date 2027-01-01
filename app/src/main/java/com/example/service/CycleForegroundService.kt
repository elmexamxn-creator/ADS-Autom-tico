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
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_CYCLE -> {
                activeJob?.cancel()
                CycleStateHolder.finishCycle("Ciclo autónomo detenido por el usuario.")
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RUN_CYCLE, null -> {
                val source = intent?.getStringExtra(EXTRA_SOURCE) ?: "manual"
                promoteToForeground("Iniciando ciclo ($source)…")
                startAutonomousCycleJob(source)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        activeJob?.cancel()
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startAutonomousCycleJob(source: String) {
        if (activeJob?.isActive == true) {
            CycleStateHolder.appendLog("Ya hay un ciclo autónomo en curso.")
            return
        }

        activeJob = serviceScope.launch {
            acquireWakeLock()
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

                val processed = accessibilityService.runAutonomousCycle(
                    games = enabledGames,
                    apiKey = config.apiKey,
                    modelName = config.modelName,
                    onStatusUpdate = { status -> updateNotification(status) },
                )

                accessibilityService.returnHome()
                val totalCycles = prefs.recordCycleCompleted()
                HourlyAlarmReceiver.scheduleNextCycle(
                    this@CycleForegroundService,
                    HourlyAlarmReceiver.INTERVAL_MINUTES,
                )
                val summary = "Ciclo #$totalCycles completado ($processed/${enabledGames.size} juegos). Próxima alarma en 60 min."
                CycleStateHolder.finishCycle(summary)
                postCompletionNotification(summary)
            } catch (_: CancellationException) {
                CycleStateHolder.finishCycle("Ciclo autónomo cancelado.")
            } catch (e: Exception) {
                val errMsg = "Error en ciclo autónomo: ${e.localizedMessage ?: "desconocido"}"
                CycleStateHolder.finishCycle(errMsg)
                postCompletionNotification(errMsg)
            } finally {
                releaseWakeLock()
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

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AdAgent::AutonomousWakeLock").apply {
            setReferenceCounted(false)
            acquire(WAKELOCK_TIMEOUT_MS)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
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
        private const val WAKELOCK_TIMEOUT_MS = 10 * 60_000L
    }
}
