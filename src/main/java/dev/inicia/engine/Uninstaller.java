package dev.inicia.engine;

import dev.inicia.catalog.App;
import dev.inicia.catalog.Installer;
import dev.inicia.catalog.InstallerType;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Removes catalog apps, silently, with what Windows' own list of programs says removes them. Who
 * runs the uninstaller follows where its entry is: one in the machine's part of the registry runs
 * as administrator, one in the signed-in user's part (which any program they run can write) and
 * an MSIX package only ever as that user, so a planted entry can't get a command run as
 * administrator.
 */
public final class Uninstaller {

    public enum Status { REMOVED, NOT_INSTALLED, FAILED }

    public record Result(App app, Status status, String detail, boolean rebootNeeded) {
    }

    /**
     * How one installed entry is removed: the command, and whether it runs as the signed-in user.
     * {@code problem} says why it can't be, when there's no command.
     */
    public record Removal(InstalledApp entry, List<String> command, boolean asUser, Optional<String> problem) {

        static Removal refused(InstalledApp entry, String why) {
            return new Removal(entry, List.of(), false, Optional.of(why));
        }
    }

    static final Duration TIMEOUT = Duration.ofMinutes(30);
    /** NSIS and Inno uninstallers copy themselves away and return at once: the entry goes later. */
    static final Duration GONE_WITHIN = Duration.ofMinutes(2);
    private static final long LOOK_EVERY_MILLIS = 2000;
    private static final Pattern PRODUCT_CODE = Pattern.compile("\\{[0-9A-Fa-f]{8}(-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}}");

    private final ProcessRunner runner;
    private final InstalledApps installedApps;
    private final Progress progress;
    private final java.util.function.LongConsumer sleep;

    public Uninstaller(ProcessRunner runner, InstalledApps installedApps, Progress progress) {
        this(runner, installedApps, progress, ms -> {
            try {
                Thread.sleep(ms);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    Uninstaller(ProcessRunner runner, InstalledApps installedApps, Progress progress, java.util.function.LongConsumer sleep) {
        this.runner = runner;
        this.installedApps = installedApps;
        this.progress = progress;
        this.sleep = sleep;
    }

    /** How each installed entry of the app would be removed; empty when it isn't installed. */
    public static List<Removal> plan(App app, List<InstalledApp> installed) {
        List<Removal> out = new ArrayList<>();
        for (InstalledApp entry : Planner.installedEntries(app, installed)) {
            out.add(removal(app, entry));
        }
        return out;
    }

    static Removal removal(App app, InstalledApp entry) {
        boolean asUser = entry.source() != InstalledApp.Source.MACHINE;
        if (entry.source() == InstalledApp.Source.PACKAGE) {
            if (entry.packageName().isEmpty()) {
                return Removal.refused(entry, "Windows didn't give the package's full name");
            }
            return new Removal(entry, InstallerCommand.removePackage(entry.packageName()), true, Optional.empty());
        }
        String code = entry.productCode();
        if (code.isEmpty()) {
            // "MsiExec.exe /X{…}": an MSI whose key isn't marked as one
            String command = entry.uninstall().isEmpty() ? entry.quietUninstall() : entry.uninstall();
            Matcher m = PRODUCT_CODE.matcher(command);
            if (command.toLowerCase(Locale.ROOT).contains("msiexec") && m.find()) {
                code = m.group();
            }
        }
        if (!code.isEmpty()) {
            return new Removal(entry, List.of(InstallerCommand.system32("msiexec.exe").toString(), "/x", code,
                    "/qn", "/norestart"), asUser, Optional.empty());
        }
        List<String> command;
        if (!entry.quietUninstall().isEmpty()) {
            Optional<List<String>> quiet = CommandLines.split(entry.quietUninstall());
            if (quiet.isEmpty()) {
                return Removal.refused(entry, "its quiet uninstall command can't be read: " + entry.quietUninstall());
            }
            command = quiet.get();
        } else if (!entry.uninstall().isEmpty()) {
            Optional<List<String>> plain = CommandLines.split(entry.uninstall());
            Optional<InstallerType> type = app.installers().stream().map(Installer::type)
                    .filter(t -> t == InstallerType.NSIS || t == InstallerType.INNO).findFirst();
            if (plain.isEmpty() || type.isEmpty()) {
                return Removal.refused(entry, "Windows has no silent way to remove it: use Settings > Apps");
            }
            command = new ArrayList<>(plain.get());
            command.addAll(type.get() == InstallerType.NSIS ? List.of("/S")
                    : List.of("/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART"));
        } else {
            return Removal.refused(entry, "Windows has no uninstall command for it: use Settings > Apps");
        }
        String program = command.getFirst();
        // a bare name would be searched for (inicia's own folder first), and run as administrator
        if (!program.matches("(?i)[a-z]:\\\\.+")) {
            return Removal.refused(entry, "its uninstaller isn't given by its full path: " + program);
        }
        if (!asUser && program.toLowerCase(Locale.ROOT).matches("[a-z]:\\\\users\\\\.*")) {
            // in someone's profile, which they can change: not run as administrator
            return Removal.refused(entry, "its uninstaller is in a user's folder, which inicia won't run as administrator: " + program);
        }
        return new Removal(entry, List.copyOf(command), asUser, Optional.empty());
    }

    /** Removes every installed entry of each app, then checks Windows no longer lists them. */
    public List<Result> run(List<App> apps) throws InterruptedException {
        List<Result> results = new ArrayList<>();
        for (App app : apps) {
            Result r = removeOne(app);
            results.add(r);
        }
        return results;
    }

    private Result removeOne(App app) throws InterruptedException {
        try {
            List<Removal> removals = plan(app, installedApps.list());
            if (removals.isEmpty()) {
                progress.line(app.name() + ": not installed");
                return new Result(app, Status.NOT_INSTALLED, "not installed", false);
            }
            boolean reboot = false;
            for (Removal r : removals) {
                String what = r.entry().displayName() + (r.entry().version().isEmpty() ? "" : " " + r.entry().version());
                if (r.problem().isPresent()) {
                    return failed(app, what + ": " + r.problem().get());
                }
                progress.line(what + ": removing" + (r.asUser() ? " (as the signed-in user)" : ""));
                int code = r.asUser()
                        ? runner.runAsUser(r.command(), null, TIMEOUT)
                        : runner.run(r.command(), TIMEOUT);
                // 1605: Windows Installer doesn't know it, so it's gone already
                if (code == 1605) {
                    continue;
                }
                InstallerCommand.Outcome outcome = InstallerCommand.outcome(code);
                if (outcome == InstallerCommand.Outcome.FAILED) {
                    String why = InstallerCommand.explain(code).map(s -> ": " + s).orElse("");
                    return failed(app, what + ": the uninstaller exited with code " + code + why);
                }
                reboot |= outcome == InstallerCommand.Outcome.OK_REBOOT;
            }
            // the entries go when the uninstaller is really done, which some do after returning
            for (long looks = GONE_WITHIN.toMillis() / LOOK_EVERY_MILLIS; ; looks--) {
                List<InstalledApp> left = Planner.installedEntries(app, installedApps.list());
                if (left.isEmpty() || reboot) {
                    break;
                }
                if (looks <= 0) {
                    return failed(app, "the uninstaller finished, but Windows still lists " + left.getFirst().displayName());
                }
                sleep.accept(LOOK_EVERY_MILLIS);
            }
            String detail = reboot ? "removed (restart Windows to finish)" : "removed";
            progress.line("  " + detail);
            return new Result(app, Status.REMOVED, detail, reboot);
        } catch (IOException e) {
            return failed(app, Downloader.describe(e));
        }
    }

    private Result failed(App app, String why) {
        progress.line("  FAILED: " + why);
        return new Result(app, Status.FAILED, why, false);
    }
}
