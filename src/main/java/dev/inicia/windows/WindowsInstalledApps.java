package dev.inicia.windows;

import dev.inicia.engine.InstalledApp;
import dev.inicia.engine.InstalledApps;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * What Settings > Apps lists for the person at the PC: the Uninstall keys of 64-bit and 32-bit
 * programs for the machine, and the signed-in user's, then the signed-in user's MSIX packages (by
 * package name: Claude, OpenAI.Codex). Entries marked SystemComponent are hidden there and skipped
 * here too. The signed-in user is the owner of the session's Explorer, as for {@link UserTask}:
 * over UAC's "over the shoulder" prompt inicia runs as an administrator who isn't them, and what
 * it installs as them (MSIX packages, rustup, Spotify) is in their part of the registry. With
 * nobody signed in (a service, CI), it's the account inicia runs as.
 */
public final class WindowsInstalledApps implements InstalledApps {

    private static final String SCRIPT = "$ErrorActionPreference = 'SilentlyContinue'\n" + UserTask.SIGNED_IN_SHELL + """
            $me = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
            $sid = $me
            if ($shell) {
              $owner = (Invoke-CimMethod -InputObject $shell -MethodName GetOwnerSid).Sid
              if ($owner) { $sid = $owner }
            }
            # the user's hive is loaded while they're signed in; HKCU is the administrator's
            $user = if ($sid -eq $me) { 'HKCU:\\Software' } else { "Registry::HKEY_USERS\\$sid\\Software" }
            $keys = 'HKLM:\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\*',
                    'HKLM:\\SOFTWARE\\WOW6432Node\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\*',
                    "$user\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\*"
            Get-ItemProperty -Path $keys |
              Where-Object { $_.DisplayName -and $_.SystemComponent -ne 1 } |
              ForEach-Object {
                # some installers (Yaak's) write it in quotes
                $dir = ([string]$_.InstallLocation).Trim().Trim('"')
                if (-not $dir -and $_.DisplayIcon) {
                  # "C:\\Program Files\\VideoLAN\\VLC\\vlc.exe,0": the folder of the exe its icon comes from
                  $icon = ([string]$_.DisplayIcon).Split(',')[0].Trim().Trim('"')
                  if ($icon -match '\\.exe$') { $dir = Split-Path -Parent $icon }
                }
                $source = if ($_.PSPath -like '*HKEY_LOCAL_MACHINE*') { 'machine' } else { 'user' }
                $code = if ($_.WindowsInstaller -eq 1 -and $_.PSChildName -match '^\\{[0-9A-Fa-f-]{36}\\}$') { $_.PSChildName } else { '' }
                # a tab inside a value would shift the fields after it
                (@([string]$_.DisplayName, [string]$_.DisplayVersion, $dir, $source,
                   [string]$_.QuietUninstallString, [string]$_.UninstallString, $code, '') |
                  ForEach-Object { $_ -replace "`t", ' ' }) -join "`t"
              }
            # another user's packages need administrator rights, which inicia has when they differ
            $packages = if ($sid -eq $me) { Get-AppxPackage } else { Get-AppxPackage -User $sid }
            $packages | Where-Object { -not $_.IsFramework } |
              ForEach-Object { @([string]$_.Name, [string]$_.Version, [string]$_.InstallLocation, 'package',
                                 '', '', '', [string]$_.PackageFullName) -join "`t" }
            # an Uninstall entry that can't be read is skipped (SilentlyContinue), but it still
            # leaves $? false, and PowerShell would exit with 1: the list above is complete anyway
            exit 0
            """;

    @Override
    public List<InstalledApp> list() throws IOException, InterruptedException {
        return parse(PowerShell.run(SCRIPT, Map.of()));
    }

    /**
     * One "name TAB version TAB folder TAB source TAB quiet-uninstall TAB uninstall TAB product-code
     * TAB package" per line; the fields after the name may be missing.
     */
    static List<InstalledApp> parse(String output) {
        List<InstalledApp> apps = new ArrayList<>();
        for (String line : output.split("\\R")) {
            if (line.isBlank()) {
                continue;
            }
            String[] parts = line.split("\t", -1);
            String name = field(parts, 0);
            if (name.isEmpty()) {
                continue;
            }
            InstalledApp.Source source = switch (field(parts, 3)) {
                case "user" -> InstalledApp.Source.USER;
                case "package" -> InstalledApp.Source.PACKAGE;
                default -> InstalledApp.Source.MACHINE;
            };
            apps.add(new InstalledApp(name, field(parts, 1), field(parts, 2), source,
                    field(parts, 4), field(parts, 5), field(parts, 6), field(parts, 7)));
        }
        return apps;
    }

    private static String field(String[] parts, int i) {
        return i < parts.length ? parts[i].strip() : "";
    }
}
