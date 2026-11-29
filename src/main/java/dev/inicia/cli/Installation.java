package dev.inicia.cli;

import dev.inicia.engine.Downloader;
import dev.inicia.engine.Engine;
import dev.inicia.engine.ProcessRunner;
import dev.inicia.engine.Progress;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** What the console and the window share around a run: the engine, its folder, the summary. */
final class Installation {

    record Summary(long installed, long skipped, List<Engine.Result> failed, boolean reboot) {

        static Summary of(List<Engine.Result> results) {
            return new Summary(
                    results.stream().filter(r -> r.status() == Engine.Status.INSTALLED).count(),
                    results.stream().filter(r -> r.status() == Engine.Status.SKIPPED).count(),
                    results.stream().filter(r -> r.status() == Engine.Status.FAILED).toList(),
                    results.stream().anyMatch(Engine.Result::rebootNeeded));
        }

        String counts() {
            return installed + " installed, " + skipped + " left as they were, " + failed.size() + " failed";
        }
    }

    private Installation() {
    }

    static Engine engine(Path work, Progress progress) {
        return new Engine(new Downloader("inicia/" + Version.get()), Platform.signatures(),
                runner(), Platform.installedApps(), Platform.runningApps(), progress, work);
    }

    /** The system's runner; on Windows, runAs user goes through a task in the user's session. */
    static ProcessRunner runner() {
        ProcessRunner system = ProcessRunner.system();
        if (!Platform.isWindows()) {
            return system;
        }
        return new ProcessRunner() {
            @Override
            public int run(java.util.List<String> command, java.time.Duration timeout)
                    throws java.io.IOException, InterruptedException {
                return system.run(command, timeout);
            }

            @Override
            public int runAsUser(java.util.List<String> command, Path file, java.time.Duration timeout)
                    throws java.io.IOException, InterruptedException {
                java.util.OptionalInt code = dev.inicia.windows.UserTask.run(command, file, timeout);
                return code.isPresent() ? code.getAsInt() : system.run(command, timeout);
            }
        };
    }

    /**
     * A new folder for the run's downloads: on Windows one only administrators can change (an
     * elevated inicia runs installers from it), elsewhere (a dry run's tests) a temporary one.
     */
    static Path workFolder() throws IOException, InterruptedException {
        return Platform.isWindows() ? dev.inicia.windows.WorkFolder.create() : Files.createTempDirectory("inicia-");
    }

    /**
     * Runs inicia again as administrator with these arguments (Windows' UAC prompt), and waits.
     * Quiet, the copy runs hidden and its exit code is the only output; else it gets a console
     * window of its own that waits for Enter, since the installs are shown there.
     *
     * @return its exit code; 3 when the prompt was declined
     */
    static int relaunchElevated(List<String> args, boolean quiet, java.io.PrintStream out)
            throws IOException, InterruptedException {
        Path exe = Path.of(ProcessHandle.current().info().command().orElseThrow());
        List<String> all = new java.util.ArrayList<>(args);
        if (quiet) {
            all.add("--quiet");
            int code = dev.inicia.windows.Elevation.start(exe, all, true, true, true);
            if (code == dev.inicia.windows.Elevation.DECLINED) {
                System.err.println("The administrator prompt was declined; nothing was changed.");
                return 3;
            }
            return code;
        }
        all.add("--pause");
        out.println();
        out.println("This needs administrator rights: Windows will ask, and it carries on in a new window.");
        int code = dev.inicia.windows.Elevation.start(exe, all, true, false, true);
        if (code == dev.inicia.windows.Elevation.DECLINED) {
            out.println("The administrator prompt was declined; nothing was changed.");
            return 3;
        }
        return code;
    }

    /** Deletes the run's folder when nothing failed; a failed run keeps it for its logs. */
    static boolean cleanUp(Path work, Summary summary) throws IOException {
        if (!summary.failed().isEmpty()) {
            return false;
        }
        dev.inicia.windows.WorkFolder.delete(work);
        return true;
    }
}
