package com.zeusvision.auto4g

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

/** Keeps the user's active restoration session visible and retries at expiry without Wi-Fi. */
class TimerGuardService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var restoring = false
    @Volatile private var nextRetryAt = 0L
    private var lastNotificationAt = 0L

    private val ticker = object : Runnable {
        override fun run() {
            if (!SessionStore.isActive(this@TimerGuardService)) {
                stopSelfSafely()
                return
            }

            val endAt = SessionStore.endAt(this@TimerGuardService)
            val remaining = endAt - System.currentTimeMillis()
            val now = System.currentTimeMillis()
            if (remaining <= 0L) {
                if (!restoring && now >= nextRetryAt) attemptRestore()
                if (now - lastNotificationAt >= 30_000L) {
                    updateForegroundNotification("El tiempo terminó. Restaurando la red…")
                }
            } else if (now - lastNotificationAt >= 30_000L) {
                updateForegroundNotification("Restauración automática en ${formatRemaining(remaining)}")
            }
            handler.postDelayed(this, 1_000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Preparando temporizador…"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!SessionStore.isActive(this)) {
            stopSelfSafely()
            return START_NOT_STICKY
        }
        updateForegroundNotification("Restauración automática en ${formatRemaining(SessionStore.endAt(this) - System.currentTimeMillis())}")
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun attemptRestore() {
        restoring = true
        worker.execute {
            var restored = false
            var detail = "El servicio privilegiado local no está disponible."
            try {
                if (!LocalDaemonClient.isReady(applicationContext)) {
                    throw IllegalStateException(
                        "El servicio local no responde. La copia original sigue guardada; no se intentará usar Wi-Fi automáticamente."
                    )
                }
                restored = NetworkController.restore(
                    LocalDaemonClient.shell(applicationContext),
                    SessionStore.slots(applicationContext)
                )
                if (!restored) detail = "Android no confirmó la restauración de todas las SIM."
            } catch (e: Exception) {
                detail = e.message ?: detail
            }

            if (restored) {
                LocalDaemonClient.cancelRestore(applicationContext)
                SessionStore.clear(applicationContext)
                AlarmScheduler.cancel(applicationContext)
                AppNotifications.show(
                    applicationContext,
                    "Red restaurada",
                    "Terminó el temporizador. Se recuperó la configuración de red anterior."
                )
                handler.post { stopSelfSafely() }
            } else {
                nextRetryAt = System.currentTimeMillis() + RETRY_INTERVAL_MS
                AppNotifications.show(
                    applicationContext,
                    "Restauración pendiente",
                    "$detail 4G AUTO OFF seguirá intentando mientras el servicio local permanezca activo.",
                    FAILURE_NOTIFICATION_ID
                )
                handler.post { updateForegroundNotification("Restauración pendiente; reintentando…") }
            }
            restoring = false
        }
    }

    private fun updateForegroundNotification(message: String) {
        lastNotificationAt = System.currentTimeMillis()
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(message))
    }

    private fun buildNotification(message: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("4G AUTO OFF · temporizador activo")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Temporizador activo de 4G AUTO OFF",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Mantiene visible y supervisa la restauración automática de la red móvil." }
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    private fun stopSelfSafely() {
        handler.removeCallbacks(ticker)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun formatRemaining(millis: Long): String {
        val totalSeconds = (millis.coerceAtLeast(0L) / 1_000L)
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return String.format(java.util.Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    }

    companion object {
        private const val CHANNEL_ID = "active_timer"
        private const val NOTIFICATION_ID = 4703
        private const val FAILURE_NOTIFICATION_ID = 4704
        private const val RETRY_INTERVAL_MS = 10_000L

        fun start(context: Context) {
            val intent = Intent(context, TimerGuardService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, TimerGuardService::class.java))
        }
    }
}
