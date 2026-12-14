package dev.kolacek.midpoint.mcp.server;

import dev.kolacek.midpoint.mcp.client.MidpointClient;
import dev.kolacek.midpoint.mcp.client.MidpointConfig;
import io.quarkiverse.mcp.server.ToolCallException;
import io.quarkus.runtime.LaunchMode;
import io.quarkus.runtime.configuration.ConfigUtils;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * The midPoint this server talks to, from {@code MIDPOINT_URL}, {@code MIDPOINT_USERNAME}, {@code MIDPOINT_PASSWORD}
 * and optionally {@code MIDPOINT_CA_FILE} (or the {@code midpoint.*} properties). Settings are checked on first use, so
 * a missing one doesn't stop the server: each midPoint tool answers with an error naming it. In remote mode there is
 * no midPoint user: each call carries the caller's exchanged token ({@link ToolCalls}), and a configured username or
 * password stops the server at startup ({@link RemoteSettings}).
 */
@ApplicationScoped
class MidpointConnection {

    @ConfigProperty(name = "midpoint.url")
    Optional<String> url;

    @ConfigProperty(name = "midpoint.username")
    Optional<String> username;

    @ConfigProperty(name = "midpoint.password")
    Optional<String> password;

    @ConfigProperty(name = "midpoint.ca-file")
    Optional<String> caFile;

    // Quarkus's own default is true; local mode sets it to false (ADR 0003).
    @ConfigProperty(name = "quarkus.http.host-enabled", defaultValue = "true")
    boolean httpListening;

    private MidpointClient client;

    /** Remote mode: users log in through the identity provider (plan 0004). */
    static boolean remote() {
        return ConfigUtils.isProfileActive("remote");
    }

    /** The configured midPoint user, for the audit log; {@code -} if none. */
    String username() {
        return set(username).orElse("-");
    }

    String url() {
        return set(url).orElse("-");
    }

    // A blank setting counts as not set.
    private static Optional<String> set(Optional<String> value) {
        return value.filter(v -> !v.isBlank());
    }

    /**
     * The local user's client, or in remote mode the client without a user, which needs {@link
     * MidpointClient#withBearerToken} for every call.
     */
    synchronized MidpointClient client() {
        // HTTP without the remote profile has no login, and every HTTP client would act as the one configured midPoint
        // user, which security rule 2 forbids. Except in @QuarkusTest, which talks HTTP to a fake midPoint.
        if (!remote() && httpListening && LaunchMode.current() != LaunchMode.TEST) {
            throw new ToolCallException("midPoint tools are not available over HTTP without remote mode's login"
                    + " (-Dquarkus.profile=remote): this server never lets several users share one midPoint account.");
        }
        if (client == null) {
            List<String> missing = new ArrayList<>();
            if (set(url).isEmpty()) missing.add("MIDPOINT_URL");
            if (!remote() && set(username).isEmpty()) missing.add("MIDPOINT_USERNAME");
            if (!remote() && set(password).isEmpty()) missing.add("MIDPOINT_PASSWORD");
            if (!missing.isEmpty()) {
                throw new ToolCallException(
                        "The midPoint connection is not configured: set " + String.join(", ", missing) + ".");
            }
            try {
                client = new MidpointClient(new MidpointConfig(
                        parseUrl(url.get().strip()),
                        remote() ? null : username.get(),
                        remote() ? null : password.get(),
                        set(caFile).map(String::strip).map(Path::of).orElse(null)));
            } catch (IllegalArgumentException | UncheckedIOException e) {
                // Messages from our own code and the JDK about the settings, never from midPoint.
                throw new ToolCallException("The midPoint connection settings are invalid: " + e.getMessage());
            }
        }
        return client;
    }

    private static URI parseUrl(String value) {
        try {
            return new URI(value);
        } catch (URISyntaxException e) {
            // Not e.getMessage(): the JDK quotes the whole value, which may hold a password.
            throw new IllegalArgumentException("MIDPOINT_URL is not a valid URL");
        }
    }

    @PreDestroy
    synchronized void close() {
        if (client != null) {
            client.close();
        }
    }
}
