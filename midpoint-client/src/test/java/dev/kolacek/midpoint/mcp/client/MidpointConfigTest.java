package dev.kolacek.midpoint.mcp.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MidpointConfigTest {

    private static MidpointConfig config(String url) {
        return new MidpointConfig(URI.create(url), "user", "secret-password", null);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://idm.example.com/midpoint",
                "http://localhost:8080/midpoint",
                "http://LOCALHOST:8080/midpoint",
                "http://127.0.0.1:8080/midpoint",
                "http://127.1.2.3/midpoint",
                "http://[::1]:8080/midpoint"
            })
    void acceptsHttpsAndLoopbackHttp(String url) {
        assertEquals(URI.create(url), config(url).baseUrl());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://idm.example.com/midpoint",
                "http://10.0.0.5/midpoint",
                "http://localhost.example.com/midpoint",
                "ftp://idm.example.com/midpoint",
                "idm.example.com/midpoint",
                "/midpoint",
                "https://jdoe:secret@idm.example.com/midpoint",
                "https://idm.example.com/midpoint?secret=1",
                "https://idm.example.com/midpoint#secret"
            })
    void rejectsPlainHttpToOtherHostsUserInfoQueriesAndNonHttpUrls(String url) {
        var e = assertThrows(IllegalArgumentException.class, () -> config(url));
        assertFalse(e.getMessage().contains("secret"), "must not echo the URL: " + e.getMessage());
    }

    @Test
    void dropsTrailingSlashes() {
        assertEquals(
                URI.create("https://idm.example.com/midpoint"),
                config("https://idm.example.com/midpoint//").baseUrl());
    }

    @Test
    void requiresAUsername() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new MidpointConfig(URI.create("https://idm.example.com/midpoint"), " ", "x", null));
    }

    @Test
    void allowsNoUserForClientsThatAuthenticateWithTokens() {
        assertNull(new MidpointConfig(URI.create("https://idm.example.com/midpoint"), null, null, null).username());
    }

    @Test
    void requiresAPasswordWithAUserAndAUserWithAPassword() {
        URI url = URI.create("https://idm.example.com/midpoint");
        assertThrows(NullPointerException.class, () -> new MidpointConfig(url, "user", null, null));
        assertThrows(IllegalArgumentException.class, () -> new MidpointConfig(url, null, "secret", null));
    }

    @Test
    void toStringHidesThePassword() {
        assertFalse(config("https://idm.example.com/midpoint").toString().contains("secret-password"));
    }
}
