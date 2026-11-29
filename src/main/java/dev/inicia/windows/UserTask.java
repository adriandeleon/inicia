package dev.inicia.windows;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;

/**
 * Runs a program as the signed-in Windows user, without administrator rights, from an elevated
 * inicia: some installers refuse to run elevated (Spotify's exits with 23), and per-user ones
 * (MSIX packages, rustup) would otherwise install for whoever typed the administrator password. A
 * one-off scheduled task in the user's session runs it, inicia waits for it and reads its exit
 * code, and the task is removed. The user is the owner of the session's Explorer, so with an
 * administrator who isn't the signed-in user (UAC's "over the shoulder" prompt) the app still
 * installs for the person at the PC.
 */
public final class UserTask {

    private UserTask() {
    }

    /**
     * Finds $shell, the Explorer of the session this runs in, or leaves it empty when nobody is
     * signed in to it (a service, CI). Its owner is the person at the PC.
     */
    static final String SIGNED_IN_SHELL = """
            $session = (Get-Process -Id $PID).SessionId
            $shell = Get-CimInstance Win32_Process -Filter "Name='explorer.exe'" |
              Where-Object { $_.SessionId -eq $session } | Select-Object -First 1
            """;

    /**
     * Over the shoulder, the installer was downloaded to the administrator's temporary folder,
     * which the user can't open. They're given read access to the file itself (Windows lets
     * everyone pass through folders they can't list), never write access to the folder: inicia
     * runs other installers from it as administrator.
     */
    private static final String SCRIPT = "$ErrorActionPreference = 'Stop'\n" + SIGNED_IN_SHELL + """
            if (-not $shell) { 'no-user'; exit 0 }
            $owner = Invoke-CimMethod -InputObject $shell -MethodName GetOwner
            $user = "$($owner.Domain)\\$($owner.User)"
            $sid = (Invoke-CimMethod -InputObject $shell -MethodName GetOwnerSid).Sid
            if ($env:INICIA_READ) {
              & (Join-Path ([Environment]::SystemDirectory) 'icacls.exe') $env:INICIA_READ /grant "*$($sid):(RX)" | Out-Null
              if ($LASTEXITCODE -ne 0) { "icacls couldn't let $user read the installer ($LASTEXITCODE)"; exit 0 }
            }
            $name = 'inicia-install-' + [guid]::NewGuid().ToString('N')
            $action = if ($env:INICIA_ARGS) { New-ScheduledTaskAction -Execute $env:INICIA_FILE -Argument $env:INICIA_ARGS }
                      else { New-ScheduledTaskAction -Execute $env:INICIA_FILE }
            $principal = New-ScheduledTaskPrincipal -UserId $user -LogonType Interactive -RunLevel Limited
            $settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit (New-TimeSpan -Minutes $env:INICIA_MINUTES)
            Register-ScheduledTask -TaskName $name -Action $action -Principal $principal -Settings $settings | Out-Null
            try {
              Start-ScheduledTask -TaskName $name
              $deadline = (Get-Date).AddMinutes([int]$env:INICIA_MINUTES)
              do {
                Start-Sleep -Milliseconds 700
                $state = (Get-ScheduledTask -TaskName $name).State
                $result = (Get-ScheduledTaskInfo -TaskName $name).LastTaskResult
                # 267011 (SCHED_S_TASK_HAS_NOT_RUN): it hasn't started yet
              } while (($state -eq 'Running' -or $state -eq 'Queued' -or $result -eq 267011) -and (Get-Date) -lt $deadline)
              if ($state -eq 'Running') { 'timed-out' } else { "exit $result" }
            } finally {
              Unregister-ScheduledTask -TaskName $name -Confirm:$false
            }
            """;

    /**
     * The longest command line a task's action is given: the arguments are a single string, and
     * an msix install's PowerShell script is several hundred characters. Windows' own limit for a
     * command line is 32,767; this leaves room for anything a catalog adds.
     */
    static final int MAX_ARGUMENTS = 8192;

    /**
     * Runs the command as the signed-in user and waits for it.
     *
     * @param file the installer the command opens: the user is given read access to it; null when
     *             it's theirs already
     * @return its exit code; empty when nobody is signed in to this session (a service, CI), so the
     *         caller runs it the usual way
     */
    public static OptionalInt run(List<String> command, Path file, Duration timeout)
            throws IOException, InterruptedException {
        String args = arguments(command);
        String out = PowerShell.run(SCRIPT, Map.of(
                "INICIA_FILE", Path.of(command.getFirst()).toString(),
                "INICIA_ARGS", args,
                "INICIA_READ", file == null ? "" : file.toString(),
                "INICIA_MINUTES", Long.toString(Math.max(1, timeout.toMinutes()))),
                // the script waits for the installer itself, up to its timeout: a little longer here
                timeout.plusMinutes(2)).strip();
        if (out.equals("no-user")) {
            return OptionalInt.empty();
        }
        if (out.equals("timed-out")) {
            throw new IOException("the installer was still running after " + timeout.toMinutes() + " minutes");
        }
        if (!out.startsWith("exit ")) {
            throw new IOException("couldn't run the installer as the signed-in user: " + out);
        }
        return OptionalInt.of((int) Long.parseLong(out.substring(5).strip()));
    }

    /** The command's arguments as the one string a task's action takes. */
    static String arguments(List<String> command) throws IOException {
        String args = Elevation.commandLine(command.subList(1, command.size()));
        if (args.length() > MAX_ARGUMENTS) {
            throw new IOException("the installer's command line is too long to run as the signed-in user ("
                    + args.length() + " characters)");
        }
        return args;
    }
}
