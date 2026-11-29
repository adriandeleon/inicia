package dev.inicia.windows;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclFileAttributeView;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class WorkFolderTest {

    @Test
    void deleteNeverFollowsALinkOutOfTheFolder(@TempDir Path tmp) throws Exception {
        Path outside = Files.createDirectories(tmp.resolve("outside"));
        Path precious = Files.writeString(outside.resolve("precious.txt"), "keep me");
        Path work = Files.createDirectories(tmp.resolve("work/7zip"));
        Files.writeString(work.resolve("setup.exe"), "x");
        Assumptions.assumeTrue(trySymlink(work.resolve("link"), outside), "no symbolic links here");

        WorkFolder.delete(tmp.resolve("work"));

        assertThat(tmp.resolve("work")).doesNotExist();
        assertThat(precious).hasContent("keep me");
    }

    @Test
    void deleteOfSomethingGoneIsQuiet(@TempDir Path tmp) throws Exception {
        WorkFolder.delete(tmp.resolve("never-was"));
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void systemFoldersComeFromWindows() {
        assertThat(SystemFolders.system32("WindowsPowerShell", "v1.0", "powershell.exe")).isRegularFile();
        assertThat(SystemFolders.windows().resolve("Temp")).isDirectory();
    }

    /** An elevated run's folder: only Administrators and SYSTEM, and a junction in it is only unlinked. */
    @Test
    @EnabledOnOs(OS.WINDOWS)
    void workFolderIsForAdministratorsOnly(@TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(Elevation.isElevated(), "needs an elevated test run");
        Path work = WorkFolder.create();
        try {
            assertThat(work.getParent()).isEqualTo(SystemFolders.windows().resolve("Temp"));
            List<AclEntry> acl = Files.getFileAttributeView(work, AclFileAttributeView.class).getAcl();
            // the two grants, nothing inherited from Windows\Temp (which lets Users create in it)
            assertThat(acl).hasSize(2).extracting(e -> e.principal().getName())
                    .noneMatch(name -> name.matches("(?i).*\\b(Users|Authenticated Users|Everyone|CREATOR OWNER)"));

            Path outside = Files.createDirectories(tmp.resolve("outside"));
            Path precious = Files.writeString(outside.resolve("precious.txt"), "keep me");
            Process mklink = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J",
                    work.resolve("junction").toString(), outside.toString()).inheritIO().start();
            assertThat(mklink.waitFor()).isZero();

            WorkFolder.delete(work);

            assertThat(work).doesNotExist();
            assertThat(precious).hasContent("keep me");
        } finally {
            WorkFolder.delete(work);
        }
    }

    @Test
    void oldRunsFoldersArePrunedAndNothingElse(@TempDir Path tmp) throws Exception {
        java.time.Instant now = java.time.Instant.now();
        Path old = Files.createDirectories(tmp.resolve("inicia-old"));
        Files.writeString(old.resolve("setup.exe"), "x");
        Files.setLastModifiedTime(old, java.nio.file.attribute.FileTime.from(now.minus(java.time.Duration.ofDays(30))));
        Path recent = Files.createDirectories(tmp.resolve("inicia-recent"));
        Path other = Files.createDirectories(tmp.resolve("someone-else"));
        Files.setLastModifiedTime(other, java.nio.file.attribute.FileTime.from(now.minus(java.time.Duration.ofDays(30))));

        WorkFolder.prune(tmp, now.minus(WorkFolder.KEPT));

        assertThat(old).doesNotExist();
        assertThat(recent).exists();
        assertThat(other).exists();
    }

    private static boolean trySymlink(Path link, Path target) {
        try {
            Files.createSymbolicLink(link, target);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
