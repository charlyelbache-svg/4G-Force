package com.zeusvision.auto4g

import android.content.Context
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket

/** App-side client for the shell-UID service started once through Wireless ADB. */
object LocalDaemonClient {
    private const val PREFS = "privileged_local_daemon"
    private const val KEY_PORT = "port"
    private const val KEY_TOKEN = "token"
    private const val HOST = "127.0.0.1"
    private const val CONNECT_TIMEOUT_MS = 1_500
    private const val READ_TIMEOUT_MS = 12_000

    fun save(context: Context, port: Int, token: String) {
        require(port in 1..65535)
        require(token.matches(Regex("[0-9a-f]{64}")))
        val ok = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_PORT, port)
            .putString(KEY_TOKEN, token)
            .commit()
        check(ok) { "No se pudo guardar el acceso al servicio local." }
    }

    fun clear(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    fun hasConfig(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_PORT, -1) in 1..65535 &&
            prefs.getString(KEY_TOKEN, null)?.matches(Regex("[0-9a-f]{64}")) == true
    }

    fun isReady(context: Context): Boolean {
        val result = request(context, "__PING__")
        return result.startsWith("EXIT=0\nREADY uid=2000")
    }

    fun shell(context: Context): INetworkShell = INetworkShell { command -> request(context, command) }

    fun shutdown(context: Context) {
        if (hasConfig(context)) request(context, "__SHUTDOWN__")
        clear(context)
    }

    /** Schedules restoration inside the shell-UID daemon as an independent backup timer. */
    fun scheduleRestore(
        context: Context,
        slots: List<NetworkController.SavedSlot>,
        endAtMillis: Long
    ) {
        require(slots.isNotEmpty()) { "No hay SIM guardadas para restaurar." }
        require(endAtMillis > System.currentTimeMillis()) { "La hora de restauración ya venció." }
        val encodedSlots = slots.joinToString(",") { saved ->
            require(saved.slot in 0..3 && saved.mask.matches(Regex("[01]{1,64}"))) {
                "La copia de seguridad de la red contiene datos no válidos."
            }
            "${saved.slot}:${saved.mask}"
        }
        val result = request(context, "__SCHEDULE_RESTORE__|$endAtMillis|$encodedSlots")
        if (!result.startsWith("EXIT=0\nSCHEDULED")) {
            throw IllegalStateException("El servicio no pudo programar la restauración: ${result.take(220)}")
        }
    }

    fun cancelRestore(context: Context): Boolean {
        if (!hasConfig(context)) return false
        return request(context, "__CANCEL_RESTORE__").startsWith("EXIT=0\nCANCELLED")
    }

    fun timerStatus(context: Context): String? {
        if (!hasConfig(context)) return null
        val result = request(context, "__TIMER_STATUS__")
        if (!result.startsWith("EXIT=0\nSTATUS=")) return null
        return result.substringAfter("STATUS=").trim().substringBefore('\n')
    }

    private fun request(context: Context, command: String): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val port = prefs.getInt(KEY_PORT, -1)
        val token = prefs.getString(KEY_TOKEN, null)
        if (port !in 1..65535 || token.isNullOrBlank()) {
            return "EXIT=125\nEl servicio local todavía no está configurado."
        }

        return try {
            Socket().use { socket ->
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(HOST, port), CONNECT_TIMEOUT_MS)
                socket.soTimeout = READ_TIMEOUT_MS
                val output = DataOutputStream(socket.getOutputStream())
                val input = DataInputStream(socket.getInputStream())
                output.writeUTF(token)
                output.writeUTF(command)
                output.flush()
                input.readUTF()
            }
        } catch (e: Exception) {
            "EXIT=125\nServicio local no disponible: ${e.javaClass.simpleName}: ${e.message ?: "sin respuesta"}"
        }
    }
}
