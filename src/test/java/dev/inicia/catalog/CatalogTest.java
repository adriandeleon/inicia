package dev.inicia.catalog;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CatalogTest {

    private static Catalog catalog(String apps) throws Exception {
        return CatalogReader.read("t", "{ \"catalog\": 1, \"apps\": [" + apps + "] }");
    }

    private static String app(String id, String... requires) {
        return """
                { "id": "%s", "name": "%s", "requires": [%s],
                  "installers": [ { "arch": "x64", "type": "msi", "url": "https://example.com/%s.msi", "signer": "Example" } ] }
                """.formatted(id, id, String.join(", ", java.util.Arrays.stream(requires).map(r -> "\"" + r + "\"").toList()), id);
    }

    @Test
    void aBrokenRequirementElsewhereDoesntStopTheAppsAskedFor() throws Exception {
        Catalog c = catalog(String.join(",", app("ok", "runtime"), app("runtime"), app("broken", "gone")));
        assertThat(c.missingRequirements(List.of(c.app("ok").orElseThrow()))).isEmpty();
        assertThat(c.missingRequirements(List.of(c.app("broken").orElseThrow())))
                .containsExactly("broken: requires gone, which isn't in the catalog");
        assertThat(c.missingRequirements()).containsExactly("broken: requires gone, which isn't in the catalog");
    }

    @Test
    void aRequirementsRequirementCounts() throws Exception {
        Catalog c = catalog(String.join(",", app("top", "middle"), app("middle", "gone")));
        assertThat(c.missingRequirements(List.of(c.app("top").orElseThrow())))
                .containsExactly("middle: requires gone, which isn't in the catalog");
    }

    @Test
    void cyclesAreFoundOnceEach() throws Exception {
        Catalog c = catalog(String.join(",", app("a", "b"), app("b", "a"), app("c", "c2"), app("c2"), app("d", "e"),
                app("e", "f"), app("f", "d")));
        assertThat(c.requirementCycles()).containsExactly(
                "a requires b, which requires a",
                "d requires e, which requires f, which requires d");
        // still installable, each once, in some order
        assertThat(c.withRequirements(List.of(c.app("a").orElseThrow()))).extracting(App::id).containsExactlyInAnyOrder("a", "b");
    }

    @Test
    void theBuiltInCatalogHasNoCycles() {
        assertThat(CatalogReader.builtIn().requirementCycles()).isEmpty();
    }

    @Test
    void installMinutesIsReadAndChecked() throws Exception {
        Catalog c = catalog("""
                { "id": "big", "name": "Big", "installMinutes": 120,
                  "installers": [ { "arch": "x64", "type": "msi", "url": "https://example.com/big.msi", "signer": "Example" } ] }
                """);
        assertThat(c.app("big").orElseThrow().installTimeout()).contains(java.time.Duration.ofMinutes(120));
        assertThat(CatalogReader.builtIn().app("vs-buildtools").orElseThrow().installTimeout()).isPresent();
        for (String bad : List.of("0", "241", "1.5", "\"60\"")) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> catalog("""
                    { "id": "big", "name": "Big", "installMinutes": %s,
                      "installers": [ { "arch": "x64", "type": "msi", "url": "https://example.com/big.msi", "signer": "Example" } ] }
                    """.formatted(bad))).hasMessageContaining("installMinutes: must be a whole number of minutes, 1 to 240");
        }
    }
}
