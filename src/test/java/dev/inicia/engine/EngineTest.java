package dev.inicia.engine;

import dev.inicia.catalog.Arch;
import dev.inicia.catalog.Catalog;
import dev.inicia.catalog.CatalogReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class EngineTest {

    @TempDir
    Path work;

    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    private final PrintStream out = new PrintStream(output, true, StandardCharsets.UTF_8);
    private final List<List<String>> ran = new ArrayList<>();
    private final List<InstalledApp> installed = new ArrayList<>();

    /** Writes the given bytes instead of downloading, reporting the hash of what it wrote. */
    private Downloader downloads(byte[] content) {
        return new Downloader("test") {
            @Override
            public Download fetch(URI url, Path target, Listener listener) throws IOException {
                Files.write(target, content);
                listener.progress(content.length, content.length);
                return new Download(target, Downloader.sha256(target), content.length, url);
            }
        };
    }

    private ProcessRunner installs(String displayName, String version, int exitCode) {
        return (command, timeout) -> {
            ran.add(command);
            if (exitCode == 0 || exitCode == 3010) {
                installed.add(new InstalledApp(displayName, version));
            }
            return exitCode;
        };
    }

    private Catalog catalog(String sha256, String signer) throws Exception {
        String check = (sha256 != null ? ", \"sha256\": \"" + sha256 + "\"" : "")
                + (signer != null ? ", \"signer\": \"" + signer + "\"" : "");
        return CatalogReader.read("t", """
                { "catalog": 1, "apps": [ { "id": "tool", "name": "Tool", "version": "2.0",
                  "installers": [ { "arch": "x64", "type": "msi", "url": "https://example.com/tool-2.0.msi"%s } ] } ] }
                """.formatted(check));
    }

    private List<Engine.Result> run(Catalog catalog, Downloader downloader, SignatureCheck signatures,
                                    ProcessRunner runner) throws Exception {
        List<Step> steps = Planner.plan(catalog.apps(), installed, Arch.X64, false);
        return new Engine(downloader, signatures, runner, () -> List.copyOf(installed), RunningApps.none(), Progress.printing(out), work).run(steps);
    }

    @Test
    void verifiedInstallRunsAndIsConfirmed() throws Exception {
        byte[] content = "msi bytes".getBytes(StandardCharsets.UTF_8);
        Path tmp = Files.write(work.resolve("x"), content);
        Catalog catalog = catalog(Downloader.sha256(tmp), null);

        List<Engine.Result> results = run(catalog, downloads(content), Authenticodes.none(), installs("Tool", "2.0", 0));

        assertThat(results).singleElement().satisfies(r -> {
            assertThat(r.status()).isEqualTo(Engine.Status.INSTALLED);
            assertThat(r.detail()).isEqualTo("installed 2.0");
        });
        assertThat(ran).singleElement().satisfies(cmd -> assertThat(cmd).startsWith(InstallerCommand.system32("msiexec.exe").toString(), "/i")
                .contains("/qn", "/norestart", "/l*v"));
        assertThat(work.resolve("tool/tool-2.0.msi")).doesNotExist();
        assertThat(output.toString(StandardCharsets.UTF_8)).contains("SHA-256 matches the catalog");
    }

    @Test
    void hashMismatchNeverRuns() throws Exception {
        Catalog catalog = catalog("0".repeat(64), null);
        List<Engine.Result> results = run(catalog, downloads(new byte[]{1, 2, 3}), Authenticodes.none(), installs("Tool", "2.0", 0));
        assertThat(results.getFirst().status()).isEqualTo(Engine.Status.FAILED);
        assertThat(results.getFirst().detail()).startsWith("SHA-256 mismatch");
        assertThat(ran).isEmpty();
        assertThat(work.resolve("tool/tool-2.0.msi")).doesNotExist();
    }

    @Test
    void wrongSignerNeverRuns() throws Exception {
        Catalog catalog = catalog(null, "Example Corp");
        SignatureCheck other = file -> new SignatureCheck.Result(true, "CN=Someone Else, O=Someone Else, C=US", "Valid");
        List<Engine.Result> results = run(catalog, downloads(new byte[]{1}), other, installs("Tool", "2.0", 0));
        assertThat(results.getFirst().detail()).isEqualTo("signed by \"CN=Someone Else, O=Someone Else, C=US\", not Example Corp");
        assertThat(ran).isEmpty();

        SignatureCheck broken = file -> new SignatureCheck.Result(false, "CN=Example Corp", "HashMismatch");
        results = run(catalog, downloads(new byte[]{1}), broken, installs("Tool", "2.0", 0));
        assertThat(results.getFirst().detail()).isEqualTo("Authenticode signature isn't valid (HashMismatch)");
        assertThat(ran).isEmpty();
    }

    @Test
    void rightSignerRuns() throws Exception {
        Catalog catalog = catalog(null, "Example Corp");
        SignatureCheck good = file -> new SignatureCheck.Result(true, "CN=Example Corp, O=Example Corp, L=Springfield, C=US", "Valid");
        List<Engine.Result> results = run(catalog, downloads(new byte[]{1}), good, installs("Tool", "2.0", 3010));
        assertThat(results.getFirst().status()).isEqualTo(Engine.Status.INSTALLED);
        assertThat(results.getFirst().rebootNeeded()).isTrue();
    }

    @Test
    void failedInstallerExplainsItsExitCode() throws Exception {
        Catalog catalog = catalog(null, "Example Corp");
        SignatureCheck good = file -> new SignatureCheck.Result(true, "CN=Example Corp", "Valid");
        List<Engine.Result> results = run(catalog, downloads(new byte[]{1}), good, installs("Tool", "2.0", 1618));
        assertThat(results.getFirst().detail())
                .startsWith("the installer exited with code 1618: another installation is already running");
    }

    @Test
    void upToDateIsSkippedWithoutDownloading() throws Exception {
        installed.add(new InstalledApp("Tool", "2.0"));
        Downloader never = new Downloader("test") {
            @Override
            public Download fetch(URI url, Path target, Listener listener) {
                throw new AssertionError("downloaded");
            }
        };
        List<Engine.Result> results = run(catalog(null, "Example Corp"), never, Authenticodes.none(), installs("Tool", "2.0", 0));
        assertThat(results.getFirst().status()).isEqualTo(Engine.Status.SKIPPED);
        assertThat(results.getFirst().detail()).isEqualTo("up to date");
    }

    @Test
    void eventsForTheWindowAndCancelling() throws Exception {
        byte[] content = "msi bytes".getBytes(StandardCharsets.UTF_8);
        Path tmp = Files.write(work.resolve("x"), content);
        Catalog catalog = catalog(Downloader.sha256(tmp), null);
        List<String> events = new ArrayList<>();
        Progress recorder = new Progress() {
            @Override public void line(String text) { }
            @Override public void phase(dev.inicia.catalog.App app, Phase phase) { events.add(phase.name()); }
            @Override public void downloaded(dev.inicia.catalog.App app, long bytes, long total) { events.add(bytes + "/" + total); }
            @Override public void finished(Engine.Result result) { events.add(result.status() + " " + result.detail()); }
        };
        List<Step> steps = Planner.plan(catalog.apps(), installed, Arch.X64, false);
        new Engine(downloads(content), Authenticodes.none(), installs("Tool", "2.0", 0), () -> List.copyOf(installed), RunningApps.none(), recorder, work)
                .run(steps);
        assertThat(events).containsExactly("DOWNLOADING", "9/9", "CHECKING", "INSTALLING", "INSTALLED installed 2.0");

        events.clear();
        installed.clear();
        Engine engine = new Engine(downloads(content), Authenticodes.none(), installs("Tool", "2.0", 0),
                () -> List.copyOf(installed), RunningApps.none(), recorder, work);
        engine.cancel();
        engine.run(steps);
        assertThat(events).containsExactly("SKIPPED cancelled");
    }

    @Test
    void anInstallerThatRefusesAdminRightsRunsAsTheUser() throws Exception {
        byte[] content = "exe".getBytes(StandardCharsets.UTF_8);
        Catalog catalog = CatalogReader.read("t", """
                { "catalog": 1, "apps": [ { "id": "tool", "name": "Tool", "version": "2.0",
                  "installers": [ { "arch": "x64", "type": "exe", "url": "https://example.com/tool.exe",
                    "signer": "Example Corp", "args": ["/silent"], "runAs": "user" } ] } ] }
                """);
        List<String> how = new ArrayList<>();
        ProcessRunner runner = new ProcessRunner() {
            @Override public int run(List<String> command, java.time.Duration t) { how.add("admin"); return 0; }
            @Override public int runAsUser(List<String> command, Path file, java.time.Duration t) {
                how.add("user " + command.getLast());
                // the file the user is given read access to is the one the command runs
                assertThat(command.getFirst()).isEqualTo(file.toString());
                assertThat(file).exists();
                installed.add(new InstalledApp("Tool", "2.0"));
                return 0;
            }
        };
        SignatureCheck good = file -> new SignatureCheck.Result(true, "CN=Example Corp", "Valid");
        List<Engine.Result> results = run(catalog, downloads(content), good, runner);
        assertThat(how).containsExactly("user /silent");
        assertThat(results.getFirst().status()).isEqualTo(Engine.Status.INSTALLED);
        assertThat(output.toString(StandardCharsets.UTF_8)).contains("installing (exe, silent, as the signed-in user)");
    }

    @Test
    void anMsixPackageAlwaysInstallsAsTheSignedInUser() throws Exception {
        byte[] content = "msix".getBytes(StandardCharsets.UTF_8);
        Path tmp = Files.write(work.resolve("x"), content);
        Catalog catalog = CatalogReader.read("t", """
                { "catalog": 1, "apps": [ { "id": "tool", "name": "Tool", "version": "2.0",
                  "installers": [ { "arch": "x64", "type": "msix", "url": "https://example.com/Tool.msix",
                    "sha256": "%s" } ] } ] }
                """.formatted(Downloader.sha256(tmp)));
        List<Path> files = new ArrayList<>();
        ProcessRunner runner = new ProcessRunner() {
            @Override public int run(List<String> command, java.time.Duration t) {
                throw new AssertionError("an msix package was added as administrator");
            }
            @Override public int runAsUser(List<String> command, Path file, java.time.Duration t) {
                files.add(file);
                // signed-in user's packages are what the engine reads back afterwards
                installed.add(new InstalledApp("Tool", "2.0"));
                return 0;
            }
        };
        List<Engine.Result> results = run(catalog, downloads(content), Authenticodes.none(), runner);
        assertThat(files).singleElement().satisfies(f -> assertThat(f.getFileName()).hasToString("Tool.msix"));
        assertThat(results.getFirst().detail()).isEqualTo("installed 2.0");
        assertThat(output.toString(StandardCharsets.UTF_8)).contains("installing (msix, silent, as the signed-in user)");
    }

    @Test
    void anMsixPackageWithAServiceIsAddedAsAdministratorWhenTheUserCant() throws Exception {
        byte[] content = "msix".getBytes(StandardCharsets.UTF_8);
        Path tmp = Files.write(work.resolve("x"), content);
        Catalog catalog = CatalogReader.read("t", """
                { "catalog": 1, "apps": [ { "id": "tool", "name": "Tool", "version": "2.0",
                  "installers": [ { "arch": "x64", "type": "msix", "url": "https://example.com/Tool.msix",
                    "sha256": "%s" } ] } ] }
                """.formatted(Downloader.sha256(tmp)));
        List<String> how = new ArrayList<>();
        ProcessRunner runner = new ProcessRunner() {
            @Override public int run(List<String> command, java.time.Duration t) {
                how.add("admin");
                installed.add(new InstalledApp("Tool", "2.0"));
                return 0;
            }
            @Override public int runAsUser(List<String> command, Path file, java.time.Duration t) {
                how.add("user");
                return InstallerCommand.NEEDS_ADMINISTRATOR;
            }
        };
        List<Engine.Result> results = run(catalog, downloads(content), Authenticodes.none(), runner);
        assertThat(how).containsExactly("user", "admin");
        assertThat(results.getFirst().status()).isEqualTo(Engine.Status.INSTALLED);
        assertThat(output.toString(StandardCharsets.UTF_8)).contains("installing as administrator");
    }

    @Test
    void anotherFailureAsTheUserIsNotRetriedAsAdministrator() throws Exception {
        byte[] content = "msix".getBytes(StandardCharsets.UTF_8);
        Path tmp = Files.write(work.resolve("x"), content);
        Catalog catalog = CatalogReader.read("t", """
                { "catalog": 1, "apps": [ { "id": "tool", "name": "Tool", "version": "2.0",
                  "installers": [ { "arch": "x64", "type": "msix", "url": "https://example.com/Tool.msix",
                    "sha256": "%s" } ] } ] }
                """.formatted(Downloader.sha256(tmp)));
        ProcessRunner runner = new ProcessRunner() {
            @Override public int run(List<String> command, java.time.Duration t) {
                throw new AssertionError("retried as administrator");
            }
            @Override public int runAsUser(List<String> command, Path file, java.time.Duration t) {
                return 0x80073D02;
            }
        };
        List<Engine.Result> results = run(catalog, downloads(content), Authenticodes.none(), runner);
        assertThat(results.getFirst().status()).isEqualTo(Engine.Status.FAILED);
        assertThat(results.getFirst().detail()).contains("0x80073D02").contains("the app is open");
    }

    @Test
    void anMsiRunAsTheUserKeepsNoLogTheyCouldNotWrite() throws Exception {
        byte[] content = "msi".getBytes(StandardCharsets.UTF_8);
        Path tmp = Files.write(work.resolve("x"), content);
        Catalog catalog = CatalogReader.read("t", """
                { "catalog": 1, "apps": [ { "id": "tool", "name": "Tool", "version": "2.0",
                  "installers": [ { "arch": "x64", "type": "msi", "url": "https://example.com/tool.msi",
                    "sha256": "%s", "runAs": "user" } ] } ] }
                """.formatted(Downloader.sha256(tmp)));
        ProcessRunner runner = new ProcessRunner() {
            @Override public int run(List<String> command, java.time.Duration t) {
                throw new AssertionError("run as administrator");
            }
            @Override public int runAsUser(List<String> command, Path file, java.time.Duration t) {
                ran.add(command);
                installed.add(new InstalledApp("Tool", "2.0"));
                return 0;
            }
        };
        run(catalog, downloads(content), Authenticodes.none(), runner);
        assertThat(ran).singleElement().satisfies(cmd -> assertThat(cmd).doesNotContain("/l*v"));
    }

    @Test
    void sizes() {
        assertThat(Engine.size(512 * 1024)).isEqualTo("512 KB");
        assertThat(Engine.size(1_659_704)).isEqualTo("1.6 MB");
    }

    /** Signature checks for tests that don't use a signer. */
    static final class Authenticodes {
        static SignatureCheck none() {
            return file -> {
                throw new AssertionError("no signer in this catalog, so no signature check");
            };
        }
    }

    @Test
    void anUpdateWaitsForTheAppToBeClosedInTheWindowAndFailsInTheConsole() throws Exception {
        Catalog catalog = catalog(null, "Example Corp");
        SignatureCheck good = file -> new SignatureCheck.Result(true, "CN=Example Corp", "Valid");
        installed.add(new InstalledApp("Tool", "1.0", "C:\\Program Files\\Tool"));
        List<Step> steps = Planner.plan(catalog.apps(), installed, Arch.X64, false);
        List<List<String>> asked = new ArrayList<>();

        // the console: no one to close it, so the app fails and its installer never runs
        RunningApps open = folders -> {
            asked.add(folders);
            return List.of("tool.exe");
        };
        List<Engine.Result> results = new Engine(downloads(new byte[]{1}), good, installs("Tool", "2.0", 0),
                () -> List.copyOf(installed), open, Progress.printing(out), work).run(steps);
        assertThat(results.getFirst().status()).isEqualTo(Engine.Status.FAILED);
        assertThat(results.getFirst().detail()).isEqualTo("Tool is open (tool.exe): close it, then run inicia again");
        assertThat(asked).containsExactly(List.of("C:\\Program Files\\Tool"));
        assertThat(ran).isEmpty();

        // the window: it waits until it's closed (the second look), then installs
        List<String> events = new ArrayList<>();
        Progress window = new Progress() {
            @Override public void line(String text) { }
            @Override public boolean waitsForClose() { return true; }
            @Override public void waitingForClose(dev.inicia.catalog.App app, List<String> programs) { events.add("waiting " + programs); }
        };
        int[] looks = {0};
        RunningApps closedLater = folders -> ++looks[0] == 1 ? List.of("tool.exe") : List.of();
        results = new Engine(downloads(new byte[]{1}), good, installs("Tool", "2.0", 0),
                () -> List.copyOf(installed), closedLater, window, work).run(steps);
        assertThat(events).containsExactly("waiting [tool.exe]");
        assertThat(results.getFirst().status()).isEqualTo(Engine.Status.INSTALLED);
        assertThat(ran).hasSize(1);
    }

    @Test
    void anAppThatUpdatesWhileRunningIsntWaitedFor() throws Exception {
        Catalog catalog = CatalogReader.read("t", """
                { "catalog": 1, "apps": [ { "id": "tool", "name": "Tool", "version": "2.0", "updatesWhileRunning": true,
                  "installers": [ { "arch": "x64", "type": "msi", "url": "https://example.com/tool-2.0.msi", "signer": "Example Corp" } ] } ] }
                """);
        SignatureCheck good = file -> new SignatureCheck.Result(true, "CN=Example Corp", "Valid");
        installed.add(new InstalledApp("Tool", "1.0", "C:\\Program Files\\Tool"));
        List<Step> steps = Planner.plan(catalog.apps(), installed, Arch.X64, false);
        RunningApps open = folders -> List.of("tool.exe");
        List<Engine.Result> results = new Engine(downloads(new byte[]{1}), good, installs("Tool", "2.0", 0),
                () -> List.copyOf(installed), open, Progress.printing(out), work).run(steps);
        assertThat(results.getFirst().status()).isEqualTo(Engine.Status.INSTALLED);
    }

    @Test
    void anMsixPackageIsAddedThroughPowerShell() throws Exception {
        Catalog catalog = CatalogReader.read("t", """
                { "catalog": 1, "apps": [ { "id": "tool", "name": "Tool", "version": "2.0",
                  "installers": [ { "arch": "x64", "type": "msix", "url": "https://example.com/Tool-x64.msix", "signer": "Example Corp" } ] } ] }
                """);
        SignatureCheck good = file -> new SignatureCheck.Result(true, "CN=Example Corp", "Valid");
        List<Engine.Result> results = run(catalog, downloads(new byte[]{1}), good, installs("Tool", "2.0", 0));
        assertThat(results.getFirst().status()).isEqualTo(Engine.Status.INSTALLED);
        List<String> cmd = ran.getFirst();
        assertThat(cmd.getFirst()).endsWith("powershell.exe");
        assertThat(cmd).contains("-NoProfile", "-Command").doesNotContain("-EncodedCommand");
        String script = cmd.getLast();
        assertThat(script).contains("Add-AppxPackage -Path '" + work.resolve("tool/Tool-x64.msix") + "'");

        ran.clear();
        installed.clear();
        results = run(catalog, downloads(new byte[]{1}), good, installs("Tool", "2.0", 0x80073D02));
        assertThat(results.getFirst().detail()).isEqualTo("the installer exited with code 0x80073D02: the app is open; close it and try again");
    }

    @Test
    void anUpgradeThatLeftTheOldVersionFails() throws Exception {
        Catalog catalog = catalog(null, "Example Corp");
        SignatureCheck good = file -> new SignatureCheck.Result(true, "CN=Example Corp", "Valid");
        installed.add(new InstalledApp("Tool", "1.0"));
        // exit code 0, but Windows still lists 1.0
        ProcessRunner noOp = (command, timeout) -> 0;
        List<Engine.Result> results = run(catalog, downloads(new byte[]{1}), good, noOp);
        assertThat(results.getFirst().status()).isEqualTo(Engine.Status.FAILED);
        assertThat(results.getFirst().detail()).isEqualTo("the installer finished, but Windows still lists Tool 1.0, not 2.0");
    }

    @Test
    void anInstallerThatLeavesNothingListedFails() throws Exception {
        Catalog catalog = catalog(null, "Example Corp");
        SignatureCheck good = file -> new SignatureCheck.Result(true, "CN=Example Corp", "Valid");
        List<Engine.Result> results = run(catalog, downloads(new byte[]{1}), good, (command, timeout) -> 0);
        assertThat(results.getFirst().status()).isEqualTo(Engine.Status.FAILED);
        assertThat(results.getFirst().detail()).startsWith("the installer finished, but Windows' list of programs doesn't show Tool");
    }

    @Test
    void anOlderVersionStillListedAfterARestartNeededIsNotAFailure() throws Exception {
        Catalog catalog = catalog(null, "Example Corp");
        SignatureCheck good = file -> new SignatureCheck.Result(true, "CN=Example Corp", "Valid");
        installed.add(new InstalledApp("Tool", "1.0"));
        List<Engine.Result> results = run(catalog, downloads(new byte[]{1}), good, (command, timeout) -> 3010);
        assertThat(results.getFirst().status()).isEqualTo(Engine.Status.INSTALLED);
        assertThat(results.getFirst().rebootNeeded()).isTrue();
    }

    private static Catalog twoApps() throws Exception {
        return CatalogReader.read("t", """
                { "catalog": 1, "apps": [
                  { "id": "one", "name": "One", "version": "1.0", "installMinutes": 90,
                    "installers": [ { "arch": "x64", "type": "msi", "url": "https://example.com/one.msi", "signer": "Example Corp" } ] },
                  { "id": "two", "name": "Two", "version": "1.0",
                    "installers": [ { "arch": "x64", "type": "msi", "url": "https://example.com/two.msi", "signer": "Example Corp" } ] } ] }
                """);
    }

    @Test
    void theNextAppDownloadsWhileTheOneBeforeInstalls() throws Exception {
        Catalog catalog = twoApps();
        SignatureCheck good = file -> new SignatureCheck.Result(true, "CN=Example Corp", "Valid");
        java.util.concurrent.CountDownLatch twoDownloading = new java.util.concurrent.CountDownLatch(1);
        List<String> order = java.util.Collections.synchronizedList(new ArrayList<>());
        Downloader downloader = new Downloader("test") {
            @Override
            public Download fetch(URI url, Path target, Listener listener) throws IOException {
                order.add("download " + target.getFileName());
                if (target.getFileName().toString().equals("two.msi")) {
                    twoDownloading.countDown();
                }
                Files.write(target, new byte[]{1});
                return new Download(target, Downloader.sha256(target), 1, url);
            }
        };
        List<java.time.Duration> timeouts = new ArrayList<>();
        ProcessRunner runner = (command, timeout) -> {
            timeouts.add(timeout);
            String file = Path.of(command.get(2)).getFileName().toString();
            if (file.equals("one.msi")) {
                // two's download starts while one's installer runs
                try {
                    assertThat(twoDownloading.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
            }
            order.add("install " + file);
            installed.add(new InstalledApp(file.equals("one.msi") ? "One" : "Two", "1.0"));
            return 0;
        };
        List<Engine.Result> results = run(catalog, downloader, good, runner);
        assertThat(results).extracting(Engine.Result::status).containsOnly(Engine.Status.INSTALLED);
        assertThat(order).containsExactly("download one.msi", "download two.msi", "install one.msi", "install two.msi");
        assertThat(output.toString(StandardCharsets.UTF_8)).contains("(downloaded while the app before it installed)");
        // one's own timeout from the catalog, two's the default
        assertThat(timeouts).containsExactly(java.time.Duration.ofMinutes(90), java.time.Duration.ofMinutes(30));
    }

    @Test
    void aCancelledRunDeletesTheDownloadItStartedEarly() throws Exception {
        Catalog catalog = twoApps();
        SignatureCheck good = file -> new SignatureCheck.Result(true, "CN=Example Corp", "Valid");
        Engine[] engine = new Engine[1];
        Downloader downloader = new Downloader("test") {
            @Override
            public Download fetch(URI url, Path target, Listener listener) throws IOException {
                Files.write(target, new byte[]{1});
                return new Download(target, Downloader.sha256(target), 1, url);
            }
        };
        ProcessRunner runner = (command, timeout) -> {
            engine[0].cancel();
            installed.add(new InstalledApp("One", "1.0"));
            return 0;
        };
        List<Step> steps = Planner.plan(catalog.apps(), installed, Arch.X64, false);
        engine[0] = new Engine(downloader, good, runner, () -> List.copyOf(installed), RunningApps.none(), Progress.printing(out), work);
        List<Engine.Result> results = engine[0].run(steps);
        assertThat(results).extracting(Engine.Result::detail).containsExactly("installed 1.0", "cancelled");
        assertThat(work.resolve("two/two.msi")).doesNotExist();
    }

    @Test
    void anEarlyDownloadThatFailedFailsItsAppWhenItsTurnComes() throws Exception {
        Catalog catalog = twoApps();
        SignatureCheck good = file -> new SignatureCheck.Result(true, "CN=Example Corp", "Valid");
        Downloader downloader = new Downloader("test") {
            @Override
            public Download fetch(URI url, Path target, Listener listener) throws IOException {
                if (target.getFileName().toString().equals("two.msi")) {
                    throw new IOException("HTTP 503 from example.com (tried 3 times)");
                }
                Files.write(target, new byte[]{1});
                return new Download(target, Downloader.sha256(target), 1, url);
            }
        };
        ProcessRunner runner = (command, timeout) -> {
            installed.add(new InstalledApp("One", "1.0"));
            return 0;
        };
        List<Engine.Result> results = run(catalog, downloader, good, runner);
        assertThat(results.get(1).status()).isEqualTo(Engine.Status.FAILED);
        assertThat(results.get(1).detail()).isEqualTo("HTTP 503 from example.com (tried 3 times)");
    }
}
