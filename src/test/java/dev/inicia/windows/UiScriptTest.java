package dev.inicia.windows;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The window's script, checked without a window: it must parse, and it mustn't use -like or
 * -match on what's typed (a "[" in the search box once broke the picker). Needs PowerShell (pwsh
 * on Linux and macOS, as GitHub's runners have it); skipped without.
 */
class UiScriptTest {

    private static final Path SCRIPT = Path.of("src/main/resources/dev/inicia/windows/ui.ps1");

    private static String powershell() {
        for (String exe : new String[]{"pwsh", "powershell"}) {
            try {
                Process p = new ProcessBuilder(exe, "-NoProfile", "-Command", "exit 0").redirectErrorStream(true).start();
                p.getInputStream().readAllBytes();
                if (p.waitFor(30, TimeUnit.SECONDS) && p.exitValue() == 0) {
                    return exe;
                }
            } catch (IOException | InterruptedException e) {
                // try the next
            }
        }
        return null;
    }

    @Test
    void theWindowsScriptParses() throws Exception {
        String exe = powershell();
        Assumptions.assumeTrue(exe != null, "no PowerShell here");
        ProcessBuilder p = new ProcessBuilder(exe, "-NoProfile", "-NonInteractive", "-Command",
                "$e = $null; [void][System.Management.Automation.Language.Parser]::ParseFile($env:INICIA_SCRIPT, [ref]$null, [ref]$e); "
                        + "$e | ForEach-Object { $_.ToString() }")
                .redirectErrorStream(true);
        p.environment().put("INICIA_SCRIPT", SCRIPT.toAbsolutePath().toString());
        Process run = p.start();
        String out = new String(run.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(run.waitFor(60, TimeUnit.SECONDS)).isTrue();
        assertThat(out.strip()).as("parse errors in ui.ps1").isEmpty();
    }

    @Test
    void theSearchTreatsWhatsTypedAsPlainText() throws IOException {
        String script = Files.readString(SCRIPT);
        String filter = script.substring(script.indexOf("function Filter-Picker"), script.indexOf("function Show-Picker"));
        assertThat(filter).doesNotContain("-like").doesNotContain("-match").contains("IndexOf($text");
    }
}
