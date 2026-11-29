package dev.inicia.cli;

import dev.inicia.engine.Downloader;
import dev.inicia.engine.SignatureCheck;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.Callable;

@Command(name = "hash", mixinStandardHelpOptions = true,
        description = {
                "Prints an installer's SHA-256 and (on Windows) its signer, with a catalog entry to",
                "start from: the quickest way to add an installer of your own."})
final class HashCommand implements Callable<Integer> {

    @Parameters(paramLabel = "<file|url>", description = "A local installer, or its https:// download address.")
    String source;

    @Override
    public Integer call() throws Exception {
        Path file;
        Path tmpDir = null;
        String url;
        if (source.startsWith("https://")) {
            tmpDir = Files.createTempDirectory("inicia-hash-");
            URI uri = URI.create(source);
            file = tmpDir.resolve(saveAs(uri));
            new Downloader("inicia/" + Version.get()).fetch(uri, file);
            url = source;
        } else {
            file = Path.of(source);
            url = "https://…/" + file.getFileName();
        }
        try {
            String sha256 = Downloader.sha256(file);
            String signer = null;
            System.out.println("sha256  " + sha256);
            if (Platform.isWindows()) {
                SignatureCheck.Result sig = Platform.signatures().check(file);
                System.out.println("signature  " + sig.status() + (sig.subject().isEmpty() ? "" : ": " + sig.subject()));
                if (sig.valid()) {
                    signer = sig.commonName().orElse(null);
                }
            }
            String lower = file.getFileName().toString().toLowerCase(Locale.ROOT);
            String type = lower.endsWith(".msi") ? "msi" : lower.endsWith(".msix") ? "msix" : "nsis";
            System.out.println();
            System.out.println(entry(type, url, sha256, signer));
            if (type.equals("nsis")) {
                System.out.println("Check the type: nsis takes /S, inno /VERYSILENT; anything else is exe, with \"args\".");
            }
            return 0;
        } finally {
            if (tmpDir != null) {
                Files.deleteIfExists(file);
                Files.deleteIfExists(tmpDir);
            }
        }
    }

    /**
     * The name to save a download as: the address's last segment when it's a plain file name, else
     * "download". Never "..", or anything else that would land outside the folder.
     */
    static String saveAs(URI uri) {
        String path = uri.getPath() == null ? "" : uri.getPath();
        String last = path.substring(path.lastIndexOf('/') + 1);
        return last.matches("[A-Za-z0-9._ -]+") && !last.matches("\\.+") ? last : "download";
    }

    /** The catalog entry to start from, as JSON, so a signer's quotes and backslashes are escaped. */
    static String entry(String type, String url, String sha256, String signer) {
        com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();
        com.fasterxml.jackson.databind.node.ObjectNode node = json.createObjectNode()
                .put("arch", "x64").put("type", type).put("url", url).put("sha256", sha256);
        if (signer != null) {
            node.put("signer", signer);
        }
        try {
            return json.writerWithDefaultPrettyPrinter().writeValueAsString(node);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
