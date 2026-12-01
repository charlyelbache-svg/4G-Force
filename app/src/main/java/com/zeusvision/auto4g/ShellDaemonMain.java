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
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Small, loopback-only command broker. It is launched by app_process through ADB,
 * so its Linux UID is Android's shell UID (2000). It remains independent from Wi-Fi.
 */
public final class ShellDaemonMain {
    private static final Pattern TOKEN_PATTERN = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern GET_PATTERN = Pattern.compile(
            "^cmd phone get-allowed-network-types-for-users -s [0-3]$");
    private static final Pattern SET_PATTERN = Pattern.compile(
            "^cmd phone set-allowed-network-types-for-users -s [0-3] [01]{1,64}$");
    private static final int MAX_OUTPUT_BYTES = 16 * 1024;
    private static final long COMMAND_TIMEOUT_SECONDS = 10L;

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
            // A failed bind or a platform shutdown ends this daemon. The app reports it
            // as unavailable and can start it again when Wireless Debugging is reachable.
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
            if ("__PING__".equals(command)) {
                output.writeUTF("EXIT=0\nREADY uid=" + android.os.Process.myUid());
                output.flush();
                return true;
            }
            if ("__SHUTDOWN__".equals(command)) {
                output.writeUTF("EXIT=0\nSTOPPING");
                output.flush();
                return false;
            }

            String result = executeAllowedCommand(command);
            output.writeUTF(result);
            output.flush();
            return true;
        } catch (Exception e) {
            return true;
        }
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
