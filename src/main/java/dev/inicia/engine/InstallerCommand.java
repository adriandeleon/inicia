package dev.inicia.engine;

import dev.inicia.catalog.Installer;
import dev.inicia.catalog.InstallerType;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** The command line that runs an installer silently, and what its exit code means. */
public final class InstallerCommand {

    public enum Outcome { OK, OK_REBOOT, FAILED }

    private InstallerCommand() {
    }

    /**
     * @param msiLog where msiexec writes its verbose log (kept for a failed install), or null
     */
    public static List<String> build(Installer installer, Path file, Path msiLog) {
        List<String> cmd = new ArrayList<>();
        if (installer.type() == InstallerType.MSI) {
            // by full path: CreateProcess looks in inicia.exe's own folder (often Downloads) before
            // System32, so a bare msiexec.exe dropped there would run as administrator
            cmd.add(system32("msiexec.exe").toString());
            cmd.add("/i");
            cmd.add(file.toString());
            cmd.addAll(installer.type().silentArgs());
            if (msiLog != null) {
                cmd.add("/l*v");
                cmd.add(msiLog.toString());
            }
        } else if (installer.type() == InstallerType.MSIX) {
            // Add-AppxPackage, for the account this runs as: an msix installer always runs as the
            // signed-in user, through a scheduled task whose console window -WindowStyle hides (with
            // nobody signed in it runs from inicia instead, and there's no desktop to hide it from).
            // The script is plain text, not -EncodedCommand, which antivirus software takes for a sign of
            // malware; it has no double quotes, so it reaches PowerShell as one argument. The exit code is
            // the deployment's HRESULT, which Windows PowerShell only puts in the message
            // ("Deployment failed with HRESULT: 0x80073D02")
            String script = "$ProgressPreference = 'SilentlyContinue'; $ErrorActionPreference = 'Stop'; "
                    + "try { Add-AppxPackage -Path " + singleQuoted(file.toString()) + "; exit 0 } "
                    + "catch { $h = $_.Exception.HResult; "
                    + "if ($_.Exception.Message -match 'HRESULT: 0x([0-9A-Fa-f]{8})') { $h = [Convert]::ToInt32($Matches[1], 16) }; "
                    + "if ($h -eq 0) { $h = 1 }; exit $h }";
            cmd.add(system32("WindowsPowerShell", "v1.0", "powershell.exe").toString());
            cmd.addAll(List.of("-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-ExecutionPolicy", "Bypass",
                    "-Command", script));
            return cmd;
        } else {
            cmd.add(file.toString());
            cmd.addAll(installer.type().silentArgs());
        }
        cmd.addAll(installer.args());
        return cmd;
    }

    /**
     * Removes an MSIX package, for the account this runs as (the signed-in user's, through a
     * scheduled task), with the same exit codes as adding one.
     */
    public static List<String> removePackage(String packageFullName) {
        String script = "$ProgressPreference = 'SilentlyContinue'; $ErrorActionPreference = 'Stop'; "
                + "try { Remove-AppxPackage -Package " + singleQuoted(packageFullName) + "; exit 0 } "
                + "catch { $h = $_.Exception.HResult; "
                + "if ($_.Exception.Message -match 'HRESULT: 0x([0-9A-Fa-f]{8})') { $h = [Convert]::ToInt32($Matches[1], 16) }; "
                + "if ($h -eq 0) { $h = 1 }; exit $h }";
        List<String> cmd = new ArrayList<>();
        cmd.add(system32("WindowsPowerShell", "v1.0", "powershell.exe").toString());
        cmd.addAll(List.of("-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-ExecutionPolicy", "Bypass",
                "-Command", script));
        return cmd;
    }

    /**
     * A PowerShell single-quoted string. PowerShell takes the typographic quotes (\u2018 \u2019
     * \u201A \u201B) for single quotes too, so a path like C:\\Users\\O\u2019Brien needs them
     * doubled as well; a double quote would end the argument on the command line, and no Windows
     * path has one.
     */
    static String singleQuoted(String s) {
        return "'" + s.replaceAll("['\u2018\u2019\u201A\u201B]", "$0$0") + "'";
    }

    /** A program in Windows' System32 folder. */
    static Path system32(String... path) {
        return dev.inicia.windows.SystemFolders.system32(path);
    }

    public static Outcome outcome(int exitCode) {
        return switch (exitCode) {
            case 0 -> Outcome.OK;
            // ERROR_SUCCESS_REBOOT_REQUIRED, ERROR_SUCCESS_REBOOT_INITIATED
            case 3010, 1641 -> Outcome.OK_REBOOT;
            default -> Outcome.FAILED;
        };
    }

    /**
     * What Add-AppxPackage returns, run without administrator rights, for a package with a
     * packaged Windows service ("Administrator privileges required to install packaged service").
     */
    public static final int NEEDS_ADMINISTRATOR = 0x80073D28;

    /** A reason for the common Windows Installer failures, when there is one to give. */
    public static Optional<String> explain(int exitCode) {
        return Optional.ofNullable(switch (exitCode) {
            case 1602 -> "the install was cancelled";
            case 1603 -> "the installer hit a fatal error";
            case 1618 -> "another installation is already running; try again when it's done";
            case 1619 -> "the package couldn't be opened";
            case 1625 -> "a system policy forbids this install";
            case 1638 -> "another version is already installed; uninstall it first";
            case 5 -> "access denied; run inicia as administrator";
            // Add-AppxPackage's HRESULTs, for an msix package
            case 0x80073D02 -> "the app is open; close it and try again";
            case NEEDS_ADMINISTRATOR -> "the package has a Windows service, which only an administrator can install";
            case 0x80073D06 -> "a newer version is already installed";
            case 0x80073CFF -> "a system policy blocks apps from outside the Microsoft Store";
            case 0x80073CF3 -> "the package conflicts with what's installed, or needs a component that isn't";
            case 0x80073CF0 -> "the package couldn't be opened";
            default -> null;
        });
    }
}
