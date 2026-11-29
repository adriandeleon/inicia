package dev.inicia.engine;

import dev.inicia.windows.Elevation;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CommandLinesTest {

    @Test
    void quotedProgramAndArguments() {
        assertThat(CommandLines.split("\"C:\\Program Files\\7-Zip\\Uninstall.exe\""))
                .contains(List.of("C:\\Program Files\\7-Zip\\Uninstall.exe"));
        assertThat(CommandLines.split("\"C:\\Program Files (x86)\\App\\unins000.exe\" /SILENT /LOG=\"C:\\x y\\log.txt\""))
                .contains(List.of("C:\\Program Files (x86)\\App\\unins000.exe", "/SILENT", "/LOG=C:\\x y\\log.txt"));
    }

    @Test
    void anUnquotedPathWithSpacesEndsAtItsExe() {
        assertThat(CommandLines.split("C:\\Program Files\\VideoLAN\\VLC\\uninstall.exe /S"))
                .contains(List.of("C:\\Program Files\\VideoLAN\\VLC\\uninstall.exe", "/S"));
        // ".exe" inside a folder name isn't the end
        assertThat(CommandLines.split("C:\\Tools\\a.exe dir\\remove.exe --quiet"))
                .contains(List.of("C:\\Tools\\a.exe", "dir\\remove.exe", "--quiet"));
    }

    @Test
    void nothingToRun() {
        assertThat(CommandLines.split("  ")).isEmpty();
        assertThat(CommandLines.split("\"C:\\unclosed")).isEmpty();
    }

    @Test
    void argumentsRoundTripWithTheJoinIniciaUsesForRelaunching() {
        List<String> args = List.of("plain", "with space", "quote\"inside", "trailing\\", "back\\\\slash \"q\"", "", "tab\there");
        String line = Elevation.commandLine(args);
        assertThat(CommandLines.arguments(line)).isEqualTo(args);
        assertThat(CommandLines.split("\"C:\\x.exe\" " + line)).contains(
                java.util.stream.Stream.concat(java.util.stream.Stream.of("C:\\x.exe"), args.stream()).toList());
    }
}
