package com.zeusvision.auto4g

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

class AutoRestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (!SessionStore.isActive(context)) return
        val appContext = context.applicationContext
        val pending = goAsync()
        val main = Handler(Looper.getMainLooper())
        val executor = Executors.newSingleThreadExecutor()
        var finished = false
        var connection: ServiceConnection? = null
        var timeoutRunnable: Runnable? = null

        fun finishWithMessage(ok: Boolean, details: String) {
            if (finished) return
            finished = true
            timeoutRunnable?.let { main.removeCallbacks(it) }
            ShizukuRunner.unbind(appContext, connection)
            if (ok) {
                SessionStore.clear(appContext)
                AlarmScheduler.cancel(appContext)
                AppNotifications.show(
                    appContext,
                    "Red restaurada",
                    "Terminó el temporizador. Se recuperó el modo de red anterior."
                )
            } else {
                AppNotifications.show(
                    appContext,
                    "No se pudo restaurar la red",
                    details + " Abre Shizuku, inicia su servicio y pulsa RESTAURAR AHORA en 4G AUTO OFF."
                )
            }
            executor.shutdown()
            pending.finish()
        }

        timeoutRunnable = Runnable {
            finishWithMessage(false, "La restauración tardó demasiado.")
        }

        val noAccess = ShizukuRunner.readinessError()
        if (noAccess != null) {
            finishWithMessage(false, noAccess)
            return
        }

        timeoutRunnable?.let { main.postDelayed(it, 40_000L) }

        connection = ShizukuRunner.bind(
            appContext,
            onConnected = { shell ->
                executor.execute {
                    val saved = SessionStore.slots(appContext)
                    val ok = try {
                        NetworkController.restore(shell, saved)
                    } catch (_: Exception) {
                        false
                    }
                    main.post {
                        finishWithMessage(ok, "El teléfono no confirmó la restauración.")
                    }
                }
            },
            onDisconnected = {
                main.post {
                    finishWithMessage(false, "Shizuku no está disponible para ejecutar la restauración.")
                }
            }
        )
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (!SessionStore.isActive(context)) return
        val endAt = SessionStore.endAt(context)
        // AlarmManager alarms are cleared by Android on reboot.
        AlarmScheduler.schedule(context, maxOf(endAt, System.currentTimeMillis() + 2_000L))
        AppNotifications.show(
            context,
            "Temporizador 4G pendiente",
            "Android reinició el teléfono. Shizuku normalmente debe iniciarse otra vez después de reiniciar."
        )
    }
}
