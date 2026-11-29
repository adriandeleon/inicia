package dev.inicia.windows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Runs a Windows PowerShell script and returns what it prints. Always the System32 copy, found by
 * full path: inicia runs elevated, so a powershell.exe earlier on the PATH must never win. The
 * script comes in on stdin and its inputs as environment variables, so nothing needs quoting, no
 * script is written to disk, and none is on a command line: antivirus software treats a base64
 * script there (-EncodedCommand) as a sign of malware.
 */
final class PowerShell {

    private PowerShell() {
    }

    static Path exe() {
        return SystemFolders.system32("WindowsPowerShell", "v1.0", "powershell.exe");
    }

    static Path system32(String exe) {
        return SystemFolders.system32(exe);
    }

    /**
     * What powershell.exe is told to run: the script on stdin's first line, base64 of its UTF-8
     * (stdin's own encoding is the console code page's). Whatever follows on stdin is the script's.
     */
    static final String BOOTSTRAP = "$env:PSModulePath = $PSHOME + '\\Modules'; "
            + "& ([scriptblock]::Create([Text.Encoding]::UTF8.GetString("
            + "[Convert]::FromBase64String([Console]::In.ReadLine()))))";

    /**
     * powershell.exe running {@link #BOOTSTRAP}. ExecutionPolicy Bypass stays, so that a Restricted
     * or AllSigned policy can't keep the modules these scripts use (ScheduledTasks, CimCmdlets) from
     * loading their script and format files. Those modules come only from Windows PowerShell's own
     * folder: by default it looks in the user's Documents first, where any program the user runs
     * could put a module whose Get-AuthenticodeSignature says "Valid", or that runs as administrator
     * the moment a script calls one of its commands. The bootstrap sets it again, in case PowerShell
     * adds the user's folder back at start-up.
     */
    static ProcessBuilder process(boolean interactive) {
        java.util.List<String> cmd = new java.util.ArrayList<>(java.util.List.of(exe().toString(), "-NoProfile"));
        if (!interactive) {
            cmd.add("-NonInteractive");
        }
        cmd.addAll(java.util.List.of("-ExecutionPolicy", "Bypass", "-Command", BOOTSTRAP));
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.environment().put("PSModulePath", SystemFolders.system32("WindowsPowerShell", "v1.0", "Modules").toString());
        return pb;
    }

    /** Sends a script to a process started with {@link #process}. */
    static void sendScript(java.io.OutputStream stdin, String script) throws IOException {
        stdin.write((Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_8)) + "\n")
                .getBytes(StandardCharsets.US_ASCII));
        stdin.flush();
    }

    /** How long a script may take: reading the installed programs, checking a signature. */
    static final java.time.Duration TIMEOUT = java.time.Duration.ofMinutes(2);

    static String run(String script, Map<String, String> env) throws IOException, InterruptedException {
        return run(script, env, TIMEOUT);
    }

    /**
     * Runs a script and returns what it printed. Its output and errors are read while it runs, on
     * threads of their own, so a script that hangs is stopped at {@code timeout} rather than holding
     * inicia for good; when it fails, the end of what it wrote to stderr says why.
     */
    static String run(String script, Map<String, String> env, java.time.Duration timeout)
            throws IOException, InterruptedException {
        // UTF-8 out, whatever the console's code page: display names aren't all ASCII
        String full = "[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)\n"
                + "$ProgressPreference = 'SilentlyContinue'\n" + script;
        ProcessBuilder pb = process(false);
        pb.environment().putAll(env);
        Process p = pb.start();
        java.util.concurrent.CompletableFuture<byte[]> out = drain(p.getInputStream());
        java.util.concurrent.CompletableFuture<byte[]> err = drain(p.getErrorStream());
        try (java.io.OutputStream stdin = p.getOutputStream()) {
            sendScript(stdin, full);
        }
        if (!p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
            p.destroyForcibly();
            throw new IOException("PowerShell didn't finish in " + describe(timeout));
        }
        if (p.exitValue() != 0) {
            String why = lastLines(new String(join(err), StandardCharsets.UTF_8));
            throw new IOException("PowerShell exited with code " + p.exitValue() + (why.isEmpty() ? "" : ": " + why));
        }
        String text = new String(join(out), StandardCharsets.UTF_8);
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
    }

    private static java.util.concurrent.CompletableFuture<byte[]> drain(java.io.InputStream in) {
        java.util.concurrent.CompletableFuture<byte[]> f = new java.util.concurrent.CompletableFuture<>();
        Thread t = new Thread(() -> {
            try (in) {
                f.complete(in.readAllBytes());
            } catch (IOException e) {
                f.complete(new byte[0]);
            }
        }, "inicia-powershell-output");
        t.setDaemon(true);
        t.start();
        return f;
    }

    private static byte[] join(java.util.concurrent.CompletableFuture<byte[]> f) throws InterruptedException {
        try {
            // the process has ended, so its pipes close: this is a moment at most
            return f.get(10, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            return new byte[0];
        }
    }

    /** The last few lines of an error, on one line: PowerShell's own messages run long. */
    static String lastLines(String stderr) {
        java.util.List<String> lines = stderr.lines().map(String::strip).filter(l -> !l.isEmpty()).toList();
        String tail = String.join(" ", lines.subList(Math.max(0, lines.size() - 3), lines.size()));
        return tail.length() > 300 ? tail.substring(0, 300) + "…" : tail;
    }

    private static String describe(java.time.Duration d) {
        return d.toMinutes() >= 1 ? d.toMinutes() + (d.toMinutes() == 1 ? " minute" : " minutes") : d.toSeconds() + " seconds";
    }
}
