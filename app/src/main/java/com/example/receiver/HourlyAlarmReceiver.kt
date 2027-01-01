package com.example.receiver

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.example.data.PreferencesManager
import com.example.service.CycleForegroundService
import com.example.service.CycleStateHolder
import com.example.service.WakeScreenActivity

class HourlyAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val prefs = PreferencesManager(context)
        val config = prefs.loadConfig()
        if (!config.cycleEnabled) {
            CycleStateHolder.appendLog("Alarma ignorada: el ciclo está desactivado.")
            return
        }

        // Encender brevemente la pantalla desde reposo antes de lanzar el ciclo
        wakeUpScreenBriefly(context)

        // Reprogramar la siguiente alarma exacta de 60 minutos
        scheduleNextCycle(context, INTERVAL_MINUTES)

        val serviceIntent = Intent(context, CycleForegroundService::class.java).apply {
            action = CycleForegroundService.ACTION_RUN_CYCLE
            putExtra(CycleForegroundService.EXTRA_SOURCE, "alarm")
        }
        runCatching {
            ContextCompat.startForegroundService(context, serviceIntent)
        }.onFailure { err ->
            CycleStateHolder.appendLog("No se pudo iniciar el servicio: ${err.localizedMessage}")
        }
    }

    private fun wakeUpScreenBriefly(context: Context) {
        val appContext = context.applicationContext
        runCatching {
            val pm = appContext.getSystemService(PowerManager::class.java)
            @Suppress("DEPRECATION")
            val wakeLock = pm?.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "AdAgent::AlarmWakeUpLock",
            )
            wakeLock?.setReferenceCounted(false)
            wakeLock?.acquire(ALARM_WAKE_TIMEOUT_MS)
        }

        runCatching {
            val wakeIntent = Intent(appContext, WakeScreenActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
            }
            appContext.startActivity(wakeIntent)
        }
    }

    companion object {
        const val INTERVAL_MINUTES = 60L
        private const val REQUEST_CODE = 1060
        private const val ALARM_WAKE_TIMEOUT_MS = 15_000L

        fun canScheduleExact(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val alarmManager = context.getSystemService(AlarmManager::class.java)
                alarmManager?.canScheduleExactAlarms() == true
            } else {
                true
            }
        }

        fun scheduleNextCycle(context: Context, intervalMinutes: Long = INTERVAL_MINUTES): Boolean {
            return scheduleNextCycleInSeconds(context, intervalMinutes * 60L)
        }

        fun scheduleNextCycleInSeconds(context: Context, delaySeconds: Long): Boolean {
            val safeSeconds = delaySeconds.coerceAtLeast(15L)
            val appContext = context.applicationContext
            val alarmManager = appContext.getSystemService(AlarmManager::class.java) ?: return false
            val triggerAtMs = System.currentTimeMillis() + safeSeconds * 1_000L
            val pendingIntent = buildPendingIntent(appContext)

            val usedExact = runCatching {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMs,
                    pendingIntent,
                )
                true
            }.getOrElse {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMs,
                    pendingIntent,
                )
                false
            }

            PreferencesManager(appContext).setCycleSchedule(enabled = true, nextAlarmEpochMs = triggerAtMs)
            val modeLabel = if (usedExact) "exacta" else "aproximada"
            val mins = safeSeconds / 60L
            val secs = safeSeconds % 60L
            val formatted = if (mins > 0) "${mins}m ${secs}s" else "${secs}s"
            CycleStateHolder.appendLog("Próxima alarma ($modeLabel) en $formatted.")
            return usedExact
        }

        fun cancelCycle(context: Context) {
            val appContext = context.applicationContext
            val alarmManager = appContext.getSystemService(AlarmManager::class.java)
            alarmManager?.cancel(buildPendingIntent(appContext))
            PreferencesManager(appContext).setCycleSchedule(enabled = false, nextAlarmEpochMs = 0L)
            CycleStateHolder.appendLog("Alarma horaria cancelada.")
        }

        private fun buildPendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, HourlyAlarmReceiver::class.java)
            return PendingIntent.getBroadcast(
                context,
                REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}
