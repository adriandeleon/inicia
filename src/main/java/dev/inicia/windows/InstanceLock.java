package dev.inicia.windows;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/**
 * One installing inicia at a time, across every session on the PC: Windows Installer runs one
 * install at a time, so a second inicia's MSIs would fail with "another installation is already
 * running" (1618), and two copies could run the same installer at once. It's a mutex in the
 * Global namespace, where only administrators can create one (SeCreateGlobalPrivilege), so a
 * program the user runs can't take the name first to keep inicia from installing.
 *
 * <p>A Windows mutex belongs to the thread that took it: {@link #close} must be called on the
 * thread that called {@link #acquire}.
 */
public final class InstanceLock implements AutoCloseable {

    static final String NAME = "Global\\inicia-installing";
    private static final int WAIT_OBJECT_0 = 0;
    private static final int WAIT_ABANDONED = 0x80;
    private static final long POLL_MILLIS = 1000;

    private final MemorySegment handle;

    private InstanceLock(MemorySegment handle) {
        this.handle = handle;
    }

    /** What the caller is told while another inicia is installing. */
    public interface Waiting {
        void waiting();
    }

    /**
     * Takes the lock, waiting for as long as another inicia holds it.
     *
     * @param waiting  told once, when there is something to wait for
     * @param giveUp   checked every second: true stops the wait (the person cancelled)
     * @return the lock to close when the installs are done; one that holds nothing off Windows or
     *         where the mutex can't be made; null when {@code giveUp} said to stop
     */
    public static InstanceLock acquire(Waiting waiting, BooleanSupplier giveUp) throws InterruptedException {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
            return new InstanceLock(MemorySegment.NULL);
        }
        MemorySegment handle;
        MethodHandle wait;
        try {
            handle = (MemorySegment) Calls.CREATE.invokeExact(MemorySegment.NULL, 0, Calls.name());
            wait = Calls.WAIT;
        } catch (Throwable e) {
            return new InstanceLock(MemorySegment.NULL);
        }
        if (handle.address() == 0) {
            return new InstanceLock(MemorySegment.NULL);
        }
        boolean told = false;
        while (true) {
            int result;
            try {
                result = (int) wait.invokeExact(handle, (int) 0);
            } catch (Throwable e) {
                return new InstanceLock(handle);
            }
            // abandoned: an inicia that held it ended without letting go; it's ours now
            if (result == WAIT_OBJECT_0 || result == WAIT_ABANDONED) {
                return new InstanceLock(handle);
            }
            if (giveUp.getAsBoolean()) {
                close(handle);
                return null;
            }
            if (!told) {
                told = true;
                waiting.waiting();
            }
            Thread.sleep(POLL_MILLIS);
        }
    }

    /** Whether this holds the real mutex, rather than nothing (off Windows, or where it couldn't be made). */
    public boolean holdsMutex() {
        return handle.address() != 0;
    }

    @Override
    public void close() {
        if (handle.address() == 0) {
            return;
        }
        try {
            int ignored = (int) Calls.RELEASE.invokeExact(handle);
        } catch (Throwable e) {
            // the handle's closing lets it go anyway
        }
        close(handle);
    }

    private static void close(MemorySegment handle) {
        try {
            int ignored = (int) Calls.CLOSE.invokeExact(handle);
        } catch (Throwable e) {
            // the process's end closes it
        }
    }

    /** kernel32's mutex functions, looked up once, on Windows only. */
    private static final class Calls {
        private static final Arena ARENA = Arena.global();
        private static final SymbolLookup KERNEL32 = SymbolLookup.libraryLookup("kernel32", ARENA);
        private static final Linker LINKER = Linker.nativeLinker();
        static final MethodHandle CREATE = handle("CreateMutexW",
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        static final MethodHandle WAIT = handle("WaitForSingleObject",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
        static final MethodHandle RELEASE = handle("ReleaseMutex",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        static final MethodHandle CLOSE = handle("CloseHandle",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));

        private static MethodHandle handle(String name, FunctionDescriptor descriptor) {
            return LINKER.downcallHandle(KERNEL32.find(name).orElseThrow(), descriptor);
        }

        /** The mutex's name as the UTF-16 string, ending in a zero, that CreateMutexW takes. */
        static MemorySegment name() {
            char[] chars = (NAME + "\0").toCharArray();
            MemorySegment s = ARENA.allocate(ValueLayout.JAVA_CHAR, chars.length);
            MemorySegment.copy(chars, 0, s, ValueLayout.JAVA_CHAR, 0, chars.length);
            return s;
        }
    }
}
