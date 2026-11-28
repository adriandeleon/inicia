package dev.inicia.engine;

import dev.inicia.catalog.Arch;
import dev.inicia.catalog.Installer;
import dev.inicia.catalog.InstallerType;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class InstallerCommandTest {

    private static Installer installer(InstallerType type, String... args) {
        return new Installer(Arch.X64, type, URI.create("https://e.com/x"), Optional.of("0".repeat(64)), Optional.empty(), List.of(args), java.util.OptionalLong.empty(), false);
    }

    @Test
    void commandPerType() {
        Path file = Path.of("C:/t/setup.exe");
        assertThat(InstallerCommand.build(installer(InstallerType.NSIS), file, null))
                .containsExactly(file.toString(), "/S");
        assertThat(InstallerCommand.build(installer(InstallerType.INNO, "/MERGETASKS=!desktopicon"), file, null))
                .containsExactly(file.toString(), "/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART", "/SP-", "/MERGETASKS=!desktopicon");
        assertThat(InstallerCommand.build(installer(InstallerType.EXE, "--silent", "--no-launch"), file, null))
                .containsExactly(file.toString(), "--silent", "--no-launch");
        Path msi = Path.of("C:/t/x.msi");
        Path log = Path.of("C:/t/msiexec.log");
        assertThat(InstallerCommand.build(installer(InstallerType.MSI, "ADDDESKTOPICON=0"), msi, log))
                .containsExactly(InstallerCommand.system32("msiexec.exe").toString(), "/i", msi.toString(), "/qn", "/norestart", "/l*v", log.toString(), "ADDDESKTOPICON=0");
    }

    @Test
    void msixIsAddedByAHiddenPowerShell() {
        Path msix = Path.of("C:/Users/O'Neil/AppData/Local/Temp/inicia-1/claude/Claude.msix");
        List<String> cmd = InstallerCommand.build(installer(InstallerType.MSIX), msix, null);
        assertThat(cmd.getFirst()).isEqualTo(InstallerCommand.system32("WindowsPowerShell", "v1.0", "powershell.exe").toString());
        assertThat(cmd).containsSubsequence("-WindowStyle", "Hidden").containsSubsequence("-Command")
                .doesNotContain("-EncodedCommand");
        String script = cmd.getLast();
        assertThat(script).contains("Add-AppxPackage -Path '" + msix.toString().replace("'", "''") + "'")
                .doesNotContain("\"");
    }

    @Test
    void typographicQuotesAreDoubledToo() {
        assertThat(InstallerCommand.singleQuoted("C:\\Users\\O\u2019Brien\\a'b.msix"))
                .isEqualTo("'C:\\Users\\O\u2019\u2019Brien\\a''b.msix'");
    }

    @Test
    void exitCodes() {
        assertThat(InstallerCommand.outcome(0)).isEqualTo(InstallerCommand.Outcome.OK);
        assertThat(InstallerCommand.outcome(3010)).isEqualTo(InstallerCommand.Outcome.OK_REBOOT);
        assertThat(InstallerCommand.outcome(1641)).isEqualTo(InstallerCommand.Outcome.OK_REBOOT);
        assertThat(InstallerCommand.outcome(1603)).isEqualTo(InstallerCommand.Outcome.FAILED);
        assertThat(InstallerCommand.explain(42)).isEmpty();
    }

    @Test
    void signerMatchesCnOrOExactly() {
        SignatureCheck.Result r = new SignatureCheck.Result(true,
                "CN=Mozilla Corporation, OU=Firefox Engineering Operations, O=Mozilla Corporation, L=San Francisco, S=California, C=US", "Valid");
        assertThat(r.signedBy("Mozilla Corporation")).isTrue();
        assertThat(r.signedBy("mozilla corporation")).isTrue();
        assertThat(r.signedBy("Mozilla")).isFalse();
        assertThat(r.signedBy("Firefox Engineering Operations")).isFalse();
        SignatureCheck.Result quoted = new SignatureCheck.Result(true, "CN=\"Example, Inc.\", O=\"Example, Inc.\", C=US", "Valid");
        assertThat(quoted.signedBy("Example, Inc.")).isTrue();
        assertThat(new SignatureCheck.Result(true, "CN=\"Dropbox, Inc\", O=\"Dropbox, Inc\", L=San Francisco, S=California, C=US", "Valid")
                .signedBy("Dropbox, Inc")).isTrue();
        assertThat(new SignatureCheck.Result(true, "CN=Martin Přikryl, O=Martin Přikryl, C=CZ", "Valid")
                .signedBy("Martin Přikryl")).isTrue();
    }

    @Test
    void aQuotedCommaCantSmuggleInAnotherSigner() {
        SignatureCheck.Result evil = new SignatureCheck.Result(true,
                "CN=\"Evil, O=Mozilla Corporation\", O=Evil Ltd, C=US", "Valid");
        assertThat(evil.signedBy("Mozilla Corporation")).isFalse();
        assertThat(evil.signedBy("Evil, O=Mozilla Corporation")).isTrue();
        assertThat(evil.signedBy("Evil Ltd")).isTrue();
        SignatureCheck.Result doubled = new SignatureCheck.Result(true, "CN=\"Say \"\"Hi\"\", Inc\", C=US", "Valid");
        assertThat(doubled.signedBy("Say \"Hi\", Inc")).isTrue();
        SignatureCheck.Result multi = new SignatureCheck.Result(true, "CN=Tool + O=Example Corp, C=US", "Valid");
        assertThat(multi.signedBy("Example Corp")).isTrue();
    }
}
