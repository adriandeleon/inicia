package dev.inicia.windows;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Windows' own folders, as Windows reports them (GetSystemDirectoryW, GetSystemWindowsDirectoryW),
 * never from the SystemRoot or windir variables: an elevated inicia's environment includes the
 * user's (HKCU\Environment), which any program the user runs can change, and a SystemRoot pointing
 * elsewhere would have inicia run that folder's powershell.exe or msiexec.exe as administrator.
 */
public final class SystemFolders {

    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    private static final String DEFAULT = "C:\\Windows";

    private static volatile Path windows;
    private static volatile Path system32;

    private SystemFolders() {
    }

    /** Windows' folder (C:\Windows). */
    public static Path windows() {
        Path w = windows;
        if (w == null) {
            w = windows = Path.of(ask("GetSystemWindowsDirectoryW").orElse(DEFAULT));
        }
        return w;
    }

    /** System32, or a file in it ({@code system32("WindowsPowerShell", "v1.0", "powershell.exe")}). */
    public static Path system32(String... path) {
        Path s = system32;
        if (s == null) {
            s = system32 = Path.of(ask("GetSystemDirectoryW").orElse(DEFAULT + "\\System32"));
        }
        for (String part : path) {
            s = s.resolve(part);
        }
        return s;
    }

    /**
     * What a kernel32 function of the GetSystemDirectoryW kind answers. Off Windows (the tests on
     * Linux) it's the SystemRoot variable's folder, so paths still look like Windows'.
     */
    private static java.util.Optional<String> ask(String function) {
        if (!WINDOWS) {
            String root = System.getenv().getOrDefault("SystemRoot", DEFAULT);
            return java.util.Optional.of(function.equals("GetSystemDirectoryW") ? root + "\\System32" : root);
        }
        try (Arena arena = Arena.ofConfined()) {
            SymbolLookup kernel32 = SymbolLookup.libraryLookup("kernel32", arena);
            MethodHandle call = Linker.nativeLinker().downcallHandle(kernel32.find(function).orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
            int capacity = 520;
            MemorySegment buffer = arena.allocate(ValueLayout.JAVA_CHAR, capacity);
            int length = (int) call.invokeExact(buffer, capacity);
            if (length <= 0 || length >= capacity) {
                return java.util.Optional.empty();
            }
            char[] chars = new char[length];
            MemorySegment.copy(buffer, ValueLayout.JAVA_CHAR, 0, chars, 0, length);
            return java.util.Optional.of(new String(chars));
        } catch (Throwable e) {
            return java.util.Optional.empty();
        }
    }
}
