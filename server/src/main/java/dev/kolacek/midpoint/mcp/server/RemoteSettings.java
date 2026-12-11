package dev.kolacek.midpoint.mcp.server;

import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Stops remote mode at startup unless its settings are complete and no fixed midPoint account is set (security rule
 * 2). A missing OIDC_ISSUER_URL already stops quarkus-oidc, as {@code quarkus.oidc.auth-server-url}.
 */
@ApplicationScoped
class RemoteSettings {

    @ConfigProperty(name = "mcp.public-url")
    Optional<String> publicUrl;

    @ConfigProperty(name = "oidc.client-id")
    Optional<String> clientId;

    @ConfigProperty(name = "oidc.client-secret")
    Optional<String> clientSecret;

    @ConfigProperty(name = "midpoint.username")
    Optional<String> username;

    @ConfigProperty(name = "midpoint.password")
    Optional<String> password;

    void check(@Observes StartupEvent event) {
        if (!MidpointConnection.remote()) {
            return;
        }
        if (set(username) || set(password)) {
            throw new IllegalStateException("Remote mode does not use MIDPOINT_USERNAME or MIDPOINT_PASSWORD: each user"
                    + " acts as themself with an exchanged token. Unset both.");
        }
        List<String> missing = new ArrayList<>();
        Map.of("MCP_PUBLIC_URL", publicUrl, "OIDC_CLIENT_ID", clientId, "OIDC_CLIENT_SECRET", clientSecret)
                .forEach((name, value) -> {
                    if (!set(value)) {
                        missing.add(name);
                    }
                });
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Remote mode needs "
                    + String.join(", ", missing.stream().sorted().toList()) + ".");
        }
        if (!isCanonical(publicUrl.get().strip())) {
            throw new IllegalStateException("MCP_PUBLIC_URL must be the absolute http or https URL that MCP clients use"
                    + " for this server, without a fragment, e.g. https://mcp.example.com/mcp.");
        }
    }

    private static boolean set(Optional<String> value) {
        return value.filter(v -> !v.isBlank()).isPresent();
    }

    // The MCP spec's canonical server URI: tokens must carry it as their audience.
    private static boolean isCanonical(String url) {
        try {
            URI uri = new URI(url);
            return ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null
                    && uri.getRawFragment() == null;
        } catch (Exception e) {
            return false;
        }
    }
}
