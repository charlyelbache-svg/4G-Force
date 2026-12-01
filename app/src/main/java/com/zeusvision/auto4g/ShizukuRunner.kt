package com.zeusvision.auto4g

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import rikka.shizuku.Shizuku

object ShizukuRunner {
    private fun args(context: Context) = Shizuku.UserServiceArgs(
        ComponentName(context, ShellUserService::class.java)
    ).daemon(false).tag("4g-auto-off-shell").version(1)

    fun readinessError(): String? = try {
        when {
            !Shizuku.pingBinder() -> "Shizuku no está iniciado. Abre Shizuku e inicia el servicio."
            Shizuku.isPreV11() -> "Tu versión de Shizuku es demasiado antigua. Actualízala."
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED ->
                "Falta autorizar 4G AUTO OFF dentro de Shizuku."
            else -> null
        }
    } catch (e: Exception) {
        "No se pudo conectar con Shizuku: ${e.message ?: "error"}"
    }

    fun bind(
        context: Context,
        onConnected: (INetworkShell) -> Unit,
        onDisconnected: () -> Unit
    ): ServiceConnection? {
        val error = readinessError()
        if (error != null) {
            onDisconnected()
            return null
        }
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                val remote = INetworkShell.Stub.asInterface(service)
                if (remote == null) onDisconnected() else onConnected(remote)
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                onDisconnected()
            }
        }
        return try {
            Shizuku.bindUserService(args(context), connection)
            connection
        } catch (e: Exception) {
            onDisconnected()
            null
        }
    }

    fun unbind(context: Context, connection: ServiceConnection?) {
        if (connection == null) return
        try {
            Shizuku.unbindUserService(args(context), connection, true)
        } catch (_: Exception) {
            // The service may already have died or Shizuku may have restarted.
        }
    }
}
