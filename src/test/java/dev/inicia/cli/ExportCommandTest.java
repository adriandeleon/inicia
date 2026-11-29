package dev.inicia.cli;

import dev.inicia.catalog.Arch;
import dev.inicia.catalog.CatalogReader;
import dev.inicia.engine.InstalledApp;
import dev.inicia.engine.Planner;
import dev.inicia.engine.Selection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ExportCommandTest {

    @Test
    void theListReadsBackAsAnInstallList(@TempDir Path tmp) throws Exception {
        var catalog = CatalogReader.builtIn();
        var steps = Planner.plan(catalog.apps(),
                List.of(new InstalledApp("7-Zip 26.06 (x64)", "26.06"), new InstalledApp("VLC media player", "3.0.20")),
                Arch.X64, false);
        List<String> lines = ExportCommand.lines(steps);
        assertThat(lines.getFirst()).startsWith("# the catalog apps installed on ");
        Path file = Files.write(tmp.resolve("apps.txt"), lines);
        assertThat(Selection.fromListFile(file)).containsExactly("7zip", "vlc");
    }
}
