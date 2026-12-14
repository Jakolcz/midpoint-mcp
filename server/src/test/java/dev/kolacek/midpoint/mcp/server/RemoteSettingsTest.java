package dev.kolacek.midpoint.mcp.server;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The URL rules remote mode checks at startup; the packaged jar's refusals are in {@link RemoteStartupIT}. */
class RemoteSettingsTest {

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://mcp.example.com/mcp",
                "https://mcp.example.com",
                "http://localhost:8081/mcp",
                "https://example.com/idm/mcp?tenant=a"
            })
    void acceptsPublicUrlsQuarkusReadsAsAbsolute(String url) {
        assertTrue(RemoteSettings.isCanonical(url), url);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                " https://mcp.example.com/mcp",
                "https://mcp.example.com/mcp ",
                "HTTPS://mcp.example.com/mcp",
                "Https://mcp.example.com/mcp",
                "https://jdoe:secret@mcp.example.com/mcp",
                "https://mcp.example.com/mcp,https://other.example.com",
                "https://mcp.example.com/*",
                "https://mcp.example.com/mcp#x",
                "https:///mcp",
                "/mcp",
                "mcp.example.com/mcp",
                "ftp://mcp.example.com/mcp"
            })
    void rejectsPublicUrlsQuarkusWouldReadDifferently(String url) {
        assertFalse(RemoteSettings.isCanonical(url), url);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://sso.example.com/realms/example",
                "http://localhost:8180/realms/midpoint",
                "http://127.0.0.1:8180/realms/midpoint",
                "http://[::1]:8180/realms/midpoint"
            })
    void acceptsHttpsIssuersAndLocalHttpOnes(String url) {
        assertTrue(RemoteSettings.isSafeIssuer(url), url);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://sso.example.com/realms/example",
                "http://10.0.0.5/realms/example",
                "http://localhost.example.com/realms/x",
                "ftp://sso.example.com",
                "sso.example.com/realms/example",
                " https://sso.example.com/realms/example",
                "https://sso.example.com/realms/example ",
                "https://client:secret@sso.example.com/realms/example"
            })
    void rejectsIssuersReachedInCleartextOrPublishedWithCredentials(String url) {
        assertFalse(RemoteSettings.isSafeIssuer(url), url);
    }
}
