package dev.kolacek.midpoint.mcp.server;

import io.quarkus.oidc.client.OidcClient;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Remote mode: exchanges the caller's access token at the identity provider (RFC 8693) for one midPoint accepts, once
 * per tool call. The caller's own token never goes to midPoint (security rule 2), and neither token is kept.
 */
@ApplicationScoped
class TokenExchange {

    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    /** The identity provider refused or failed the exchange; its answer is deliberately not kept. */
    static final class Failed extends RuntimeException {
        Failed() {
            super("Token exchange failed", null, false, false);
        }
    }

    @Inject
    OidcClient oidc;

    // Keycloak issues the audiences its client scopes allow; "audience" narrows them (docs/midpoint-notes.md).
    @ConfigProperty(name = "midpoint.token-audience")
    Optional<String> audience;

    String forMidpoint(String callerToken) {
        Map<String, String> params = new HashMap<>();
        params.put("subject_token", callerToken);
        audience.map(String::strip).filter(a -> !a.isEmpty()).ifPresent(a -> params.put("audience", a));
        try {
            String token = oidc.getTokens(params).await().atMost(TIMEOUT).getAccessToken();
            if (token == null || token.isBlank()) {
                throw new Failed();
            }
            return token;
        } catch (RuntimeException e) {
            // OidcClientException carries the provider's response body; none of it goes further.
            throw new Failed();
        }
    }
}
