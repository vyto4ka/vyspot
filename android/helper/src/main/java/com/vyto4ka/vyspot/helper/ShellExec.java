package com.vyto4ka.vyspot.helper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Internal helper for executing fixed argv commands without shell interpolation.
 * Never exposed over Binder IPC.
 */
final class ShellExec {

    private static final int MAX_CAPTURE_BYTES = 512 * 1024;

    static final class ExecResult {
        final int exitCode;
        final String stdout;
        final String stderr;

        ExecResult(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout != null ? stdout : "";
            this.stderr = stderr != null ? stderr : "";
        }

        boolean isSuccess() {
            return exitCode == 0;
        }

        String combinedSummary() {
            String out = stdout.trim();
            String err = stderr.trim();
            if (!err.isEmpty() && !out.isEmpty()) {
                return err + " | " + out;
            }
            if (!err.isEmpty()) {
                return err;
            }
            if (!out.isEmpty()) {
                return out;
            }
            return "exit=" + exitCode;
        }
    }

    private ShellExec() {
    }

    static ExecResult run(long timeoutMs, String... command) {
        if (command == null || command.length == 0) {
            return new ExecResult(-1, "", "empty command");
        }
        List<String> argv = Arrays.asList(command);
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(argv);
            process = pb.start();
            try {
                process.getOutputStream().close();
            } catch (IOException ignored) {
            }

            StreamCollector outCollector = new StreamCollector(process.getInputStream());
            StreamCollector errCollector = new StreamCollector(process.getErrorStream());
            Thread outThread = new Thread(outCollector, "vyspot-exec-out");
            Thread errThread = new Thread(errCollector, "vyspot-exec-err");
            outThread.setDaemon(true);
            errThread.setDaemon(true);
            outThread.start();
            errThread.start();

            boolean finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!finished) {
                process.destroyForcibly();
                outThread.join(200);
                errThread.join(200);
                return new ExecResult(-2, outCollector.getText(), "timeout after " + timeoutMs + "ms");
            }

            outThread.join(500);
            errThread.join(500);
            return new ExecResult(process.exitValue(), outCollector.getText(), errCollector.getText());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (process != null) {
                process.destroyForcibly();
            }
            return new ExecResult(-3, "", "interrupted: " + e.getMessage());
        } catch (IOException e) {
            return new ExecResult(-4, "", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        }
    }

    private static final class StreamCollector implements Runnable {
        private final InputStream stream;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream(1024);

        StreamCollector(InputStream stream) {
            this.stream = stream;
        }

        @Override
        public void run() {
            byte[] chunk = new byte[4096];
            int total = 0;
            try (InputStream in = stream) {
                int read;
                while ((read = in.read(chunk)) != -1) {
                    if (total < MAX_CAPTURE_BYTES) {
                        int allowed = Math.min(read, MAX_CAPTURE_BYTES - total);
                        buffer.write(chunk, 0, allowed);
                        total += allowed;
                    }
                }
            } catch (IOException ignored) {
            }
        }

        String getText() {
            return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
