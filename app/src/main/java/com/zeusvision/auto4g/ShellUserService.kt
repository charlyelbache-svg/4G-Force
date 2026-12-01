package com.zeusvision.auto4g

import java.util.concurrent.TimeUnit

/**
 * Shizuku UserService. When Shizuku is started with Wireless debugging,
 * this process runs with the Android shell UID (2000), not root.
 * Only the two telephony commands used by this app are accepted.
 */
class ShellUserService : INetworkShell.Stub() {
    override fun destroy() {
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    override fun execute(command: String): String {
        val allowed = Regex(
            "^cmd phone get-allowed-network-types-for-users -s [0-3]$|" +
                "^cmd phone set-allowed-network-types-for-users -s [0-3] [01]{1,64}$"
        )
        if (!allowed.matches(command)) return "EXIT=126\nComando no permitido"

        return try {
            val process = ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(true)
                .start()
            val finished = process.waitFor(8, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                "EXIT=124\nTiempo de espera agotado"
            } else {
                val output = process.inputStream.bufferedReader().use { it.readText() }
                "EXIT=${process.exitValue()}\n$output"
            }
        } catch (e: Exception) {
            "EXIT=125\n${e.javaClass.simpleName}: ${e.message ?: "error"}"
        }
    }
}
