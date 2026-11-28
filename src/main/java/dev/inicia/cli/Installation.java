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

    /** Deletes the run's folder when nothing failed; a failed run keeps it for its logs. */
    static boolean cleanUp(Path work, Summary summary) throws IOException {
        if (!summary.failed().isEmpty()) {
            return false;
        }
        dev.inicia.windows.WorkFolder.delete(work);
        return true;
    }
}
