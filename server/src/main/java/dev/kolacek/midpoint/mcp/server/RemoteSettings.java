package dev.kolacek.midpoint.mcp.server;

import dev.kolacek.midpoint.mcp.client.MidpointConfig;
import io.quarkiverse.mcp.server.ToolCallException;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Stops remote mode at startup unless its settings are complete and usable and no fixed midPoint account is set
 * (security rule 2). A missing OIDC_ISSUER_URL already stops quarkus-oidc, as {@code quarkus.oidc.auth-server-url}.
 */
@ApplicationScoped
class RemoteSettings {

    @ConfigProperty(name = "mcp.public-url")
    Optional<String> publicUrl;

    @ConfigProperty(name = "oidc.issuer-url")
    Optional<String> issuerUrl;

    @ConfigProperty(name = "midpoint.url")
    Optional<String> midpointUrl;

    @ConfigProperty(name = "oidc.client-id")
    Optional<String> clientId;

    @ConfigProperty(name = "oidc.client-secret")
    Optional<String> clientSecret;

    @ConfigProperty(name = "midpoint.username")
    Optional<String> username;

    @ConfigProperty(name = "midpoint.password")
    Optional<String> password;

    @Inject
    MidpointConnection midpoint;

    void check(@Observes StartupEvent event) {
        if (!MidpointConnection.remote()) {
            return;
        }
        if (set(username) || set(password)) {
            throw new IllegalStateException("Remote mode does not use MIDPOINT_USERNAME or MIDPOINT_PASSWORD: each user"
                    + " acts as themself with an exchanged token. Unset both.");
        }
        List<String> missing = new ArrayList<>();
        Map.of(
                        "MCP_PUBLIC_URL", publicUrl,
                        "OIDC_CLIENT_ID", clientId,
                        "OIDC_CLIENT_SECRET", clientSecret,
                        "MIDPOINT_URL", midpointUrl)
                .forEach((name, value) -> {
                    if (!set(value)) {
                        missing.add(name);
                    }
                });
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Remote mode needs "
                    + String.join(", ", missing.stream().sorted().toList()) + ".");
        }
        // Not stripped: quarkus-oidc takes the value as it is, as the audience and the resource.
        if (!isCanonical(publicUrl.get())) {
            throw new IllegalStateException("MCP_PUBLIC_URL must be the absolute http or https URL that MCP clients use"
                    + " for this server (lowercase scheme, no spaces, user info, fragment, commas or '*'), e.g."
                    + " https://mcp.example.com/mcp.");
        }
        // The client secret, every caller's token and every exchanged token go to the identity provider.
        if (issuerUrl.isPresent() && !isSafeIssuer(issuerUrl.get())) {
            throw new IllegalStateException(
                    "OIDC_ISSUER_URL must use https, unless the identity provider runs on this machine.");
        }
        // Builds the midPoint client (no network): a bad MIDPOINT_URL or MIDPOINT_CA_FILE stops the server now.
        try {
            midpoint.client();
        } catch (ToolCallException e) {
            throw new IllegalStateException(e.getMessage());
        }
    }

    private static boolean set(Optional<String> value) {
        return value.filter(v -> !v.isBlank()).isPresent();
    }

    /**
     * The MCP spec's canonical server URI, in the form quarkus-oidc reads it: it recognises an absolute resource only by
     * a lowercase {@code http} prefix, splits the audience setting at commas, rejects {@code *} in the metadata path,
     * and publishes the resource unauthenticated, so no user info either.
     */
    static boolean isCanonical(String url) {
        if (!(url.startsWith("https://") || url.startsWith("http://")) || url.contains(",") || url.contains("*")) {
            return false;
        }
        try {
            URI uri = new URI(url);
            return uri.getHost() != null && uri.getRawUserInfo() == null && uri.getRawFragment() == null;
        } catch (URISyntaxException e) { // spaces among others
            return false;
        }
    }

    /**
     * {@code https}, or {@code http} to this machine, as midPoint's own URL must be; no user info, since quarkus-oidc
     * publishes the issuer in the unauthenticated metadata. Not stripped: quarkus-oidc takes the value as it is.
     */
    static boolean isSafeIssuer(String url) {
        try {
            URI uri = new URI(url);
            return uri.getHost() != null
                    && uri.getRawUserInfo() == null
                    && ("https".equalsIgnoreCase(uri.getScheme())
                            || ("http".equalsIgnoreCase(uri.getScheme()) && MidpointConfig.isLoopback(uri.getHost())));
        } catch (URISyntaxException e) {
            return false;
        }
    }
}
