package dev.inicia.cli;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProxiesTest {

    @Test
    void proxyAddressesInTheUsualForms() {
        assertThat(Proxies.parse("proxy.corp:3128")).isEqualTo(new Proxies.Server("proxy.corp", 3128, null, null));
        assertThat(Proxies.parse("http://10.0.0.5:8080/")).isEqualTo(new Proxies.Server("10.0.0.5", 8080, null, null));
        assertThat(Proxies.parse("http://proxy")).isEqualTo(new Proxies.Server("proxy", 8080, null, null));
        assertThat(Proxies.parse("http://ada:p%40ss@proxy:3128"))
                .isEqualTo(new Proxies.Server("proxy", 3128, "ada", "p@ss"));
        assertThatThrownBy(() -> Proxies.parse("socks5://proxy:1080")).hasMessageContaining("isn't host:port");
        assertThatThrownBy(() -> Proxies.parse("::")).hasMessageContaining("isn't host:port");
    }

    @Test
    void noProxyBecomesJavasNonProxyHosts() {
        assertThat(Proxies.nonProxyHosts("localhost, .corp.example,10.1.2.3"))
                .isEqualTo("localhost|*.corp.example|10.1.2.3");
    }

    @Test
    void anUnusableProxyInTheEnvironmentIsLeftOutButAGivenOneIsAnError() {
        // set for other programs: inicia carries on without it (and Windows' settings apply)
        Proxies.apply(null, java.util.Map.of("ALL_PROXY", "socks5://127.0.0.1:1080"));
        assertThatThrownBy(() -> Proxies.apply("socks5://127.0.0.1:1080", java.util.Map.of()))
                .hasMessageContaining("isn't host:port");
    }

    private static final List<String> PROPERTIES = List.of("https.proxyHost", "https.proxyPort", "http.proxyHost",
            "http.proxyPort", "http.nonProxyHosts", "jdk.http.auth.tunneling.disabledSchemes");

    /** Runs with the proxy properties as they were before, and puts them back after. */
    private static void keepingProperties(Runnable test) {
        java.util.Map<String, String> before = new java.util.HashMap<>();
        PROPERTIES.forEach(p -> before.put(p, System.getProperty(p)));
        try {
            PROPERTIES.forEach(System::clearProperty);
            test.run();
        } finally {
            before.forEach((k, v) -> {
                if (v == null) {
                    System.clearProperty(k);
                } else {
                    System.setProperty(k, v);
                }
            });
            java.net.Authenticator.setDefault(null);
        }
    }

    @Test
    void iniciasOwnVariableWinsThenHttpsProxy() {
        keepingProperties(() -> {
            Proxies.apply(null, java.util.Map.of("HTTPS_PROXY", "other:1", "INICIA_PROXY", "mine:3128", "NO_PROXY", ".corp"));
            assertThat(System.getProperty("https.proxyHost")).isEqualTo("mine");
            assertThat(System.getProperty("https.proxyPort")).isEqualTo("3128");
            assertThat(System.getProperty("http.nonProxyHosts")).isEqualTo("*.corp");
        });
        keepingProperties(() -> {
            Proxies.apply(null, java.util.Map.of("https_proxy", "lower:8000"));
            assertThat(System.getProperty("https.proxyHost")).isEqualTo("lower");
        });
    }

    @Test
    void aGivenProxyWinsOverTheEnvironmentAndBringsItsLogin() {
        keepingProperties(() -> {
            Proxies.apply("http://ada:secret@given:9000", java.util.Map.of("INICIA_PROXY", "mine:3128"));
            assertThat(System.getProperty("http.proxyHost")).isEqualTo("given");
            assertThat(System.getProperty("jdk.http.auth.tunneling.disabledSchemes")).isEmpty();
            var login = java.net.Authenticator.requestPasswordAuthentication("given", null, 9000, "http", "", "basic",
                    null, java.net.Authenticator.RequestorType.PROXY);
            assertThat(login.getUserName()).isEqualTo("ada");
            assertThat(new String(login.getPassword())).isEqualTo("secret");
            // the login is for the proxy only, never for the sites downloaded from
            assertThat(java.net.Authenticator.requestPasswordAuthentication("example.com", null, 443, "https", "", "basic",
                    null, java.net.Authenticator.RequestorType.SERVER)).isNull();
        });
    }

    @Test
    void noVariableLeavesWindowsSettingsInCharge() {
        keepingProperties(() -> {
            Proxies.apply(null, java.util.Map.of());
            assertThat(System.getProperty("https.proxyHost")).isNull();
            assertThat(System.getProperty("java.net.useSystemProxies")).isEqualTo("true");
        });
    }
}
