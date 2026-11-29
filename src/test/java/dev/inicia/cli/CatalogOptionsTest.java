package dev.inicia.cli;

import dev.inicia.catalog.Catalog;
import dev.inicia.catalog.CatalogReader;
import dev.inicia.catalog.SignedCatalog;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Which catalog a run uses: the site's signed one, the built-in one, and what's never mixed. */
class CatalogOptionsTest {

    private final KeyPair keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    private final List<String> fetched = new ArrayList<>();

    CatalogOptionsTest() throws Exception {
    }

    private static String app(String id, String version) {
        return """
                { "id": "%s", "name": "%s", "version": "%s", "category": "Tools",
                  "installers": [ { "arch": "x64", "type": "msi", "url": "https://example.com/%s.msi", "signer": "Example" } ] }
                """.formatted(id, id, version, id);
    }

    private static String catalog(String... apps) {
        return "{ \"catalog\": 1, \"apps\": [" + String.join(",", apps) + "] }";
    }

    private static final String BUILT_IN = catalog(app("tool", "1.0"), app("old", "1.0"));

    private String sign(String published, byte[] json) throws Exception {
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(keys.getPrivate());
        s.update(SignedCatalog.signedPrefix(published));
        s.update(json);
        return "inicia-catalog-signature 1\npublished " + published + "\ned25519 " + Base64.getEncoder().encodeToString(s.sign()) + "\n";
    }

    /** Options whose site serves this catalog, signed at this time (or fails, with null). */
    private CatalogOptions options(String latest, String published) throws Exception {
        CatalogOptions o = new CatalogOptions();
        byte[] json = latest == null ? null : latest.getBytes(StandardCharsets.UTF_8);
        String sig = latest == null ? null : sign(published, json);
        o.fetch = (url, limit) -> {
            fetched.add(url.toString());
            if (json == null) {
                throw new IOException("HTTP 503 from example.com");
            }
            return url.toString().endsWith(".sig") ? sig.getBytes(StandardCharsets.US_ASCII) : json;
        };
        o.key = () -> Optional.of(keys.getPublic());
        o.built = () -> Instant.parse("2026-11-01T00:00:00Z");
        o.builtIn = () -> {
            try {
                return CatalogReader.read("built-in", BUILT_IN);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };
        o.latestUrl = () -> "https://example.com/catalog.json";
        return o;
    }

    @Test
    void theLatestSignedCatalogIsUsed() throws Exception {
        CatalogOptions o = options(catalog(app("tool", "2.0"), app("old", "1.0"), app("new", "1.0")), "2026-11-20T00:00:00Z");
        Catalog c = o.load(List.of("tool", "new"));
        assertThat(c.app("tool").orElseThrow().version()).contains("2.0");
        assertThat(o.source()).isEqualTo("the latest catalog, published 2026-11-20 (its signature checks out)");
        assertThat(fetched).containsExactly("https://example.com/catalog.json", "https://example.com/catalog.json.sig");
    }

    @Test
    void anAppTheLatestCatalogLeftOutIsntTakenFromTheBuiltInOne() throws Exception {
        CatalogOptions o = options(catalog(app("tool", "2.0")), "2026-11-20T00:00:00Z");
        assertThatThrownBy(() -> o.load(List.of("tool", "old")))
                .isInstanceOf(IOException.class)
                .hasMessage("old is no longer in inicia's catalog (the latest, published 2026-11-20, left it out); "
                        + "--built-in-catalog installs the copy built into this inicia, if you mean to");
        // asked for, it's there, and the site isn't asked
        fetched.clear();
        CatalogOptions mine = options(catalog(app("tool", "2.0")), "2026-11-20T00:00:00Z");
        mine.builtInOnly = true;
        assertThat(mine.load(List.of("old")).app("old")).isPresent();
        assertThat(fetched).isEmpty();
    }

    @Test
    void anIdNeitherCatalogHasIsLeftForResolveToReport() throws Exception {
        CatalogOptions o = options(catalog(app("tool", "2.0")), "2026-11-20T00:00:00Z");
        Catalog c = o.load(List.of("nonesuch"));
        assertThatThrownBy(() -> CatalogOptions.resolve(c, List.of("nonesuch")))
                .hasMessage("not in the catalog: nonesuch (inicia list shows what is)");
    }

    @Test
    void anUnreachableOrRefusedCatalogMeansTheBuiltInOne() throws Exception {
        CatalogOptions down = options(null, null);
        assertThat(down.load(List.of("old")).app("tool").orElseThrow().version()).contains("1.0");
        assertThat(down.source()).isEqualTo("the catalog built into inicia (the latest couldn't be fetched: HTTP 503 from example.com)");

        // signed before this inicia was built: a replay, not taken
        CatalogOptions old = options(catalog(app("tool", "0.9")), "2026-10-01T00:00:00Z");
        assertThat(old.load(List.of("tool")).app("tool").orElseThrow().version()).contains("1.0");
        assertThat(old.source()).startsWith("the catalog built into inicia (the latest one was refused: it's older than");
    }

    @Test
    void requirementsAreCheckedForTheAppsAskedForOnly() throws Exception {
        Catalog c = CatalogReader.read("t", catalog(app("tool", "1.0"), """
                { "id": "broken", "name": "Broken", "requires": ["gone"],
                  "installers": [ { "arch": "x64", "type": "msi", "url": "https://example.com/b.msi", "signer": "Example" } ] }
                """));
        assertThat(CatalogOptions.resolve(c, List.of("tool"))).extracting(a -> a.id()).containsExactly("tool");
        assertThatThrownBy(() -> CatalogOptions.resolve(c, List.of("broken"))).hasMessageContaining("requires gone");
    }
}
