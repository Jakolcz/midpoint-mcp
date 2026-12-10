package dev.kolacek.midpoint.mcp.server;

import dev.kolacek.midpoint.mcp.client.MidpointClient;
import dev.kolacek.midpoint.mcp.client.MidpointConfig;
import io.quarkiverse.mcp.server.ToolCallException;
import io.quarkus.runtime.configuration.ConfigUtils;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * The midPoint this server talks to, from {@code MIDPOINT_URL}, {@code MIDPOINT_USERNAME}, {@code MIDPOINT_PASSWORD}
 * and optionally {@code MIDPOINT_CA_FILE} (or the {@code midpoint.*} properties). Settings are checked on first use, so
 * a missing one doesn't stop the server: each midPoint tool answers with an error naming it.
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

    private MidpointClient client;

    /** The configured midPoint user, for the audit log; {@code -} if none. */
    String username() {
        return username.orElse("-");
    }

    String url() {
        return url.orElse("-");
    }

    synchronized MidpointClient client() {
        // Remote mode has no per-user login yet (M3). With these settings every HTTP client would act as one midPoint
        // user, which security rule 2 forbids, so midPoint tools stay local-only until then.
        if (ConfigUtils.isProfileActive("remote")) {
            throw new ToolCallException("midPoint tools are not available in remote mode yet: it has no per-user"
                    + " login, and this server never lets several users share one midPoint account. Use local mode.");
        }
        if (client == null) {
            List<String> missing = new ArrayList<>();
            if (url.isEmpty()) missing.add("MIDPOINT_URL");
            if (username.isEmpty()) missing.add("MIDPOINT_USERNAME");
            if (password.isEmpty()) missing.add("MIDPOINT_PASSWORD");
            if (!missing.isEmpty()) {
                throw new ToolCallException(
                        "The midPoint connection is not configured: set " + String.join(", ", missing) + ".");
            }
            try {
                client = new MidpointClient(new MidpointConfig(
                        URI.create(url.get()),
                        username.get(),
                        password.get(),
                        caFile.map(Path::of).orElse(null)));
            } catch (IllegalArgumentException | UncheckedIOException e) {
                // Messages from our own code and the JDK about the settings, never from midPoint.
                throw new ToolCallException("The midPoint connection settings are invalid: " + e.getMessage());
            }
        }
        return client;
    }

    @PreDestroy
    synchronized void close() {
        if (client != null) {
            client.close();
        }
    }
}
