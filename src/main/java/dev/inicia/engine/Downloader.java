package dev.inicia.engine;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;

/**
 * Downloads over https only. Redirects are followed (mirrors, GitHub's release storage), but
 * HttpClient's NORMAL policy never follows one from https to http, and the final address is
 * checked again. The SHA-256 is computed while the file streams to disk.
 */
public class Downloader {

    public record Download(Path file, String sha256, long size, URI from) {
    }

    /** Bytes so far, and the total when the server said (else -1). */
    public interface Listener {
        void progress(long bytes, long total);
    }

    private final HttpClient client;
    private final String userAgent;

    public Downloader(String userAgent) {
        this(userAgent, Duration.ofSeconds(20));
    }

    /**
     * The proxy, if any, is the default ProxySelector's (set up by the command line), and its
     * password the default Authenticator's.
     */
    public Downloader(String userAgent, Duration connectTimeout) {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(connectTimeout);
        java.net.Authenticator auth = java.net.Authenticator.getDefault();
        if (auth != null) {
            builder.authenticator(auth);
        }
        this.client = builder.build();
        this.userAgent = userAgent;
    }

    /**
     * A small file, read whole, tried once: for the catalog, which mustn't keep a window waiting.
     *
     * @param limit the most bytes it may have
     */
    public byte[] read(URI url, Duration timeout, int limit) throws IOException, InterruptedException {
        if (!"https".equalsIgnoreCase(url.getScheme())) {
            throw new Refused("refusing to download over " + url.getScheme() + ": " + url);
        }
        HttpRequest request = HttpRequest.newBuilder(url)
                .header("User-Agent", userAgent)
                .timeout(timeout)
                .GET()
                .build();
        HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream body = response.body()) {
            if (response.statusCode() == 407) {
                throw new Refused(PROXY_LOGIN);
            }
            if (response.statusCode() != 200) {
                throw new IOException("HTTP " + response.statusCode() + " from " + response.uri().getHost());
            }
            if (!"https".equalsIgnoreCase(response.uri().getScheme())) {
                throw new Refused("redirected off https, to " + response.uri());
            }
            byte[] bytes;
            Stall stall = new Stall(timeout);
            try (stall) {
                bytes = body.readNBytes(limit + 1);
            } catch (IOException e) {
                throw stall.explain(e, response.uri());
            }
            if (bytes.length > limit) {
                throw new IOException(url + " is larger than " + limit + " bytes");
            }
            return bytes;
        }
    }

    public Download fetch(URI url, Path target) throws IOException, InterruptedException {
        return fetch(url, target, (bytes, total) -> { });
    }

    /** A download that trying again won't fix: plain http, a redirect off https, most 4xx answers. */
    static final class Refused extends IOException {
        Refused(String message) {
            super(message);
        }
    }

    interface Attempt<T> {
        T run() throws IOException, InterruptedException;
    }

    static final int ATTEMPTS = 3;

    static final String PROXY_LOGIN = "the proxy server wants a user name and password: "
            + "give them with --proxy http://user:password@host:port, or in INICIA_PROXY";

    /**
     * What went wrong, in words: some network errors (a refused connection, say) come with no
     * message of their own, so their kind and cause say it instead.
     */
    public static String describe(Throwable e) {
        StringBuilder sb = new StringBuilder();
        for (Throwable t = e; t != null && sb.length() < 300; t = t.getCause()) {
            String what = t.getMessage() != null && !t.getMessage().isBlank() ? t.getMessage()
                    : t.getClass().getSimpleName().replaceAll("(?<=[a-z])(?=[A-Z])", " ").toLowerCase(java.util.Locale.ROOT);
            if (sb.indexOf(what) < 0) {
                sb.append(sb.isEmpty() ? "" : ": ").append(what);
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return sb.toString();
    }

    /**
     * Runs {@code attempt} until it works, {@link #ATTEMPTS} times at most, waiting a little longer
     * each time. Mirror networks (LibreOffice's, SourceForge's) send each try to a mirror of their
     * choosing, and the odd one is down or has a broken certificate; a {@link Refused} download
     * isn't tried again.
     */
    static <T> T withRetries(Attempt<T> attempt, java.util.function.LongConsumer sleep)
            throws IOException, InterruptedException {
        for (int i = 1; ; i++) {
            try {
                return attempt.run();
            } catch (Refused e) {
                throw e;
            } catch (IOException e) {
                if (i == ATTEMPTS) {
                    throw new IOException(describe(e) + " (tried " + ATTEMPTS + " times)", e);
                }
                sleep.accept(2000L * i);
            }
        }
    }

    public Download fetch(URI url, Path target, Listener listener) throws IOException, InterruptedException {
        return withRetries(() -> fetchOnce(url, target, listener), ms -> {
            try {
                Thread.sleep(ms);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private Download fetchOnce(URI url, Path target, Listener listener) throws IOException, InterruptedException {
        if (!"https".equalsIgnoreCase(url.getScheme())) {
            throw new Refused("refusing to download over " + url.getScheme() + ": " + url);
        }
        HttpRequest request = HttpRequest.newBuilder(url)
                .header("User-Agent", userAgent)
                .timeout(Duration.ofSeconds(60))
                .GET()
                .build();
        HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        URI from = response.uri();
        try (InputStream body = response.body()) {
            checkStatus(response.statusCode(), from.getHost());
            if (!"https".equalsIgnoreCase(from.getScheme())) {
                throw new Refused("the download was redirected off https, to " + from);
            }
            long total = response.headers().firstValueAsLong("Content-Length").orElse(-1);
            MessageDigest sha = sha256();
            Path part = target.resolveSibling(target.getFileName() + ".part");
            long size;
            try (OutputStream out = Files.newOutputStream(part)) {
                size = copy(body, out, sha, STALL, from, bytes -> listener.progress(bytes, total));
            }
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
            return new Download(target, HexFormat.of().formatHex(sha.digest()), size, from);
        }
    }

    /**
     * Throws unless the answer is 200: a {@link Refused} for what trying again won't fix, else a
     * plain IOException, which is tried again. 408 (the server gave up waiting) and 429 (too many
     * requests) pass with time; the rest of 4xx won't.
     */
    static void checkStatus(int status, String host) throws IOException {
        if (status == 407) {
            throw new Refused(PROXY_LOGIN);
        }
        if (status >= 400 && status < 500 && status != 408 && status != 429) {
            throw new Refused("HTTP " + status + " from " + host);
        }
        if (status != 200) {
            throw new IOException("HTTP " + status + " from " + host);
        }
    }

    /** How long a download may go without a byte before it's given up (and tried again). */
    static final Duration STALL = Duration.ofSeconds(60);

    /**
     * Copies a download to {@code out}, hashing it on the way, and gives up when nothing has arrived
     * for {@code stallLimit}: HttpClient's timeout only covers the response's headers, so a mirror
     * that stops halfway through a file would otherwise hold the whole run for good.
     *
     * @return the bytes copied
     */
    static long copy(InputStream body, OutputStream out, MessageDigest sha, Duration stallLimit, URI from,
                     java.util.function.LongConsumer progress) throws IOException {
        long size = 0;
        Stall stall = new Stall(stallLimit);
        try (stall) {
            byte[] buf = new byte[1 << 16];
            for (int n; (n = body.read(buf)) > 0; ) {
                stall.progress();
                sha.update(buf, 0, n);
                out.write(buf, 0, n);
                size += n;
                progress.accept(size);
            }
        } catch (IOException e) {
            throw stall.explain(e, from);
        }
        return size;
    }

    /**
     * Interrupts the thread reading a download when no bytes have arrived for a while. HttpClient's
     * response stream gives up its read when interrupted; the interrupt is cleared again on close,
     * so the retry that follows isn't cut short by it.
     */
    static final class Stall implements AutoCloseable {

        private static final java.util.concurrent.ScheduledExecutorService TIMER =
                java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "inicia-stall");
                    t.setDaemon(true);
                    return t;
                });

        private final Thread reader = Thread.currentThread();
        private final Duration limit;
        private final java.util.concurrent.ScheduledFuture<?> check;
        private volatile long last = System.nanoTime();
        private boolean stalled;
        private boolean closed;

        Stall(Duration limit) {
            this.limit = limit;
            long every = Math.max(20, Math.min(1000, limit.toMillis() / 4));
            this.check = TIMER.scheduleAtFixedRate(this::check, every, every, java.util.concurrent.TimeUnit.MILLISECONDS);
        }

        void progress() {
            last = System.nanoTime();
        }

        /** Once stalled, it interrupts again on every check, in case a stream swallowed the last one. */
        private synchronized void check() {
            if (!closed && System.nanoTime() - last > limit.toNanos()) {
                stalled = true;
                reader.interrupt();
            }
        }

        synchronized boolean stalled() {
            return stalled;
        }

        /** What went wrong: the stall when there was one, whatever the interrupted read threw. */
        IOException explain(IOException e, URI from) {
            return stalled() ? new IOException("nothing arrived from " + from.getHost() + " for "
                    + limit.toSeconds() + " seconds", e) : e;
        }

        @Override
        public synchronized void close() {
            closed = true;
            check.cancel(false);
            if (stalled) {
                Thread.interrupted();
            }
        }
    }

    /** The SHA-256 of a local file, lowercase hex. */
    public static String sha256(Path file) throws IOException {
        MessageDigest sha = sha256();
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) {
                sha.update(buf, 0, n);
            }
        }
        return HexFormat.of().formatHex(sha.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
