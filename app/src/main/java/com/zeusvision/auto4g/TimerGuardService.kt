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

/**
 * Keeps the app process in foreground-service state while the local shell daemon
 * is configured. This reduces the chance that Samsung/Android idles the app-side
 * controller after a timer has completed. It cannot resurrect the shell daemon
 * after a device reboot or if Android kills that separate shell process.
 */
class TimerGuardService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var restoring = false
    @Volatile private var checkingDaemon = false
    @Volatile private var nextRetryAt = 0L
    private var lastNotificationAt = 0L
    private var lastDaemonCheckAt = 0L

    private val ticker = object : Runnable {
        override fun run() {
            if (SessionStore.isActive(this@TimerGuardService)) {
                runSessionWatchdog()
            } else {
                runIdleDaemonWatchdog()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Manteniendo disponible el servicio local…"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A null intent is expected when Android recreates a START_STICKY service.
        if (!SessionStore.isActive(this) && !LocalDaemonClient.hasConfig(this)) {
            stopSelfSafely()
            return START_NOT_STICKY
        }

        handler.removeCallbacks(ticker)
        if (SessionStore.isActive(this)) {
            updateForegroundNotification(
                "Restauración automática en ${formatRemaining(SessionStore.endAt(this) - System.currentTimeMillis())}"
            )
            handler.post(ticker)
        } else {
            updateForegroundNotification("Servicio local en espera. Wi-Fi no necesario mientras siga activo.")
            handler.post(ticker)
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun runSessionWatchdog() {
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
        handler.postDelayed(ticker, 1_000L)
    }

    /** Keep a visible foreground service alive even between timed LTE sessions. */
    private fun runIdleDaemonWatchdog() {
        if (!LocalDaemonClient.hasConfig(this)) {
            stopSelfSafely()
            return
        }

        val now = System.currentTimeMillis()
        if (!checkingDaemon && now - lastDaemonCheckAt >= DAEMON_CHECK_INTERVAL_MS) {
            checkingDaemon = true
            lastDaemonCheckAt = now
            worker.execute {
                val ready = try { LocalDaemonClient.isReady(applicationContext) } catch (_: Exception) { false }
                handler.post {
                    checkingDaemon = false
                    updateForegroundNotification(
                        if (ready) {
                            "Servicio local activo. Puedes usar LTE sin Wi-Fi."
                        } else {
                            "El servicio privilegiado no responde. Si el teléfono se reinició o Android lo detuvo, habrá que iniciarlo de nuevo."
                        }
                    )
                    handler.removeCallbacks(ticker)
                    handler.postDelayed(ticker, DAEMON_CHECK_INTERVAL_MS)
                }
            }
        } else {
            handler.postDelayed(ticker, 5_000L)
        }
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
                    "Terminó el temporizador. Se recuperó la configuración de red anterior. El servicio local permanece preparado."
                )
                handler.post {
                    restoring = false
                    updateForegroundNotification("Red original restaurada. Servicio local en espera; Wi-Fi no necesario.")
                    handler.removeCallbacks(ticker)
                    handler.post(ticker)
                }
            } else {
                nextRetryAt = System.currentTimeMillis() + RETRY_INTERVAL_MS
                AppNotifications.show(
                    applicationContext,
                    "Restauración pendiente",
                    "$detail 4G AUTO OFF seguirá intentando mientras el servicio local permanezca activo.",
                    FAILURE_NOTIFICATION_ID
                )
                handler.post {
                    restoring = false
                    updateForegroundNotification("Restauración pendiente; reintentando…")
                }
            }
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
            .setContentTitle("4G AUTO OFF · servicio local")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Servicio local de 4G AUTO OFF",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Mantiene disponible el servicio local y supervisa las restauraciones programadas." }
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
        private const val DAEMON_CHECK_INTERVAL_MS = 60_000L
        private const val ACTION_KEEP_ALIVE = "com.zeusvision.auto4g.KEEP_DAEMON_ALIVE"
        private const val ACTION_TIMER = "com.zeusvision.auto4g.TIMER_ACTIVE"

        fun start(context: Context) {
            val intent = Intent(context, TimerGuardService::class.java).setAction(ACTION_TIMER)
            ContextCompat.startForegroundService(context, intent)
        }

        fun keepAlive(context: Context) {
            val intent = Intent(context, TimerGuardService::class.java).setAction(ACTION_KEEP_ALIVE)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, TimerGuardService::class.java))
        }
    }
}
