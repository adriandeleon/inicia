package dev.inicia.cli;

import org.junit.jupiter.api.Test;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;

class HashCommandTest {

    @Test
    void aDownloadIsSavedUnderAPlainNameOnly() {
        assertThat(HashCommand.saveAs(URI.create("https://example.com/files/tool-2.0-x64.exe"))).isEqualTo("tool-2.0-x64.exe");
        assertThat(HashCommand.saveAs(URI.create("https://example.com/.."))).isEqualTo("download");
        assertThat(HashCommand.saveAs(URI.create("https://example.com/a/%2e%2e"))).isEqualTo("download");
        assertThat(HashCommand.saveAs(URI.create("https://example.com/"))).isEqualTo("download");
        assertThat(HashCommand.saveAs(URI.create("https://example.com/get?id=7"))).isEqualTo("get");
    }

    @Test
    void theEntryIsValidJsonWhateverTheSignerIsCalled() throws Exception {
        String entry = HashCommand.entry("msi", "https://example.com/t.msi", "ab".repeat(32), "Example \"Q\" Corp\\Ltd");
        var node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(entry);
        assertThat(node.get("signer").textValue()).isEqualTo("Example \"Q\" Corp\\Ltd");
        assertThat(node.get("type").textValue()).isEqualTo("msi");
        assertThat(HashCommand.entry("nsis", "https://example.com/t.exe", "ab".repeat(32), null)).doesNotContain("signer");
    }

    @Test
    void theCommonNameIsReadAsTheSignerCheckReadsIt() {
        var r = new dev.inicia.engine.SignatureCheck.Result(true, "CN=\"Evil, O=Mozilla Corporation\", O=Evil, C=US", "Valid");
        assertThat(r.commonName()).contains("Evil, O=Mozilla Corporation");
    }
}
