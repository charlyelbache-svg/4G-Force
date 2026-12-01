package com.zeusvision.auto4g

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import io.github.muntashirakon.adb.AdbStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Wireless ADB is used only to install/start the persistent shell-UID local daemon. */
object AdbRuntime {
    private const val EXIT_MARKER = "__4G_AUTO_OFF_EXIT__"
    private const val DISCOVERY_TIMEOUT_MS = 15_000L
    private const val STREAM_READ_TIMEOUT_MS = 12_000L
    private const val DAEMON_CLASS = "com.zeusvision.auto4g.ShellDaemonMain"

    fun pair(context: Context, pairingHost: String, pairingPort: Int, pairingCode: String) {
        require(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            "La depuración inalámbrica integrada requiere Android 11 o posterior."
        }
        require(pairingHost.isNotBlank()) { "La dirección IP de emparejamiento está vacía." }
        require(pairingPort in 1..65535) { "El puerto de emparejamiento no es válido." }
        require(pairingCode.matches(Regex("\\d{6}"))) { "El código debe tener seis dígitos." }
        if (!ADBCompatibility.platformConscryptAccessReady) {
            throw IOException(
                "Android no permitió preparar el acceso de emparejamiento ADB. " +
                    "Reinicia la aplicación y vuelve a intentarlo."
            )
        }
        val manager = AppAdbConnectionManager.get(context)
        manager.disconnect()
        manager.setHostAddress(pairingHost)
        manager.setTimeout(15, TimeUnit.SECONDS)
        val paired = manager.pair(pairingHost, pairingPort, pairingCode)
        if (!paired) throw IOException("Android no confirmó el emparejamiento ADB.")
    }

    fun connect(context: Context): Boolean {
        require(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            "La depuración inalámbrica integrada requiere Android 11 o posterior."
        }
        val appContext = context.applicationContext
        val manager = AppAdbConnectionManager.get(appContext)
        if (manager.isConnected) return true

        manager.disconnect()
        manager.setHostAddress("127.0.0.1")
        manager.setTimeout(15, TimeUnit.SECONDS)

        val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = try {
            wifi?.createMulticastLock("4g-auto-off-mdns")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
            null
        }

        return try {
            manager.connectTls(appContext, DISCOVERY_TIMEOUT_MS)
        } finally {
            try {
                if (multicastLock?.isHeld == true) multicastLock.release()
            } catch (_: Exception) {
                // Ignore release errors; the connection result is more useful.
            }
        }
    }

    /**
     * Starts a detached app_process instance as Android shell UID 2000.
     * The daemon listens only on 127.0.0.1 and accepts a random 256-bit token.
     */
    fun startLocalDaemon(context: Context) {
        val manager = AppAdbConnectionManager.get(context.applicationContext)
        if (!manager.isConnected) {
            throw IOException("Primero hay que establecer ADB para iniciar el servicio local.")
        }

        // Shut down a previous instance when its credentials are still available.
        LocalDaemonClient.shutdown(context)

        val random = SecureRandom()
        val port = 42_000 + random.nextInt(20_000)
        val tokenBytes = ByteArray(32).also(random::nextBytes)
        val token = tokenBytes.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

        // The debug build uses applicationIdSuffix = ".debug". Resolve the exact
        // installed package at runtime instead of hard-coding the release ID.
        val packageName = context.applicationContext.packageName
        require(packageName.matches(Regex("[A-Za-z0-9_.]+"))) {
            "El identificador instalado de la aplicación no es válido."
        }

        val dollar = "${'$'}"
        val startupCommand = """
            APK_PATH=${dollar}(/system/bin/pm path '$packageName' 2>/dev/null | /system/bin/toybox head -n 1 | /system/bin/toybox sed 's/^package://')
            if [ -z "${dollar}APK_PATH" ]; then
                echo APK_NOT_FOUND:$packageName
            else
                /system/bin/toybox nohup /system/bin/sh -c 'CLASSPATH="${dollar}1" exec /system/bin/app_process /system/bin --nice-name=4g-auto-offd $DAEMON_CLASS "${dollar}2" "${dollar}3"' 4g-auto-offd "${dollar}APK_PATH" "$port" "$token" </dev/null >/dev/null 2>&1 &
                echo DAEMON_START_REQUESTED
            fi
        """.trimIndent()

        val launchResult = executeRaw(manager, startupCommand)
        if (!launchResult.startsWith("EXIT=0\n") || !launchResult.contains("DAEMON_START_REQUESTED")) {
            throw IOException("No se pudo iniciar el servicio privilegiado local. Detalle: ${launchResult.take(220)}")
        }

        LocalDaemonClient.save(context, port, token)
        repeat(24) {
            if (LocalDaemonClient.isReady(context)) return
            Thread.sleep(250L)
        }
        LocalDaemonClient.clear(context)
        throw IOException(
            "El proceso local no respondió como UID shell (2000). La conexión ADB se abrió, " +
                "pero Android o Samsung impidió iniciar app_process."
        )
    }

    /** Connects through stored ADB pairing only when the local daemon is absent. */
    fun ensureLocalDaemon(context: Context): Boolean {
        if (LocalDaemonClient.isReady(context)) return true
        if (!connect(context)) return false
        return try {
            startLocalDaemon(context)
            LocalDaemonClient.isReady(context)
        } finally {
            disconnect(context)
        }
    }

    fun disconnect(context: Context) {
        try {
            AppAdbConnectionManager.get(context.applicationContext).disconnect()
        } catch (_: Exception) {
            // Safe to call when no ADB connection exists.
        }
    }

    private fun executeRaw(manager: AppAdbConnectionManager, command: String): String {
        val wrapped = "$command; printf '\\n$EXIT_MARKER%s\\n' \$?"
        var stream: AdbStream? = null
        var reader: FutureTask<String>? = null
        return try {
            val activeStream = manager.openStream("shell:$wrapped")
            stream = activeStream
            val readTask = FutureTask<String> {
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                val input = activeStream.openInputStream()
                while (true) {
                    val count = try {
                        input.read(buffer)
                    } catch (e: IOException) {
                        if (e.message?.contains("Stream closed", ignoreCase = true) == true) break
                        else throw e
                    }
                    if (count < 0) break
                    if (count > 0 && output.size() < 32 * 1024) {
                        val allowed = minOf(count, 32 * 1024 - output.size())
                        output.write(buffer, 0, allowed)
                    }
                }
                output.toString(Charsets.UTF_8.name())
            }
            reader = readTask
            Thread(readTask, "4g-auto-off-adb-reader").apply {
                isDaemon = true
                start()
            }

            val text = try {
                readTask.get(STREAM_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                try { activeStream.close() } catch (_: Exception) { }
                readTask.cancel(true)
                return "EXIT=124\nAndroid no respondió al comando ADB dentro del tiempo permitido."
            } catch (e: ExecutionException) {
                throw (e.cause ?: e)
            }

            val marker = Regex("${Regex.escape(EXIT_MARKER)}(\\d+)").findAll(text).lastOrNull()
                ?: return "EXIT=125\nADB no devolvió el estado del comando. Salida: ${text.take(300)}"
            val body = text.substringBefore(marker.value).trim()
            "EXIT=${marker.groupValues[1]}\n$body"
        } catch (e: Exception) {
            "EXIT=125\n${e.javaClass.simpleName}: ${e.message ?: "Error ADB"}"
        } finally {
            reader?.cancel(true)
            try { stream?.close() } catch (_: Exception) { }
        }
    }
}
