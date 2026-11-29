package dev.inicia.windows;

import dev.inicia.catalog.Arch;
import dev.inicia.catalog.Installer;
import dev.inicia.catalog.InstallerType;
import dev.inicia.engine.InstalledApp;
import dev.inicia.engine.InstallerCommand;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WindowsTest {

    @Test
    void parsesInstalledList() {
        String out = "7-Zip 26.06 (x64)\t26.06\r\nNotepad++ (64-bit x64)\t8.9.9.1\r\nNo Version App\t\r\n\r\nÉditeur\t1.0\n";
        assertThat(WindowsInstalledApps.parse(out)).containsExactly(
                new InstalledApp("7-Zip 26.06 (x64)", "26.06"),
                new InstalledApp("Notepad++ (64-bit x64)", "8.9.9.1"),
                new InstalledApp("No Version App", ""),
                new InstalledApp("Éditeur", "1.0"));
    }

    @Test
    void anMsixInstallFitsInAScheduledTasksArguments() throws Exception {
        Installer msix = new Installer(Arch.ARM64, InstallerType.MSIX, URI.create("https://e.com/ChatGPT-arm64.msix"),
                Optional.of("0".repeat(64)), Optional.empty(), List.of(), OptionalLong.empty(), false);
        Path file = Path.of("C:\\Users\\Administrator.CONTOSO\\AppData\\Local\\Temp\\inicia-8135601874326940512\\chatgpt\\ChatGPT-arm64.msix");
        List<String> cmd = InstallerCommand.build(msix, file, null);
        String args = UserTask.arguments(cmd);
        // the script is the last argument, quoted once as a whole: it has no double quotes of its own
        assertThat(args).endsWith(" \"" + cmd.getLast() + "\"");
        assertThat(args.length()).isLessThan(UserTask.MAX_ARGUMENTS / 2);
    }

    @Test
    void aCommandLineTooLongForATaskIsRefused() {
        List<String> cmd = List.of("C:\\setup.exe", "x".repeat(UserTask.MAX_ARGUMENTS + 1));
        assertThatThrownBy(() -> UserTask.arguments(cmd)).isInstanceOf(IOException.class).hasMessageContaining("too long");
    }

    @Test
    void commandLineRoundTripsThroughWindowsRules() {
        assertThat(Elevation.commandLine(List.of("install", "7zip", "--pause"))).isEqualTo("install 7zip --pause");
        assertThat(Elevation.commandLine(List.of("--catalog", "C:\\My Files\\apps.json")))
                .isEqualTo("--catalog \"C:\\My Files\\apps.json\"");
        // a trailing backslash before the closing quote is doubled, so it doesn't escape the quote
        assertThat(Elevation.commandLine(List.of("C:\\My Dir\\"))).isEqualTo("\"C:\\My Dir\\\\\"");
        assertThat(Elevation.commandLine(List.of("say \"hi\""))).isEqualTo("\"say \\\"hi\\\"\"");
        assertThat(Elevation.commandLine(List.of(""))).isEqualTo("\"\"");
    }

    @Test
    void parsesWhatUninstallNeeds() {
        String out = "7-Zip 26.06 (x64)\t26.06\tC:\\Program Files\\7-Zip\tmachine\t\t\"C:\\Program Files\\7-Zip\\Uninstall.exe\"\t\t\n"
                + "Tool\t1.0\t\tuser\tC:\\Users\\ada\\t.exe /S\t\t\t\n"
                + "PuTTY\t0.85.0.0\t\tmachine\t\tMsiExec.exe /X{AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE}\t{AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE}\t\n"
                + "Claude\t1.2.3.0\tC:\\Program Files\\WindowsApps\\Claude\tpackage\t\t\t\tClaude_1.2.3.0_x64__abc\n";
        List<InstalledApp> apps = WindowsInstalledApps.parse(out);
        assertThat(apps).extracting(InstalledApp::source).containsExactly(
                InstalledApp.Source.MACHINE, InstalledApp.Source.USER, InstalledApp.Source.MACHINE, InstalledApp.Source.PACKAGE);
        assertThat(apps.get(0).uninstall()).isEqualTo("\"C:\\Program Files\\7-Zip\\Uninstall.exe\"");
        assertThat(apps.get(1).quietUninstall()).isEqualTo("C:\\Users\\ada\\t.exe /S");
        assertThat(apps.get(2).productCode()).isEqualTo("{AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE}");
        assertThat(apps.get(3).packageName()).isEqualTo("Claude_1.2.3.0_x64__abc");
    }

    @Test
    void aDeclinedPromptAndOtherFailuresAreTold() throws IOException {
        assertThat(Elevation.exitCode("0\r\n")).isZero();
        assertThat(Elevation.exitCode("1223")).isEqualTo(Elevation.DECLINED);
        assertThatThrownBy(() -> Elevation.exitCode("error This command cannot be run due to the error: The file cannot be accessed."))
                .hasMessage("Windows couldn't start inicia as administrator: This command cannot be run due to the error: "
                        + "The file cannot be accessed.");
        assertThatThrownBy(() -> Elevation.exitCode("")).hasMessage("Windows couldn't start inicia as administrator");
    }

    @Test
    void aPowerShellErrorIsCutToItsLastLines() {
        assertThat(PowerShell.lastLines("\r\nline one\r\n  line two \r\nline three\r\nline four\r\n"))
                .isEqualTo("line two line three line four");
        assertThat(PowerShell.lastLines("x".repeat(400))).hasSize(301).endsWith("…");
        assertThat(PowerShell.lastLines("")).isEmpty();
    }
}
