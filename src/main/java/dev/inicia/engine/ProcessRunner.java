package dev.inicia.engine;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Runs an installer and waits for it. */
public interface ProcessRunner {

    /** @return the exit code */
    int run(List<String> command, Duration timeout) throws IOException, InterruptedException;

    /**
     * Runs it as the signed-in user, without administrator rights: for installers that refuse to
     * run elevated, and for per-user ones, which would otherwise install for the administrator
     * when that's another account. Where there's no such user to run it as, it runs the usual way.
     *
     * @param file the installer the command opens, which the user must be able to read; null when
     *             it's already theirs (an uninstaller in their own folder, a package)
     */
    default int runAsUser(List<String> command, java.nio.file.Path file, Duration timeout)
            throws IOException, InterruptedException {
        return run(command, timeout);
    }

    /** The real thing: no window output is kept, since silent installers print nothing useful. */
    static ProcessRunner system() {
        return (command, timeout) -> {
            Process p = new ProcessBuilder(command)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            if (!p.waitFor(timeout.toSeconds(), TimeUnit.SECONDS)) {
                stopTree(p.toHandle());
                throw new IOException("the installer was still running after " + timeout.toMinutes() + " minutes, so it was stopped");
            }
            return p.exitValue();
        };
    }

    /**
     * Stops a process and everything it started. A bootstrapper (Visual Studio's, say) hands the
     * real work to child processes: stopping only the one inicia started would leave those
     * installing, and the next app's installer would then fail with "another installation is
     * already running". The children are collected first, since a child outlives its parent.
     */
    static void stopTree(ProcessHandle root) {
        java.util.List<ProcessHandle> tree = new java.util.ArrayList<>(root.descendants().toList());
        root.destroyForcibly();
        tree.forEach(ProcessHandle::destroyForcibly);
    }
}
