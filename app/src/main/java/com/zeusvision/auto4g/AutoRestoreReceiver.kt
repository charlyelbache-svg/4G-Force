package com.zeusvision.auto4g

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

/** AlarmManager backup path. It never reconnects ADB or requires Wi-Fi at expiry. */
class AutoRestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (!SessionStore.isActive(context)) return

        val appContext = context.applicationContext
        val pending = goAsync()
        val executor = Executors.newSingleThreadExecutor()
        val main = Handler(Looper.getMainLooper())

        executor.execute {
            var restored = false
            var details = "El servicio privilegiado local no está disponible."
            try {
                // The foreground watchdog and daemon timer may be waking at the same instant.
                // Give the local loopback service a few seconds before deciding it is absent.
                var serviceReady = false
                repeat(6) {
                    if (!serviceReady) {
                        serviceReady = LocalDaemonClient.isReady(appContext)
                        if (!serviceReady) Thread.sleep(500L)
                    }
                }

                if (serviceReady) {
                    val timerState = LocalDaemonClient.timerStatus(appContext)
                    restored = timerState == "RESTORED" || NetworkController.restore(
                        LocalDaemonClient.shell(appContext),
                        SessionStore.slots(appContext)
                    )
                    if (!restored) details = "Android no confirmó la restauración de todas las SIM."
                } else {
                    details = "El servicio local no responde. La copia original sigue guardada; no se intentará reconectar por Wi-Fi."
                }
            } catch (e: Exception) {
                details = e.message ?: details
            }

            main.post {
                if (restored) {
                    LocalDaemonClient.cancelRestore(appContext)
                    SessionStore.clear(appContext)
                    AlarmScheduler.cancel(appContext)
                    TimerGuardService.keepAlive(appContext)
                    AppNotifications.show(
                        appContext,
                        "Red restaurada",
                        "Terminó el temporizador. Se recuperó la configuración de red anterior."
                    )
                } else {
                    // Keep the watchdog alive so it can retry without depending on Wi-Fi.
                    try { TimerGuardService.start(appContext) } catch (_: Exception) { }
                    AppNotifications.show(
                        appContext,
                        "No se pudo restaurar la red",
                        "$details La copia original sigue guardada. Abre 4G AUTO OFF para reintentar; no se necesita Wi-Fi si el servicio local continúa activo."
                    )
                }
                executor.shutdown()
                pending.finish()
            }
        }
    }
}

/** Recreates the app-side backup alarm after Android clears alarms during a reboot. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (!SessionStore.isActive(context)) return

        val endAt = SessionStore.endAt(context)
        AlarmScheduler.schedule(context, maxOf(endAt, System.currentTimeMillis() + 2_000L))
        AppNotifications.show(
            context,
            "Temporizador 4G pendiente",
            "Android reinició el teléfono y el servicio privilegiado local se detuvo. Para restaurar la red, inicia otra vez el servicio con depuración inalámbrica. El emparejamiento normalmente queda guardado."
        )
    }
}
