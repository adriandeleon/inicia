package dev.inicia.windows;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.concurrent.TimeUnit;

/**
 * Where an elevated inicia keeps a run's downloads: a new folder in Windows' own Temp folder that
 * only Administrators and SYSTEM can change. In the user's temporary folder, a program the user
 * runs could swap an installer between its check and its run, plant a DLL beside it for it to
 * load, or turn a folder into a junction for the clean-up to delete through.
 */
public final class WorkFolder {

    private WorkFolder() {
    }

    /**
     * Makes the folder. Its name is random, and Users can create in Windows\Temp but not list it,
     * so nobody can find it in the moment before its inherited permissions are replaced; it must be
     * empty afterwards all the same.
     */
    public static Path create() throws IOException, InterruptedException {
        Path temp = SystemFolders.windows().resolve("Temp");
        prune(temp, java.time.Instant.now().minus(KEPT));
        Path dir = Files.createTempDirectory(temp, "inicia-");
        // *SID: the groups' names are translated on other languages' Windows
        Process p = new ProcessBuilder(SystemFolders.system32("icacls.exe").toString(), dir.toString(),
                "/inheritance:r", "/grant:r", "*S-1-5-32-544:(OI)(CI)F", "*S-1-5-18:(OI)(CI)F", "/q")
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        if (!p.waitFor(1, TimeUnit.MINUTES)) {
            p.destroyForcibly();
            throw new IOException("icacls didn't finish setting up " + dir);
        }
        if (p.exitValue() != 0) {
            delete(dir);
            throw new IOException("icacls couldn't limit " + dir + " to administrators (exit code " + p.exitValue() + ")");
        }
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(dir)) {
            if (entries.iterator().hasNext()) {
                throw new IOException(dir + " had something in it before inicia used it; nothing was installed");
            }
        }
        return dir;
    }

    /** How long a failed run's folder (its downloads and logs) is kept for someone to look at. */
    static final java.time.Duration KEPT = java.time.Duration.ofDays(14);

    /**
     * Deletes the folders failed runs left in {@code parent} (inicia-…) that haven't changed since
     * {@code before}: each keeps its downloads, which add up over months of failed runs. Anything
     * that can't be deleted is left for next time.
     */
    static void prune(Path parent, java.time.Instant before) {
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(parent, "inicia-*")) {
            for (Path entry : entries) {
                try {
                    BasicFileAttributes attrs = Files.readAttributes(entry, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    if (attrs.isDirectory() && attrs.lastModifiedTime().toInstant().isBefore(before)) {
                        delete(entry);
                    }
                } catch (IOException e) {
                    // in use, or not ours to delete
                }
            }
        } catch (IOException e) {
            // no Temp to look in: nothing to prune
        }
    }

    /**
     * Deletes a folder and what's in it, never following a link out of it: a junction (which Java
     * sees as a folder) or a symbolic link is deleted itself, not what it points to.
     */
    public static void delete(Path path) throws IOException {
        BasicFileAttributes attrs;
        try {
            attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (java.nio.file.NoSuchFileException e) {
            return;
        }
        // a junction is a directory and "other" (a reparse point) at once
        if (attrs.isDirectory() && !attrs.isOther() && !attrs.isSymbolicLink()) {
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(path)) {
                for (Path entry : entries) {
                    delete(entry);
                }
            }
        }
        Files.deleteIfExists(path);
    }
}
