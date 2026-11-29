package dev.inicia.cli;

import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

@Command(name = "update", mixinStandardHelpOptions = true,
        description = {
                "Upgrades the catalog apps installed here that have a newer version in the catalog,",
                "and installs nothing new: a command for a scheduled task. Apps the catalog fetches",
                "as \"latest\" update themselves and are left alone."})
final class UpdateCommand implements Callable<Integer> {

    @Parameters(paramLabel = "<id>", arity = "0..*",
            description = "Only these apps (all, cat-<category> and suite-<suite> too); default: every catalog app installed here.")
    List<String> ids = new ArrayList<>();

    @Option(names = "--dry-run", description = "Show what would be upgraded, and do nothing.")
    boolean dryRun;

    @Option(names = {"-q", "--quiet"},
            description = "Print nothing unless something fails; the exit code says how it went.")
    boolean quiet;

    @Option(names = "--log", paramLabel = "<file>", description = "Also append everything to this file.")
    Path log;

    @Option(names = "--pause", hidden = true, description = "Wait for Enter before exiting (its own window).")
    boolean pause;

    @Mixin
    CatalogOptions catalog = new CatalogOptions();

    @Override
    public Integer call() throws Exception {
        InstallCommand install = new InstallCommand();
        install.update = true;
        install.ids = ids;
        install.dryRun = dryRun;
        install.quiet = quiet;
        install.log = log;
        install.pause = pause;
        install.catalog = catalog;
        return install.call();
    }
}
