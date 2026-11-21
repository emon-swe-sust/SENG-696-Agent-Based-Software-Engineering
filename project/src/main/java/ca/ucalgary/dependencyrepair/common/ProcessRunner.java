package ca.ucalgary.dependencyrepair.common;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Runs an external command with a timeout and captures merged stdout/stderr. */
public final class ProcessRunner {
    private ProcessRunner() {}

    /** {@code started=false} means the executable could not be launched (e.g. not installed). */
    public record Result(boolean started, int exitCode, boolean timedOut, String output, long millis) {
        public boolean ok() {
            return started && !timedOut && exitCode == 0;
        }
    }

    public static Result run(List<String> command, Path workDir, long timeoutSeconds) {
        long t0 = System.currentTimeMillis();
        ProcessBuilder pb = new ProcessBuilder(command);
        if (workDir != null) pb.directory(workDir.toFile());
        pb.redirectErrorStream(true);
        Process proc;
        try {
            proc = pb.start();
        } catch (IOException e) {
            return new Result(false, -1, false, "cannot start " + command.get(0) + ": " + e.getMessage(),
                    System.currentTimeMillis() - t0);
        }
        StringBuilder out = new StringBuilder();
        Thread reader = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    synchronized (out) {
                        out.append(line).append('\n');
                    }
                }
            } catch (IOException ignored) {
                // stream closed on destroy
            }
        }, "proc-reader");
        reader.setDaemon(true);
        reader.start();
        try {
            boolean done = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!done) {
                proc.destroy();
                if (!proc.waitFor(5, TimeUnit.SECONDS)) proc.destroyForcibly();
                reader.join(2000);
                synchronized (out) {
                    return new Result(true, -1, true, out + "\n[timed out after " + timeoutSeconds + "s]",
                            System.currentTimeMillis() - t0);
                }
            }
            reader.join(5000);
            synchronized (out) {
                return new Result(true, proc.exitValue(), false, out.toString(), System.currentTimeMillis() - t0);
            }
        } catch (InterruptedException e) {
            proc.destroyForcibly();
            Thread.currentThread().interrupt();
            return new Result(true, -1, true, "interrupted", System.currentTimeMillis() - t0);
        }
    }
}
