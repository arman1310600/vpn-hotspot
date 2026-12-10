package ir.vpnhotspot;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * A long lived root shell. Commands are written to stdin and every command is
 * terminated with a sentinel line that carries the exit code, so each call can
 * be awaited independently even though the shell stays open.
 */
final class RootShell {

    static final class Result {
        final int code;
        final String out;

        Result(int code, String out) {
            this.code = code;
            this.out = out;
        }

        boolean ok() {
            return code == 0;
        }
    }

    private static final String EOF = "\u0000EOF\u0000";

    private final Process process;
    private final BufferedWriter stdin;
    private final BlockingQueue<String> lines = new LinkedBlockingQueue<>();
    private int sequence = 0;
    private boolean closed = false;

    private RootShell(Process process) {
        this.process = process;
        this.stdin = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));

        Thread reader = new Thread(() -> {
            try (BufferedReader in = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = in.readLine()) != null) {
                    lines.put(line);
                }
            } catch (Exception ignored) {
                // shell died
            } finally {
                try {
                    lines.put(EOF);
                } catch (InterruptedException ignored) {
                }
            }
        }, "root-stdout");
        reader.setDaemon(true);
        reader.start();

        // stderr is redirected into stdout by the caller; this drain just protects the pipe.
        Thread drain = new Thread(() -> {
            try (InputStream err = process.getErrorStream()) {
                byte[] buffer = new byte[2048];
                while (err.read(buffer) >= 0) {
                    // discard
                }
            } catch (Exception ignored) {
            }
        }, "root-stderr");
        drain.setDaemon(true);
        drain.start();
    }

    /** Returns a root shell, or null when the device is not rooted / the prompt was denied. */
    static RootShell mountRoot() {
        String[] candidates = {
                "su",
                "/system/bin/su",
                "/system/xbin/su",
                "/sbin/su",
                "/su/bin/su",
                "/data/local/bin/su",
                "magisk su"
        };
        for (String command : candidates) {
            Process process = null;
            try {
                process = new ProcessBuilder(command.split(" "))
                        .redirectErrorStream(true)
                        .start();
                RootShell shell = new RootShell(process);
                Result result = shell.sh("id -u", 12000);
                if (result.ok() && "0".equals(result.out.trim())) {
                    return shell;
                }
                shell.close();
            } catch (Exception ignored) {
                if (process != null) {
                    process.destroy();
                }
            }
        }
        return null;
    }

    synchronized Result sh(String command) {
        return sh(command, 20000);
    }

    synchronized Result sh(String command, long timeoutMs) {
        if (closed) {
            return new Result(-1, "root shell is closed");
        }
        int id = ++sequence;
        String sentinel = "@@VPHS_END_" + id + "@@";
        try {
            stdin.write(command);
            if (!command.endsWith("\n")) {
                stdin.write("\n");
            }
            stdin.write("echo " + sentinel + ":$?\n");
            stdin.flush();
        } catch (Exception e) {
            return new Result(-1, "write failed: " + e.getMessage());
        }

        StringBuilder output = new StringBuilder();
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (true) {
            long left = deadline - System.currentTimeMillis();
            if (left <= 0) {
                // A timeout leaves unread output and an unmatched sentinel in the
                // queue. Retire the shell so the next command cannot read stale data.
                closed = true;
                try {
                    process.destroy();
                } catch (Exception ignored) {
                }
                return new Result(-2, output + "\n[timeout]");
            }
            String line;
            try {
                line = lines.poll(left, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new Result(-1, "interrupted");
            }
            if (line == null) {
                continue;
            }
            if (EOF.equals(line)) {
                return new Result(-3, output.toString().trim());
            }
            if (line.startsWith(sentinel + ":")) {
                int code;
                try {
                    code = Integer.parseInt(line.substring(sentinel.length() + 1).trim());
                } catch (NumberFormatException e) {
                    code = -1;
                }
                return new Result(code, output.toString().trim());
            }
            output.append(line).append('\n');
        }
    }

    String out(String command) {
        return sh(command).out;
    }

    synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            stdin.write("exit\n");
            stdin.flush();
        } catch (Exception ignored) {
        }
        try {
            process.destroy();
        } catch (Exception ignored) {
        }
    }
}
