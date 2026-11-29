package dev.inicia.cli;

import dev.inicia.catalog.Catalog;
import dev.inicia.engine.Planner;
import dev.inicia.engine.Step;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

@Command(name = "export", mixinStandardHelpOptions = true,
        description = {
                "Writes the ids of the catalog apps installed here, one per line, for setting up",
                "another PC the same way: inicia install -f apps.txt."})
final class ExportCommand implements Callable<Integer> {

    @Option(names = {"-o", "--output"}, paramLabel = "<file>", description = "Write them to this file, not the console.")
    Path output;

    @Mixin
    CatalogOptions catalog = new CatalogOptions();

    @Override
    public Integer call() throws Exception {
        Catalog cat = catalog.load();
        List<Step> steps = Planner.plan(cat.apps(), Platform.installed(), Platform.arch(), false);
        List<String> lines = lines(steps);
        if (output == null) {
            lines.forEach(System.out::println);
        } else {
            Files.write(output, lines, StandardCharsets.UTF_8);
            System.out.println((lines.size() - 1) + " apps written to " + output + ": inicia install -f " + output);
        }
        return 0;
    }

    /** A comment saying where the list is from, then one id per installed app, with its name. */
    static List<String> lines(List<Step> steps) {
        List<String> lines = new ArrayList<>();
        lines.add("# the catalog apps installed on " + host() + ", " + LocalDate.now() + ": inicia install -f <this file>");
        int width = steps.stream().mapToInt(s -> s.app().id().length()).max().orElse(0);
        for (Step s : Planner.onlyInstalled(steps)) {
            lines.add(String.format("%-" + width + "s  # %s", s.app().id(), s.app().name()));
        }
        return lines;
    }

    private static String host() {
        String name = System.getenv("COMPUTERNAME");
        return name == null || name.isBlank() ? "this PC" : name;
    }
}
