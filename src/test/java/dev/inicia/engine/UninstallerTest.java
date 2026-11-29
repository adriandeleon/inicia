package dev.inicia.engine;

import dev.inicia.catalog.App;
import dev.inicia.catalog.CatalogReader;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static dev.inicia.engine.InstalledApp.Source.MACHINE;
import static dev.inicia.engine.InstalledApp.Source.PACKAGE;
import static dev.inicia.engine.InstalledApp.Source.USER;
import static org.assertj.core.api.Assertions.assertThat;

class UninstallerTest {

    private static final String MSIEXEC = InstallerCommand.system32("msiexec.exe").toString();
    private static final String CODE = "{23170F69-40C1-2702-2600-000001000000}";

    private static App app(String type) throws Exception {
        return CatalogReader.read("t", """
                { "catalog": 1, "apps": [ { "id": "tool", "name": "Tool", "version": "2.0",
                  "installers": [ { "arch": "x64", "type": "%s", "url": "https://example.com/tool.%s", "signer": "Example",
                    "args": ["/quiet"] } ] } ] }
                """.formatted(type, type.equals("msi") ? "msi" : "exe")).app("tool").orElseThrow();
    }

    private static InstalledApp entry(InstalledApp.Source source, String quiet, String uninstall, String code) {
        return new InstalledApp("Tool", "2.0", "", source, quiet, uninstall, code, "");
    }

    @Test
    void anMsiIsRemovedByItsProductCode() throws Exception {
        Uninstaller.Removal r = Uninstaller.removal(app("msi"), entry(MACHINE, "", "MsiExec.exe /X" + CODE, CODE));
        assertThat(r.command()).containsExactly(MSIEXEC, "/x", CODE, "/qn", "/norestart");
        assertThat(r.asUser()).isFalse();
        // a key not marked as an MSI, whose command says it is one
        r = Uninstaller.removal(app("exe"), entry(MACHINE, "", "MsiExec.exe /I" + CODE, ""));
        assertThat(r.command()).containsExactly(MSIEXEC, "/x", CODE, "/qn", "/norestart");
    }

    @Test
    void theQuietCommandIsUsedAsItIs() throws Exception {
        Uninstaller.Removal r = Uninstaller.removal(app("exe"),
                entry(MACHINE, "\"C:\\Program Files\\Tool\\uninstall.exe\" --silent", "\"C:\\Program Files\\Tool\\uninstall.exe\"", ""));
        assertThat(r.command()).containsExactly("C:\\Program Files\\Tool\\uninstall.exe", "--silent");
        assertThat(r.problem()).isEmpty();
    }

    @Test
    void nsisAndInnoUninstallersGetTheirSilentSwitches() throws Exception {
        assertThat(Uninstaller.removal(app("nsis"), entry(MACHINE, "", "C:\\Program Files\\Tool\\uninst.exe", "")).command())
                .containsExactly("C:\\Program Files\\Tool\\uninst.exe", "/S");
        assertThat(Uninstaller.removal(app("inno"), entry(MACHINE, "", "\"C:\\Program Files\\Tool\\unins000.exe\"", "")).command())
                .containsExactly("C:\\Program Files\\Tool\\unins000.exe", "/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART");
    }

    @Test
    void whatCantBeRemovedSilentlyIsRefused() throws Exception {
        // an exe installer's plain UninstallString would open its window
        assertThat(Uninstaller.removal(app("exe"), entry(MACHINE, "", "\"C:\\Program Files\\Tool\\uninstall.exe\"", "")).problem())
                .hasValueSatisfying(p -> assertThat(p).contains("no silent way"));
        assertThat(Uninstaller.removal(app("exe"), entry(MACHINE, "", "", "")).problem()).isPresent();
        // a bare name would be searched for
        assertThat(Uninstaller.removal(app("nsis"), entry(MACHINE, "", "uninst.exe", "")).problem())
                .hasValueSatisfying(p -> assertThat(p).contains("full path"));
    }

    @Test
    void aUsersOwnEntryOnlyRunsAsThem() throws Exception {
        Uninstaller.Removal r = Uninstaller.removal(app("nsis"),
                entry(USER, "", "C:\\Users\\ada\\AppData\\Local\\Tool\\uninst.exe", ""));
        assertThat(r.asUser()).isTrue();
        assertThat(r.problem()).isEmpty();
        // the machine's entry pointing into someone's profile isn't run as administrator
        assertThat(Uninstaller.removal(app("nsis"), entry(MACHINE, "", "C:\\Users\\ada\\AppData\\Local\\Tool\\uninst.exe", "")).problem())
                .hasValueSatisfying(p -> assertThat(p).contains("user's folder"));
        // nor is a user's MSI
        assertThat(Uninstaller.removal(app("msi"), entry(USER, "", "", CODE)).asUser()).isTrue();
    }

    @Test
    void aPackageIsRemovedAsTheUser() throws Exception {
        InstalledApp pkg = new InstalledApp("Tool", "2.0", "", PACKAGE, "", "", "", "Tool_2.0.0.0_x64__abc");
        Uninstaller.Removal r = Uninstaller.removal(app("exe"), pkg);
        assertThat(r.asUser()).isTrue();
        assertThat(r.command().getLast()).contains("Remove-AppxPackage -Package 'Tool_2.0.0.0_x64__abc'");
    }

    // --- running ---

    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    private final Progress progress = Progress.printing(new PrintStream(output, true, StandardCharsets.UTF_8));
    private final List<InstalledApp> installed = new ArrayList<>();
    private final List<String> ran = new ArrayList<>();

    private Uninstaller uninstaller(int exitCode, boolean removes) {
        ProcessRunner runner = new ProcessRunner() {
            @Override
            public int run(List<String> command, java.time.Duration timeout) {
                ran.add("admin " + command.getFirst());
                if (removes) {
                    installed.clear();
                }
                return exitCode;
            }

            @Override
            public int runAsUser(List<String> command, java.nio.file.Path file, java.time.Duration timeout) {
                ran.add("user " + command.getFirst());
                if (removes) {
                    installed.clear();
                }
                return exitCode;
            }
        };
        return new Uninstaller(runner, () -> List.copyOf(installed), progress, ms -> { });
    }

    @Test
    void removedAndCheckedGone() throws Exception {
        installed.add(entry(MACHINE, "", "", CODE));
        List<Uninstaller.Result> results = uninstaller(0, true).run(List.of(app("msi")));
        assertThat(results).singleElement().satisfies(r -> assertThat(r.status()).isEqualTo(Uninstaller.Status.REMOVED));
        assertThat(ran).containsExactly("admin " + MSIEXEC);
    }

    @Test
    void anEntryThatStaysListedIsAFailure() throws Exception {
        installed.add(entry(MACHINE, "", "", CODE));
        List<Uninstaller.Result> results = uninstaller(0, false).run(List.of(app("msi")));
        assertThat(results.getFirst().status()).isEqualTo(Uninstaller.Status.FAILED);
        assertThat(results.getFirst().detail()).isEqualTo("the uninstaller finished, but Windows still lists Tool");
    }

    @Test
    void notInstalledAndUnknownProductAreNotFailures() throws Exception {
        List<Uninstaller.Result> results = uninstaller(0, true).run(List.of(app("msi")));
        assertThat(results.getFirst().status()).isEqualTo(Uninstaller.Status.NOT_INSTALLED);
        assertThat(ran).isEmpty();

        installed.add(entry(MACHINE, "", "", CODE));
        results = uninstaller(1605, true).run(List.of(app("msi")));
        assertThat(results.getFirst().status()).isEqualTo(Uninstaller.Status.REMOVED);
    }

    @Test
    void aFailingUninstallerSaysItsCode() throws Exception {
        installed.add(entry(USER, "", "C:\\Users\\ada\\Tool\\uninst.exe", ""));
        List<Uninstaller.Result> results = uninstaller(1618, false).run(List.of(app("nsis")));
        assertThat(results.getFirst().detail()).isEqualTo("Tool 2.0: the uninstaller exited with code 1618: "
                + "another installation is already running; try again when it's done");
        assertThat(ran).containsExactly("user C:\\Users\\ada\\Tool\\uninst.exe");
    }
}
