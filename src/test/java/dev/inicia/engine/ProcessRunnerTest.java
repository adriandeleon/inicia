package dev.inicia.engine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProcessRunnerTest {

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void aTimedOutInstallerIsStoppedWithWhatItStarted(@TempDir Path tmp) throws Exception {
        Path pid = tmp.resolve("child.pid");
        // a "bootstrapper" that starts the real installer and waits for it
        List<String> command = List.of("sh", "-c", "sleep 60 & echo $! > '" + pid + "'; wait");
        assertThatThrownBy(() -> ProcessRunner.system().run(command, Duration.ofSeconds(1)))
                .hasMessageContaining("was still running after");
        long child = Long.parseLong(Files.readString(pid).strip());
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (ProcessHandle.of(child).map(ProcessHandle::isAlive).orElse(false) && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertThat(ProcessHandle.of(child).map(ProcessHandle::isAlive).orElse(false)).isFalse();
    }
}
