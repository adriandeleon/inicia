package dev.inicia.windows;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.Locale;

/**
 * Keeps Windows from loading DLLs out of inicia's own folder. inicia.exe is usually run from
 * Downloads, where a web page can leave a file without asking, and it runs as administrator: a
 * winhttp.dll (say) dropped there would otherwise be loaded into it the first time it's needed.
 * The DLLs the exe imports are covered by the linker's /DEPENDENTLOADFLAG (the pom); this covers
 * those loaded later, by name, which is how the JDK's own code loads most of what it uses.
 */
public final class DllSearch {

    /** LOAD_LIBRARY_SEARCH_SYSTEM32: System32, and nothing else. */
    static final int SYSTEM32_ONLY = 0x00000800;

    private static volatile boolean limited;

    private DllSearch() {
    }

    /**
     * Limits the search to System32, for the rest of the process. Called first thing, before
     * anything loads a DLL. Off Windows, or if Windows refuses, it changes nothing.
     */
    public static void limitToSystem32() {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
            return;
        }
        try (Arena arena = Arena.ofConfined()) {
            // kernel32 is a KnownDLL: Windows maps it from System32 whatever the search order
            SymbolLookup kernel32 = SymbolLookup.libraryLookup("kernel32", arena);
            MethodHandle set = Linker.nativeLinker().downcallHandle(kernel32.find("SetDefaultDllDirectories").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
            limited = (int) set.invokeExact(SYSTEM32_ONLY) != 0;
        } catch (Throwable e) {
            limited = false;
        }
    }

    /** Whether {@link #limitToSystem32} took effect, for {@code inicia diagnose} and CI to check. */
    public static boolean isLimited() {
        return limited;
    }
}
