package com.zeusvision.auto4g;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * Loopback-only command broker running as Android shell UID (2000).
 * The timer is held inside this process so expiry does not require Wi-Fi or an ADB reconnect.
 */
public final class ShellDaemonMain {
    private static final Pattern TOKEN_PATTERN = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern MASK_PATTERN = Pattern.compile("[01]{1,64}");
    private static final Pattern GET_PATTERN = Pattern.compile(
            "^cmd phone get-allowed-network-types-for-users -s [0-3]$");
    private static final Pattern SET_PATTERN = Pattern.compile(
            "^cmd phone set-allowed-network-types-for-users -s [0-3] [01]{1,64}$");
    private static final int MAX_OUTPUT_BYTES = 16 * 1024;
    private static final long COMMAND_TIMEOUT_SECONDS = 10L;
    private static final Object COMMAND_LOCK = new Object();
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "4g-auto-off-restore-timer");
        thread.setDaemon(true);
        return thread;
    });
    private static final AtomicReference<String> TIMER_STATUS = new AtomicReference<>("NONE");
    private static volatile ScheduledFuture<?> pendingRestore;

    private ShellDaemonMain() { }

    public static void main(String[] args) {
        if (args == null || args.length != 2) return;
        final int port;
        try {
            port = Integer.parseInt(args[0]);
        } catch (NumberFormatException e) {
            return;
        }
        final String token = args[1];
        if (port < 1 || port > 65535 || !TOKEN_PATTERN.matcher(token).matches()) return;
        if (android.os.Process.myUid() != 2000) return;

        try (ServerSocket server = new ServerSocket()) {
            server.setReuseAddress(true);
            server.bind(new java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), port));
            while (!server.isClosed()) {
                try (Socket client = server.accept()) {
                    client.setSoTimeout(12_000);
                    if (!handleClient(client, token)) break;
                } catch (IOException ignored) {
                    if (server.isClosed()) break;
                }
            }
        } catch (Exception ignored) {
            // The app reports the daemon as unavailable if Android terminates this process.
        } finally {
            ScheduledFuture<?> scheduled = pendingRestore;
            if (scheduled != null) scheduled.cancel(false);
            TIMER.shutdownNow();
        }
    }

    /** Returns false only after an authenticated shutdown request. */
    private static boolean handleClient(Socket client, String expectedToken) {
        try {
            DataInputStream input = new DataInputStream(client.getInputStream());
            DataOutputStream output = new DataOutputStream(client.getOutputStream());
            String suppliedToken = input.readUTF();
            if (!MessageDigest.isEqual(
                    expectedToken.getBytes(StandardCharsets.US_ASCII),
                    suppliedToken.getBytes(StandardCharsets.US_ASCII))) {
                output.writeUTF("EXIT=126\nNo autorizado.");
                output.flush();
                return true;
            }

            String command = input.readUTF();
            String response;
            if ("__PING__".equals(command)) {
                response = "EXIT=0\nREADY uid=" + android.os.Process.myUid();
            } else if ("__SHUTDOWN__".equals(command)) {
                ScheduledFuture<?> scheduled = pendingRestore;
                if (scheduled != null) scheduled.cancel(false);
                response = "EXIT=0\nSTOPPING";
                output.writeUTF(response);
                output.flush();
                return false;
            } else if ("__TIMER_STATUS__".equals(command)) {
                response = "EXIT=0\nSTATUS=" + TIMER_STATUS.get();
            } else if ("__CANCEL_RESTORE__".equals(command)) {
                ScheduledFuture<?> scheduled = pendingRestore;
                if (scheduled != null) scheduled.cancel(false);
                pendingRestore = null;
                TIMER_STATUS.set("CANCELLED");
                response = "EXIT=0\nCANCELLED";
            } else if (command.startsWith("__SCHEDULE_RESTORE__|")) {
                response = scheduleRestore(command);
            } else {
                String result;
                synchronized (COMMAND_LOCK) {
                    result = executeAllowedCommand(command);
                }
                response = result;
            }

            output.writeUTF(response);
            output.flush();
            return true;
        } catch (Exception e) {
            return true;
        }
    }

    private static String scheduleRestore(String command) {
        String[] fields = command.split("\\|", -1);
        if (fields.length != 3 || !"__SCHEDULE_RESTORE__".equals(fields[0])) {
            return "EXIT=126\nFormato de temporizador no válido.";
        }
        final long endAt;
        try {
            endAt = Long.parseLong(fields[1]);
        } catch (NumberFormatException e) {
            return "EXIT=126\nFecha de restauración no válida.";
        }
        if (endAt <= 0L || endAt > System.currentTimeMillis() + TimeUnit.DAYS.toMillis(2)) {
            return "EXIT=126\nLa fecha del temporizador está fuera del intervalo permitido.";
        }

        List<RestoreSlot> slots = new ArrayList<>();
        for (String item : fields[2].split(",", -1)) {
            String[] pair = item.split(":", -1);
            if (pair.length != 2 || !pair[0].matches("[0-3]") || !MASK_PATTERN.matcher(pair[1]).matches()) {
                return "EXIT=126\nLa copia de seguridad contiene una SIM o máscara no válida.";
            }
            slots.add(new RestoreSlot(Integer.parseInt(pair[0]), pair[1]));
        }
        if (slots.isEmpty() || slots.size() > 4) return "EXIT=126\nNo hay SIM válidas para restaurar.";

        ScheduledFuture<?> previous = pendingRestore;
        if (previous != null) previous.cancel(false);
        TIMER_STATUS.set("PENDING");
        long delay = Math.max(0L, endAt - System.currentTimeMillis());
        pendingRestore = TIMER.schedule(() -> restoreSavedSlots(slots), delay, TimeUnit.MILLISECONDS);
        return "EXIT=0\nSCHEDULED endAt=" + endAt;
    }

    private static void restoreSavedSlots(List<RestoreSlot> slots) {
        boolean allRestored = true;
        synchronized (COMMAND_LOCK) {
            for (RestoreSlot slot : slots) {
                String command = "cmd phone set-allowed-network-types-for-users -s " + slot.slot + " " + slot.mask;
                String result = executeAllowedCommand(command);
                if (!commandSucceeded(result)) allRestored = false;
            }
        }
        TIMER_STATUS.set(allRestored ? "RESTORED" : "FAILED");
    }

    private static boolean commandSucceeded(String result) {
        if (result == null || !result.startsWith("EXIT=0\n")) return false;
        String body = result.substring(result.indexOf('\n') + 1).trim();
        return body.isEmpty() || body.toLowerCase().contains("completed") || "true".equalsIgnoreCase(body);
    }

    private static final class RestoreSlot {
        final int slot;
        final String mask;
        RestoreSlot(int slot, String mask) { this.slot = slot; this.mask = mask; }
    }

    private static String executeAllowedCommand(String command) {
        if (!GET_PATTERN.matcher(command).matches() && !SET_PATTERN.matcher(command).matches()) {
            return "EXIT=126\nComando no permitido.";
        }

        String[] parts = command.split(" ");
        List<String> arguments = new ArrayList<>();
        arguments.add("/system/bin/cmd");
        for (int i = 1; i < parts.length; i++) arguments.add(parts[i]);

        Process process = null;
        try {
            process = new ProcessBuilder(arguments).redirectErrorStream(true).start();
            final Process activeProcess = process;
            final ByteArrayOutputStream captured = new ByteArrayOutputStream();
            Thread reader = new Thread(() -> {
                byte[] buffer = new byte[1024];
                try {
                    int count;
                    while ((count = activeProcess.getInputStream().read(buffer)) >= 0) {
                        if (count > 0 && captured.size() < MAX_OUTPUT_BYTES) {
                            int allowed = Math.min(count, MAX_OUTPUT_BYTES - captured.size());
                            captured.write(buffer, 0, allowed);
                        }
                    }
                } catch (IOException ignored) { }
            }, "4g-auto-off-command-reader");
            reader.setDaemon(true);
            reader.start();

            if (!process.waitFor(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroy();
                if (process.isAlive()) process.destroyForcibly();
                reader.join(500);
                return "EXIT=124\nAndroid no respondió al comando dentro del tiempo permitido.";
            }
            reader.join(1_000);
            String body = captured.toString(StandardCharsets.UTF_8.name()).trim();
            return "EXIT=" + process.exitValue() + "\n" + body;
        } catch (Exception e) {
            if (process != null && process.isAlive()) process.destroyForcibly();
            return "EXIT=125\n" + e.getClass().getSimpleName() + ": " +
                    (e.getMessage() == null ? "Error ejecutando el comando." : e.getMessage());
        }
    }
}
