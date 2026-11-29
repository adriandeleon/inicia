package dev.inicia.cli;

import dev.inicia.catalog.App;
import dev.inicia.catalog.Catalog;
import dev.inicia.engine.InstalledApp;
import dev.inicia.engine.Progress;
import dev.inicia.engine.Uninstaller;
import dev.inicia.windows.Elevation;
import dev.inicia.windows.InstanceLock;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

@Command(name = "uninstall", mixinStandardHelpOptions = true,
        description = {
                "Removes catalog apps, silently, with the uninstaller Windows lists for each. Apps",
                "they require stay: other programs may use them. An uninstaller found in the",
                "signed-in user's part of the registry only ever runs as that user."})
final class UninstallCommand implements Callable<Integer> {

    @Parameters(paramLabel = "<id>", arity = "1..*", description = "Apps to remove (cat-<category> and suite-<suite> too).")
    List<String> ids = new ArrayList<>();

    @Option(names = "--dry-run", description = "Show what would be run, and do nothing.")
    boolean dryRun;

    @Option(names = {"-q", "--quiet"}, description = "Print nothing unless something fails; the exit code says how it went.")
    boolean quiet;

    @Option(names = "--pause", hidden = true, description = "Wait for Enter before exiting (its own window).")
    boolean pause;

    @Mixin
    CatalogOptions catalog = new CatalogOptions();

    @Override
    public Integer call() throws Exception {
        try {
            return uninstall();
        } finally {
            if (pause) {
                System.out.println();
                System.out.print("Press Enter to close this window.");
                System.out.flush();
                System.in.read();
            }
        }
    }

    private int uninstall() throws Exception {
        if (ids.contains(Catalog.ALL)) {
            System.err.println("inicia uninstall doesn't take all: name the apps to remove.");
            return 2;
        }
        java.io.PrintStream out = quiet ? new java.io.PrintStream(java.io.OutputStream.nullOutputStream()) : System.out;
        Catalog cat = catalog.load(ids);
        List<App> apps = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        for (String id : cat.expand(ids)) {
            cat.app(id).ifPresentOrElse(apps::add, () -> unknown.add(id));
        }
        if (!unknown.isEmpty()) {
            System.err.println("not in the catalog: " + String.join(", ", unknown) + " (inicia list shows what is)");
            return 2;
        }
        if (!Platform.isWindows() && !dryRun) {
            System.err.println("inicia removes Windows apps; on this system only --dry-run works.");
            return 2;
        }

        List<InstalledApp> installed = Platform.installed();
        long toRemove = 0;
        for (App app : apps) {
            List<Uninstaller.Removal> removals = Uninstaller.plan(app, installed);
            if (removals.isEmpty()) {
                out.println("  " + app.id() + "  not installed");
            }
            for (Uninstaller.Removal r : removals) {
                String what = r.entry().displayName() + (r.entry().version().isEmpty() ? "" : " " + r.entry().version());
                if (r.problem().isPresent()) {
                    out.println("  " + app.id() + "  " + what + ": can't be removed silently: " + r.problem().get());
                } else {
                    toRemove++;
                    out.println("  " + app.id() + "  " + what + ": " + (r.asUser() ? "as the signed-in user: " : "")
                            + Elevation.commandLine(r.command()));
                }
            }
        }
        if (dryRun || toRemove == 0) {
            if (toRemove == 0) {
                out.println("Nothing to remove.");
            }
            return 0;
        }
        if (!Elevation.isElevated()) {
            if (!Platform.isNativeImage()) {
                System.err.println("Uninstallers need administrator rights: run this from an administrator terminal.");
                return 3;
            }
            List<String> args = new ArrayList<>(List.of("uninstall"));
            args.addAll(ids);
            args.addAll(catalog.relaunchArgs());
            int code = Installation.relaunchElevated(args, quiet, out);
            pause = false;
            return code;
        }

        Uninstaller uninstaller = new Uninstaller(Installation.runner(), Platform.installedApps(), Progress.printing(out));
        out.println();
        List<Uninstaller.Result> results;
        try (InstanceLock lock = InstanceLock.acquire(
                () -> out.println("Another inicia is installing apps: waiting for it to finish."), () -> false)) {
            results = uninstaller.run(apps);
        }
        List<Uninstaller.Result> failed = results.stream().filter(r -> r.status() == Uninstaller.Status.FAILED).toList();
        long removed = results.stream().filter(r -> r.status() == Uninstaller.Status.REMOVED).count();
        out.println();
        out.println("Done: " + removed + " removed, " + failed.size() + " failed.");
        for (Uninstaller.Result r : failed) {
            out.println("  " + r.app().name() + ": " + r.detail());
            if (quiet) {
                System.err.println(r.app().name() + ": " + r.detail());
            }
        }
        if (results.stream().anyMatch(Uninstaller.Result::rebootNeeded)) {
            out.println("Restart Windows to finish removing them.");
        }
        return failed.isEmpty() ? 0 : 1;
    }
}
