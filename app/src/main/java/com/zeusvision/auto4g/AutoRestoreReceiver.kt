package com.zeusvision.auto4g

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

/** Restores saved network masks through the shell-UID local daemon when the timer expires. */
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
                val shell = obtainLocalShell(appContext)
                val saved = SessionStore.slots(appContext)
                restored = NetworkController.restore(shell, saved)
                if (!restored) details = "Android no confirmó la restauración de todas las SIM."
            } catch (e: Exception) {
                details = e.message ?: "No se pudo acceder al servicio privilegiado local."
            } finally {
                // ADB is only opened as a fallback to restart the daemon. The daemon itself
                // remains running after this connection is closed.
                AdbRuntime.disconnect(appContext)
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
                    AppNotifications.show(
                        appContext,
                        "No se pudo restaurar la red",
                        "$details La copia original sigue guardada. Si el servicio local se detuvo, conecta Wi-Fi temporalmente, activa Depuración inalámbrica y abre 4G AUTO OFF para iniciar el servicio de nuevo."
                    )
                }
                executor.shutdown()
                pending.finish()
            }
        }
    }

    private fun obtainLocalShell(context: Context): INetworkShell {
        if (LocalDaemonClient.isReady(context)) return LocalDaemonClient.shell(context)

        // This fallback is normally needed only after reboot or if Samsung stopped
        // the detached shell process. It needs Wireless Debugging reachable once.
        if (!AdbRuntime.connect(context)) {
            throw IllegalStateException(
                "El servicio local no está activo y no se pudo reconectar por ADB. " +
                    "Conecta Wi-Fi y activa Depuración inalámbrica para reiniciarlo."
            )
        }
        AdbRuntime.startLocalDaemon(context)
        return LocalDaemonClient.shell(context)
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
            "Android reinició el teléfono y el servicio local se detuvo. Si el Wi-Fi se conecta automáticamente y Depuración inalámbrica sigue activa, 4G AUTO OFF intentará reiniciarlo al vencer el temporizador. Si no, conecta Wi-Fi temporalmente e inicia el servicio para restaurar la red."
        )
    }
}
