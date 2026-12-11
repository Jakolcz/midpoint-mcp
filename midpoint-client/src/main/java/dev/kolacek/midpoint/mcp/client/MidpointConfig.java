package dev.kolacek.midpoint.mcp.client;

import java.net.InetAddress;
import java.net.URI;
import java.nio.file.Path;
import java.util.Objects;

/**
 * How to reach one midPoint.
 *
 * @param baseUrl midPoint's URL including the context path, e.g. {@code https://idm.example.com/midpoint}. Must be
 *     {@code https}, except for a midPoint on this machine: every request carries a password or a bearer token.
 * @param username the midPoint user the client acts as, or {@code null} together with {@code password} for a client
 *     without a fixed user, whose calls each need a token ({@link MidpointClient#withBearerToken})
 * @param password that user's password; never printed by {@link #toString()}
 * @param caFile PEM file with CA certificates to trust in addition to the JVM's default ones, or {@code null}
 */
public record MidpointConfig(URI baseUrl, String username, String password, Path caFile) {

    public MidpointConfig {
        Objects.requireNonNull(baseUrl, "baseUrl");
        if (username != null || password != null) {
            Objects.requireNonNull(password, "password");
            if (username == null || username.isBlank()) {
                throw new IllegalArgumentException("midPoint username must not be blank");
            }
        }
        String scheme = baseUrl.getScheme();
        if (baseUrl.getHost() == null || scheme == null) {
            throw new IllegalArgumentException("midPoint URL must be an absolute http or https URL with a host");
        }
        // Credentials belong in username and password, where they are never printed; /ws/rest is appended to the path.
        if (baseUrl.getRawUserInfo() != null || baseUrl.getRawQuery() != null || baseUrl.getRawFragment() != null) {
            throw new IllegalArgumentException("midPoint URL must not contain user info, a query or a fragment");
        }
        if (scheme.equalsIgnoreCase("http")) {
            if (!isLoopback(baseUrl.getHost())) {
                throw new IllegalArgumentException("midPoint URL must use https unless midPoint runs on this machine");
            }
        } else if (!scheme.equalsIgnoreCase("https")) {
            throw new IllegalArgumentException("midPoint URL must be an absolute http or https URL with a host");
        }
        baseUrl = URI.create(baseUrl.toString().replaceAll("/+$", ""));
    }

    /** Whether {@code host} is this machine: {@code localhost} or a loopback IP literal, without a DNS lookup. */
    public static boolean isLoopback(String host) {
        if (host.equalsIgnoreCase("localhost")) {
            return true;
        }
        try {
            // URI keeps IPv6 literals in brackets; ofLiteral never does a DNS lookup.
            return InetAddress.ofLiteral(host.replaceAll("^\\[|]$", "")).isLoopbackAddress();
        } catch (IllegalArgumentException notAnIpLiteral) {
            return false;
        }
    }

    @Override
    public String toString() {
        return "MidpointConfig[baseUrl=" + baseUrl + ", username=" + username + ", password=***, caFile=" + caFile
                + "]";
    }
}
