package dev.inicia.engine;

import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLHandshakeException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DownloaderTest {

    private final List<Long> slept = new ArrayList<>();

    @Test
    void aBrokenMirrorIsTriedAgain() throws Exception {
        AtomicInteger tries = new AtomicInteger();
        String result = Downloader.withRetries(() -> {
            if (tries.incrementAndGet() < 3) {
                throw new SSLHandshakeException("PKIX path building failed");
            }
            return "downloaded";
        }, slept::add);
        assertThat(result).isEqualTo("downloaded");
        assertThat(tries).hasValue(3);
        assertThat(slept).containsExactly(2000L, 4000L);
    }

    @Test
    void givesUpAfterThreeTriesWithTheLastReason() {
        AtomicInteger tries = new AtomicInteger();
        assertThatThrownBy(() -> Downloader.withRetries(() -> {
            tries.incrementAndGet();
            throw new IOException("HTTP 503 from mirror.example");
        }, slept::add))
                .isInstanceOf(IOException.class)
                .hasMessage("HTTP 503 from mirror.example (tried 3 times)");
        assertThat(tries).hasValue(3);
    }

    @Test
    void aRefusalIsNeverTriedAgain() {
        AtomicInteger tries = new AtomicInteger();
        assertThatThrownBy(() -> Downloader.withRetries(() -> {
            tries.incrementAndGet();
            throw new Downloader.Refused("the download was redirected off https, to http://mirror.example/x.exe");
        }, slept::add))
                .hasMessage("the download was redirected off https, to http://mirror.example/x.exe");
        assertThat(tries).hasValue(1);
        assertThat(slept).isEmpty();
    }

    @Test
    void errorsWithoutAMessageAreDescribed() {
        assertThat(Downloader.describe(new java.net.ConnectException())).isEqualTo("connect exception");
        assertThat(Downloader.describe(new IOException(new java.nio.channels.ClosedChannelException())))
                .isEqualTo("java.nio.channels.ClosedChannelException: closed channel exception");
        assertThat(Downloader.describe(new IOException("HTTP 503 from mirror.example"))).isEqualTo("HTTP 503 from mirror.example");
    }

    @Test
    void aDownloadThatStopsArrivingIsGivenUp() throws Exception {
        // two bytes, then nothing: a read that blocks until it's interrupted, as HttpClient's does
        java.io.InputStream stalls = new java.io.InputStream() {
            private int sent;

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0];
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (sent < 2) {
                    sent += 2;
                    return 2;
                }
                try {
                    Thread.sleep(60_000);
                } catch (InterruptedException e) {
                    throw new java.io.InterruptedIOException("interrupted");
                }
                return -1;
            }
        };
        long start = System.nanoTime();
        assertThatThrownBy(() -> Downloader.copy(stalls, java.io.OutputStream.nullOutputStream(),
                java.security.MessageDigest.getInstance("SHA-256"), java.time.Duration.ofMillis(300),
                java.net.URI.create("https://mirror.example/x.exe"), bytes -> { }))
                .isInstanceOf(IOException.class)
                .hasMessage("nothing arrived from mirror.example for 0 seconds");
        assertThat(java.time.Duration.ofNanos(System.nanoTime() - start)).isLessThan(java.time.Duration.ofSeconds(5));
        // the interrupt was only for the stalled read: the thread can carry on (and try again)
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }

    @Test
    void aSteadyDownloadIsLeftAlone() throws Exception {
        byte[] data = new byte[200_000];
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        long n = Downloader.copy(new java.io.ByteArrayInputStream(data), out, java.security.MessageDigest.getInstance("SHA-256"),
                java.time.Duration.ofMillis(300), java.net.URI.create("https://e.com/x"), bytes -> { });
        assertThat(n).isEqualTo(data.length);
        assertThat(out.size()).isEqualTo(data.length);
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }

    @Test
    void whichAnswersAreTriedAgain() {
        // a slow or busy server: tried again
        for (int status : new int[]{408, 429, 500, 503}) {
            assertThatThrownBy(() -> Downloader.checkStatus(status, "example.com"))
                    .isInstanceOf(IOException.class).isNotInstanceOf(Downloader.Refused.class)
                    .hasMessage("HTTP " + status + " from example.com");
        }
        // gone, forbidden, or the proxy wants a password: not
        for (int status : new int[]{403, 404, 410}) {
            assertThatThrownBy(() -> Downloader.checkStatus(status, "example.com")).isInstanceOf(Downloader.Refused.class);
        }
        assertThatThrownBy(() -> Downloader.checkStatus(407, "example.com")).hasMessage(Downloader.PROXY_LOGIN);
    }
}
