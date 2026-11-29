package dev.inicia.cli;

import dev.inicia.windows.DllSearch;
import dev.inicia.windows.InstanceLock;
import dev.inicia.windows.SystemFolders;
import picocli.CommandLine.Command;

import java.nio.file.Files;
import java.util.concurrent.Callable;

/**
 * What the native exe can do on this PC, for CI's smoke test: the Windows calls inicia makes
 * through the Foreign Function API fail quietly when the native image lacks their metadata, and
 * this is where that shows.
 */
@Command(name = "diagnose", hidden = true, description = "Checks the Windows calls inicia makes, for CI.")
final class DiagnoseCommand implements Callable<Integer> {

    @Override
    public Integer call() throws Exception {
        if (!Platform.isWindows()) {
            System.out.println("not Windows: nothing to check");
            return 0;
        }
        boolean ok = true;
        ok &= check("dll search limited to System32", DllSearch.isLimited());
        ok &= check("System32 found", Files.isDirectory(SystemFolders.system32()));
        ok &= check("Windows PowerShell found",
                Files.isRegularFile(SystemFolders.system32("WindowsPowerShell", "v1.0", "powershell.exe")));
        try (InstanceLock lock = InstanceLock.acquire(() -> { }, () -> true)) {
            // null: another inicia holds it, which still shows the mutex works
            ok &= check("install lock", lock == null || lock.holdsMutex());
        } catch (RuntimeException e) {
            ok &= check("install lock (" + e + ")", false);
        }
        return ok ? 0 : 1;
    }

    private static boolean check(String what, boolean ok) {
        System.out.println((ok ? "ok      " : "FAILED  ") + what);
        return ok;
    }
}
