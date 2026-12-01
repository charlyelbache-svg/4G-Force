package com.zeusvision.auto4g

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import io.github.muntashirakon.adb.AdbStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * One-app wireless ADB runtime. The user pairs this app with the phone's own
 * adbd once; subsequent connections use the saved RSA identity and TLS.
 */
object AdbRuntime {
    private const val EXIT_MARKER = "__4G_AUTO_OFF_EXIT__"
    private const val DISCOVERY_TIMEOUT_MS = 15_000L
    private const val STREAM_READ_TIMEOUT_MS = 10_000L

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
        // Samsung displays the address on which its pairing socket is reachable.
        // Pair directly with that address instead of assuming the ADB service
        // listens on loopback (127.0.0.1).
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

    fun shell(context: Context): INetworkShell {
        val manager = AppAdbConnectionManager.get(context)
        if (!manager.isConnected) {
            throw IOException("La conexión ADB no está activa. Empareja el teléfono y activa Depuración inalámbrica.")
        }
        return INetworkShell { command -> execute(manager, command) }
    }

    fun disconnect(context: Context) {
        try {
            AppAdbConnectionManager.get(context).disconnect()
        } catch (_: Exception) {
            // Safe to call when no connection exists.
        }
    }

    private fun execute(manager: AppAdbConnectionManager, command: String): String {
        val allowed = Regex(
            "^cmd phone get-allowed-network-types-for-users -s [0-3]$|" +
                "^cmd phone set-allowed-network-types-for-users -s [0-3] [01]{1,64}$"
        )
        if (!allowed.matches(command)) return "EXIT=126\nComando no permitido"

        // The input is restricted by the allow-list above. Appending the marker lets
        // us capture the shell exit status even though ADB's shell service has no Process object.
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
                        // libadb-android 3.1.1 can report a peer CLSE as "Stream closed".
                        // Treat it as EOF; the bounded wait below handles a pending-close hang.
                        if (e.message?.contains("Stream closed", ignoreCase = true) == true) break
                        else throw e
                    }
                    if (count < 0) break
                    if (count > 0) output.write(buffer, 0, count)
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
                try {
                    activeStream.close()
                } catch (_: Exception) {
                    // Best effort: closing the stream should release a blocked reader.
                }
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
            try {
                stream?.close()
            } catch (_: Exception) {
                // Stream can already be closed by adbd.
            }
        }
    }
}
