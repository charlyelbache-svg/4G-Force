package com.zeusvision.auto4g

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.ActivityCompat
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    private lateinit var statusText: TextView
    private lateinit var timerText: TextView
    private lateinit var activateButton: Button
    private lateinit var restoreButton: Button
    private lateinit var durationSpinner: Spinner
    private lateinit var pairButton: Button
    private var selectedDurationMs = 60L * 60L * 1000L
    private var operationRunning = false


    private val ticker = object : Runnable {
        override fun run() {
            refreshSessionUi()
            mainHandler.postDelayed(this, 1_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(8, 17, 31)
        window.navigationBarColor = Color.rgb(8, 17, 31)
        AppNotifications.createChannel(this)
        askNotificationPermissionIfNeeded()
        askNearbyWifiPermissionIfNeeded()
        buildInterface()
        refreshSessionUi()
        val daemonReadyAtLaunch = LocalDaemonClient.isReady(this)
        if (SessionStore.isActive(this)) {
            try {
                // Reattach the timer watchdog after Android reclaimed the app process.
                TimerGuardService.start(this)
            } catch (e: Exception) {
                setStatus("Hay una restauración pendiente, pero Android no permitió iniciar el supervisor: ${e.message ?: "error del servicio"}")
            }
        } else if (LocalDaemonClient.hasConfig(this)) {
            // Keep an Android-managed foreground service alive even if the daemon
            // needs recovery; it will monitor the local endpoint and report its state.
            requestDaemonKeepAliveBestEffort()
        }

        when {
            daemonReadyAtLaunch -> setStatus("Servicio privilegiado activo. Puedes desconectar el Wi-Fi.")
            LocalDaemonClient.hasConfig(this) -> setStatus("La autorización ADB sigue guardada, pero el servicio local no responde. Si el teléfono se reinició o Android lo detuvo, tendrás que iniciarlo nuevamente.")
            else -> setStatus("Primera configuración: empareja el teléfono e inicia el servicio local usando Wi-Fi.")
        }

        if (SessionStore.isActive(this) && SessionStore.endAt(this) <= System.currentTimeMillis()) {
            setStatus("El temporizador terminó. Comprobando el servicio local para restaurar la red…")
        }
    }

    override fun onResume() {
        super.onResume()
        mainHandler.removeCallbacks(ticker)
        mainHandler.post(ticker)
        refreshSessionUi()
    }

    override fun onPause() {
        mainHandler.removeCallbacks(ticker)
        super.onPause()
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }

    private fun buildInterface() {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.rgb(8, 17, 31))
            isFillViewport = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(28), dp(22), dp(24))
        }

        val title = text("4G AUTO OFF", 27f, Color.rgb(55, 166, 255), true).apply {
            letterSpacing = 0.06f
        }
        root.addView(title)
        root.addView(text("CONTROL TEMPORAL DE RED MÓVIL", 11f, Color.rgb(151, 174, 202), true).apply {
            setPadding(0, dp(4), 0, dp(20))
        })

        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(24), dp(18), dp(22))
            background = rounded(Color.rgb(19, 42, 69), dp(22))
        }
        hero.addView(text("4G LTE", 32f, Color.WHITE, true))
        hero.addView(text("MODO DE RED TEMPORAL", 11f, Color.rgb(159, 190, 222), true).apply {
            setPadding(0, dp(4), 0, dp(18))
        })
        timerText = text("01:00:00", 36f, Color.WHITE, true)
        hero.addView(timerText)
        hero.addView(text("TIEMPO RESTANTE / SELECCIONADO", 10f, Color.rgb(157, 180, 207), false).apply {
            setPadding(0, dp(5), 0, 0)
        })
        root.addView(hero, marginParams(bottom = 18))

        root.addView(text("DURACIÓN DEL FORZADO", 12f, Color.rgb(201, 217, 235), true))
        durationSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("15 minutos", "30 minutos", "1 hora", "2 horas", "4 horas", "Personalizado…")
            )
            setSelection(2)
            background = rounded(Color.rgb(24, 42, 63), dp(12))
            setPadding(dp(10), dp(4), dp(10), dp(4))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    when (position) {
                        0 -> selectedDurationMs = 15L * 60_000L
                        1 -> selectedDurationMs = 30L * 60_000L
                        2 -> selectedDurationMs = 60L * 60_000L
                        3 -> selectedDurationMs = 2L * 60L * 60_000L
                        4 -> selectedDurationMs = 4L * 60L * 60_000L
                        5 -> askCustomDuration()
                    }
                    if (!SessionStore.isActive(this@MainActivity)) {
                        timerText.text = formatDuration(selectedDurationMs)
                    }
                }
            }
        }
        root.addView(durationSpinner, marginParams(top = 8, bottom = 18).apply { height = dp(50) })

        activateButton = button("ACTIVAR 4G", Color.rgb(25, 123, 218), Color.WHITE).apply {
            setOnClickListener { activateLte() }
        }
        root.addView(activateButton, marginParams(bottom = 10).apply { height = dp(56) })

        restoreButton = button("RESTAURAR RED AHORA", Color.rgb(37, 56, 78), Color.WHITE).apply {
            setOnClickListener { restoreNow() }
            visibility = View.GONE
        }
        root.addView(restoreButton, marginParams(bottom = 14).apply { height = dp(52) })

        val statusPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(15), dp(14), dp(15), dp(14))
            background = rounded(Color.rgb(16, 30, 48), dp(14))
        }
        statusPanel.addView(text("ESTADO", 10f, Color.rgb(117, 169, 217), true))
        statusText = text("Preparado. Empareja este teléfono una vez mediante Depuración inalámbrica.", 13f, Color.rgb(224, 233, 243), false).apply {
            setPadding(0, dp(5), 0, 0)
        }
        statusPanel.addView(statusText)
        root.addView(statusPanel, marginParams(bottom = 14))

        pairButton = button("CONFIGURAR / REINICIAR SERVICIO", Color.rgb(28, 43, 61), Color.rgb(185, 212, 239)).apply {
            setOnClickListener { showPairingInstructions() }
        }
        root.addView(pairButton, marginParams(bottom = 18).apply { height = dp(52) })

        root.addView(text(
            "SERVICIO LOCAL INTEGRADO: no necesitas instalar Shizuku ni mantener el Wi-Fi conectado. Usa Wi-Fi y Depuración inalámbrica solo para emparejar e iniciar el servicio privilegiado. Después puedes desconectarte del Wi-Fi y controlar LTE desde esta app. Tras reiniciar el teléfono, inicia el servicio otra vez con Wi-Fi; el emparejamiento normalmente queda guardado.",
            11f, Color.rgb(143, 163, 186), false
        ).apply { setPadding(0, 0, 0, dp(9)) })
        root.addView(text(
            "Aviso: el modo LTE solamente puede impedir llamadas normales si tu operador o tu línea no tienen VoLTE operativo. Comprueba las llamadas antes de depender de este modo.",
            11f, Color.rgb(241, 184, 113), false
        ))

        scroll.addView(root)
        setContentView(scroll)
    }

    private fun activateLte() {
        if (operationRunning) return
        if (SessionStore.isActive(this)) {
            setStatus("Ya existe una sesión activa. Restaura la red antes de iniciar otra.")
            refreshSessionUi()
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            setStatus("La conexión ADB integrada requiere Android 11 o posterior.")
            return
        }
        operationRunning = true
        setButtonsEnabled(false)
        setStatus("Comprobando el servicio privilegiado local y leyendo la configuración original de las SIM…")
        runShellOperation(
            work = { shell ->
                val originals = NetworkController.readOriginalSlots(shell)
                val endAt = System.currentTimeMillis() + selectedDurationMs
                // Persist the backup and alarm BEFORE touching the modem, so a crash
                // during activation still leaves enough information to restore the SIM.
                SessionStore.save(this, originals, endAt)
                try {
                    AlarmScheduler.schedule(this, endAt)
                    // Two independent timers: one inside the shell daemon and one supervised
                    // by this app's foreground service. Neither needs Wi-Fi after startup.
                    LocalDaemonClient.scheduleRestore(applicationContext, originals, endAt)
                    TimerGuardService.start(applicationContext)
                    NetworkController.applyLte(shell, originals)
                } catch (e: Exception) {
                    LocalDaemonClient.cancelRestore(applicationContext)
                    // Keep the already-started daemon controller alive after a failed attempt.
                    requestDaemonKeepAliveBestEffort()
                    NetworkController.restore(shell, originals)
                    SessionStore.clear(this)
                    AlarmScheduler.cancel(this)
                    throw e
                }
                "LTE activado en ${originals.size} SIM. Restauración programada."
            },
            onComplete = { success, message ->
                operationRunning = false
                setButtonsEnabled(true)
                setStatus(message)
                if (success) {
                    Toast.makeText(this, "4G activado. Se restaurará al terminar el tiempo.", Toast.LENGTH_LONG).show()
                } else if (message.contains("emparej", true) || message.contains("conexión ADB", true) || message.contains("No se pudo localizar", true)) {
                    showPairingInstructions()
                }
                refreshSessionUi()
            }
        )
    }

    private fun restoreNow() {
        if (operationRunning) return
        if (!SessionStore.isActive(this)) {
            setStatus("No hay ninguna sesión 4G pendiente de restaurar.")
            refreshSessionUi()
            return
        }
        operationRunning = true
        setButtonsEnabled(false)
        setStatus("Conectando con el servicio local y restaurando el modo de red guardado…")
        runShellOperation(
            work = { shell ->
                val restored = NetworkController.restore(shell, SessionStore.slots(this))
                if (!restored) throw NetworkController.NetworkException("Android no confirmó la restauración en todas las SIM.")
                LocalDaemonClient.cancelRestore(applicationContext)
                SessionStore.clear(this)
                AlarmScheduler.cancel(this)
                requestDaemonKeepAliveBestEffort()
                "Red restaurada. Se recuperó la configuración anterior. El servicio local permanece preparado."
            },
            onComplete = { success, message ->
                operationRunning = false
                setButtonsEnabled(true)
                setStatus(message)
                if (success) Toast.makeText(this, "Red restaurada.", Toast.LENGTH_LONG).show()
                else if (message.contains("conexión ADB", true) || message.contains("depuración inalámbrica", true)) showPairingInstructions()
                refreshSessionUi()
            }
        )
    }

    private fun runShellOperation(
        work: (INetworkShell) -> String,
        onComplete: (Boolean, String) -> Unit
    ) {
        var completed = false
        var task: java.util.concurrent.Future<*>? = null
        val timeout = Runnable {
            if (!completed) {
                completed = true
                task?.cancel(true)
                AdbRuntime.disconnect(this)
                onComplete(false, "La operación tardó demasiado. Comprueba que el servicio local esté activo.")
            }
        }
        mainHandler.postDelayed(timeout, 45_000L)

        task = executor.submit {
            val result = try {
                // Normal operation uses only loopback TCP. Wi-Fi/ADB is needed solely
                // to (re)start the shell daemon when it is absent, for example after reboot.
                if (!LocalDaemonClient.isReady(applicationContext)) {
                    if (!AdbRuntime.connect(applicationContext)) {
                        throw IllegalStateException(
                            "El servicio local no está activo. Conecta Wi-Fi, activa Depuración inalámbrica " +
                                "y pulsa CONFIGURAR / REINICIAR SERVICIO. No necesitas volver a emparejar si Android conserva la autorización."
                        )
                    }
                    try {
                        AdbRuntime.startLocalDaemon(applicationContext)
                    } finally {
                        AdbRuntime.disconnect(applicationContext)
                    }
                }
                // Ensure the app-side foreground controller remains present after the first command.
                requestDaemonKeepAliveBestEffort()
                work(LocalDaemonClient.shell(applicationContext))
            } catch (e: Exception) {
                "ERROR: ${e.message ?: "Error al ejecutar la operación privilegiada."}"
            } finally {
                // The local daemon is deliberately kept alive after every operation.
                AdbRuntime.disconnect(applicationContext)
            }
            val success = !result.startsWith("ERROR:")
            val userMessage = if (success) result else result.removePrefix("ERROR: ").trim()
            mainHandler.post {
                if (completed) return@post
                completed = true
                mainHandler.removeCallbacks(timeout)
                onComplete(success, userMessage)
            }
        }
    }

    private fun showPairingInstructions() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            AlertDialog.Builder(this)
                .setTitle("Android no compatible")
                .setMessage("La conexión integrada usa Depuración inalámbrica, disponible desde Android 11. En Android 10 o anterior se necesita una conexión ADB externa.")
                .setPositiveButton("Aceptar", null)
                .show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Conexión ADB integrada")
            .setMessage(
                "No necesitas instalar Shizuku. El Wi-Fi solo se utiliza para iniciar el servicio privilegiado local:\n\n" +
                    "• Primera vez: activa Depuración inalámbrica, pulsa Vincular dispositivo con código e introduce IP:PUERTO y el código de seis dígitos.\n" +
                    "• La app iniciará un servicio local con permisos ADB. Cuando indique que está activo, ya puedes desconectar el Wi-Fi.\n" +
                    "• Después de reiniciar el teléfono, el proceso se pierde. Conecta Wi-Fi temporalmente y pulsa INICIAR SERVICIO YA VINCULADO; normalmente no tendrás que introducir otro código.\n\n" +
                    "El servicio local escucha únicamente en 127.0.0.1 y acepta comandos de red limitados."
            )
            .setPositiveButton("INTRODUCIR CÓDIGO") { _, _ -> showPairingDialog() }
            .setNeutralButton("INICIAR SERVICIO YA VINCULADO") { _, _ -> startServiceWithSavedPairing() }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showPairingDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(8), dp(22), dp(4))
        }
        val endpointInput = android.widget.EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            hint = "IP:puerto (ej. 172.16.0.1:36259)"
            setSingleLine(true)
        }
        val codeInput = android.widget.EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            hint = "Código de seis dígitos"
            setSingleLine(true)
            filters = arrayOf(android.text.InputFilter.LengthFilter(6))
        }
        container.addView(endpointInput, marginParams(bottom = 10).apply { height = dp(52) })
        container.addView(codeInput, marginParams(bottom = 4).apply { height = dp(52) })

        AlertDialog.Builder(this)
            .setTitle("Emparejar con Android")
            .setMessage("Escribe la dirección completa IP:PUERTO de la ventana «Vincular dispositivo con código» y el código de seis dígitos.")
            .setView(container)
            .setPositiveButton("EMPAREJAR", null)
            .setNegativeButton("Cancelar", null)
            .create().also { dialog ->
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val endpoint = endpointInput.text.toString().trim()
                        val separator = endpoint.lastIndexOf(':')
                        val host = if (separator > 0) endpoint.substring(0, separator).trim() else ""
                        val port = if (separator > 0) endpoint.substring(separator + 1).toIntOrNull() else null
                        val octets = host.split('.')
                        val validIpv4 = octets.size == 4 && octets.all {
                            val value = it.toIntOrNull()
                            value != null && value in 0..255 && it.isNotEmpty()
                        }
                        val code = codeInput.text.toString().trim()
                        if (!validIpv4 || port == null || port !in 1..65535 || !code.matches(Regex("\\d{6}"))) {
                            Toast.makeText(this, "Introduce IP:puerto válido y el código de seis dígitos.", Toast.LENGTH_LONG).show()
                            return@setOnClickListener
                        }
                        dialog.dismiss()
                        pairWithAdb(host, port, code)
                    }
                }
                dialog.show()
            }
    }

    private fun pairWithAdb(host: String, port: Int, code: String) {
        if (!hasNearbyWifiPermission()) {
            askNearbyWifiPermissionIfNeeded()
            setStatus("Concede el permiso de dispositivos Wi-Fi cercanos y vuelve a emparejar.")
            return
        }
        setButtonsEnabled(false)
        pairButton.isEnabled = false
        setStatus("Emparejando con el servicio ADB de Android…")
        executor.execute {
            val message = try {
                AdbRuntime.pair(applicationContext, host, port, code)
                val connected = try { AdbRuntime.connect(applicationContext) } catch (_: Exception) { false }
                if (!connected) {
                    throw IllegalStateException("Emparejamiento guardado, pero no se pudo abrir ADB para iniciar el servicio local.")
                }
                try {
                    AdbRuntime.startLocalDaemon(applicationContext)
                    requestDaemonKeepAliveBestEffort()
                    "Emparejamiento correcto y servicio privilegiado iniciado. Ya puedes desconectar el Wi-Fi."
                } finally {
                    AdbRuntime.disconnect(applicationContext)
                }
            } catch (e: Exception) {
                "No se pudo emparejar: ${e.message ?: "revisa el puerto y el código"}"
            } finally {
                AdbRuntime.disconnect(applicationContext)
            }
            mainHandler.post {
                setButtonsEnabled(true)
                pairButton.isEnabled = true
                setStatus(message)
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun startServiceWithSavedPairing() {
        if (operationRunning) return
        if (LocalDaemonClient.isReady(this)) {
            setStatus("El servicio privilegiado ya está activo. Puedes desconectar el Wi-Fi.")
            return
        }
        operationRunning = true
        setButtonsEnabled(false)
        setStatus("Conectando con la autorización ADB guardada e iniciando el servicio local…")
        executor.execute {
            val message = try {
                if (!AdbRuntime.connect(applicationContext)) {
                    throw IllegalStateException("No se pudo conectar. Activa Depuración inalámbrica y conecta Wi-Fi temporalmente.")
                }
                try {
                    AdbRuntime.startLocalDaemon(applicationContext)
                    requestDaemonKeepAliveBestEffort()
                    "Servicio privilegiado iniciado. Ya puedes desconectar el Wi-Fi."
                } finally {
                    AdbRuntime.disconnect(applicationContext)
                }
            } catch (e: Exception) {
                "No se pudo iniciar el servicio: ${e.message ?: "error ADB"}"
            }
            mainHandler.post {
                operationRunning = false
                setButtonsEnabled(true)
                setStatus(message)
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    /**
     * The foreground watchdog is supplementary. Android may reject a foreground-service
     * start on some lifecycle states; that must never abort ADB pairing or LTE operations.
     */
    private fun requestDaemonKeepAliveBestEffort() {
        try {
            TimerGuardService.keepAlive(applicationContext)
        } catch (_: Exception) {
            // Do not let a watchdog-start failure break pairing, LTE activation, or restoration.
        }
    }

    private fun openDeveloperSettings() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun hasNearbyWifiPermission(): Boolean {
        return Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission("android.permission.NEARBY_WIFI_DEVICES") == PackageManager.PERMISSION_GRANTED
    }

    private fun askNearbyWifiPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 && !hasNearbyWifiPermission()) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf("android.permission.NEARBY_WIFI_DEVICES"),
                502
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 502) {
            setStatus(
                if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                    "Permiso concedido. Ya puedes emparejar e iniciar el servicio local."
                } else {
                    "Sin el permiso de dispositivos Wi-Fi cercanos no se puede emparejar por primera vez."
                }
            )
        }
    }

    private fun askCustomDuration() {
        val input = android.widget.EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            hint = "Minutos (5–1440)"
            setText("90")
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        AlertDialog.Builder(this)
            .setTitle("Tiempo personalizado")
            .setMessage("¿Cuántos minutos quieres mantener LTE?")
            .setView(input)
            .setPositiveButton("Aceptar") { _, _ ->
                val minutes = input.text.toString().toLongOrNull()
                if (minutes == null || minutes !in 5L..1440L) {
                    Toast.makeText(this, "Introduce entre 5 y 1440 minutos.", Toast.LENGTH_LONG).show()
                    durationSpinner.setSelection(2)
                } else {
                    selectedDurationMs = minutes * 60_000L
                    if (!SessionStore.isActive(this)) timerText.text = formatDuration(selectedDurationMs)
                }
            }
            .setNegativeButton("Cancelar") { _, _ -> durationSpinner.setSelection(2) }
            .show()
    }

    private fun refreshSessionUi() {
        val active = SessionStore.isActive(this)
        if (active) {
            val remaining = SessionStore.endAt(this) - System.currentTimeMillis()
            timerText.text = if (remaining > 0) formatDuration(remaining) else "00:00:00"
            activateButton.visibility = View.GONE
            restoreButton.visibility = View.VISIBLE
            durationSpinner.isEnabled = false
            if (remaining <= 0 && !operationRunning) {
                statusText.text = "El temporizador terminó. La app está intentando restaurar mediante el servicio local."
            }
        } else {
            timerText.text = formatDuration(selectedDurationMs)
            activateButton.visibility = View.VISIBLE
            restoreButton.visibility = View.GONE
            durationSpinner.isEnabled = true
        }
    }

    private fun setButtonsEnabled(enabled: Boolean) {
        activateButton.isEnabled = enabled
        restoreButton.isEnabled = enabled
        if (::pairButton.isInitialized) pairButton.isEnabled = enabled
    }

    private fun setStatus(message: String) {
        if (::statusText.isInitialized) statusText.text = message
    }

    private fun askNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 501)
        }
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean): TextView = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun button(label: String, backgroundColor: Int, textColor: Int): Button = Button(this).apply {
        text = label
        textSize = 13f
        isAllCaps = false
        setTextColor(textColor)
        typeface = Typeface.DEFAULT_BOLD
        background = rounded(backgroundColor, dp(14))
        stateListAnimator = null
    }

    private fun rounded(color: Int, radius: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
    }

    private fun marginParams(top: Int = 0, bottom: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(top)
            bottomMargin = dp(bottom)
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun formatDuration(milliseconds: Long): String {
        val total = (milliseconds.coerceAtLeast(0L) / 1000L)
        val hours = total / 3600L
        val minutes = (total % 3600L) / 60L
        val seconds = total % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    }

}
