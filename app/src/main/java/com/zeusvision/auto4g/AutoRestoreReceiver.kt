package com.zeusvision.auto4g

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

/** Restores the saved network masks when the timer expires. */
class AutoRestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (!SessionStore.isActive(context)) return

        val appContext = context.applicationContext
        val pending = goAsync()
        val main = Handler(Looper.getMainLooper())
        val executor = Executors.newSingleThreadExecutor()

        executor.execute {
            var restored = false
            var details = ""
            try {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                    details = "La restauración integrada requiere Android 11 o posterior."
                } else if (!AdbRuntime.connect(appContext)) {
                    details = "No se encontró Depuración inalámbrica activa."
                } else {
                    val saved = SessionStore.slots(appContext)
                    restored = NetworkController.restore(AdbRuntime.shell(appContext), saved)
                    if (!restored) details = "Android no confirmó la restauración de todas las SIM."
                }
            } catch (e: Exception) {
                details = e.message ?: "No se pudo establecer la conexión ADB."
            }

            main.post {
                if (restored) {
                    SessionStore.clear(appContext)
                    AlarmScheduler.cancel(appContext)
                    AppNotifications.show(
                        appContext,
                        "Red restaurada",
                        "Terminó el temporizador. Se recuperó la configuración de red anterior."
                    )
                } else {
                    // Keep the saved masks and active session: the user can restore later
                    // after enabling Wireless debugging again.
                    AppNotifications.show(
                        appContext,
                        "No se pudo restaurar la red",
                        "$details Abre 4G AUTO OFF, activa Depuración inalámbrica y pulsa RESTAURAR RED AHORA. La copia original sigue guardada."
                    )
                }
                try {
                    AdbRuntime.disconnect(appContext)
                } catch (_: Exception) {
                    // Nothing to close if ADB failed before connecting.
                }
                executor.shutdown()
                pending.finish()
            }
        }
    }
}

/** Recreates the pending timer after Android clears alarms during a reboot. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (!SessionStore.isActive(context)) return

        val endAt = SessionStore.endAt(context)
        AlarmScheduler.schedule(context, maxOf(endAt, System.currentTimeMillis() + 2_000L))
        AppNotifications.show(
            context,
            "Temporizador 4G pendiente",
            "Android reinició el teléfono. La restauración automática necesitará que Depuración inalámbrica esté activa. Si no se restaura, abre 4G AUTO OFF y pulsa RESTAURAR RED AHORA."
        )
    }
}
