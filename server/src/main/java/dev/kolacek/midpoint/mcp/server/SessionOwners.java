package dev.kolacek.midpoint.mcp.server;

import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.vertx.http.runtime.filters.Filters;
import io.quarkus.vertx.http.runtime.security.QuarkusHttpUser;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.jwt.JsonWebToken;

/**
 * Remote mode: each MCP session (protocol 2025-11-25) belongs to the user who opened it (plan 0004, D3). The MCP
 * extension only checks that a session exists, so without this another logged-in user who learned a session ID could
 * end the session or read its server-sent messages. Such a request gets 404, as for an unknown session. The legacy SSE
 * transport (2024-11-05) has connections this can't bind and no supported client needs it, so it answers 404 too.
 * Stateless requests (2026-07-28) carry no session and pass.
 */
@ApplicationScoped
class SessionOwners {

    static final String SESSION_HEADER = "Mcp-Session-Id";

    private record Owner(String user, long lastSeenNanos) {}

    private final Map<String, Owner> owners = new ConcurrentHashMap<>();

    // The extension closes idle sessions after this; owners of older sessions are forgotten after it too.
    @ConfigProperty(name = "quarkus.mcp.server.connection-idle-timeout", defaultValue = "30m")
    Duration idleTimeout;

    // Filters run before every route, highest priority first: after authentication (200) and authorization (100).
    private static final int PRIORITY = 50;

    void install(@Observes Filters filters) {
        if (MidpointConnection.remote()) {
            filters.register(this::filter, PRIORITY);
        }
    }

    private void filter(RoutingContext ctx) {
        String path = ctx.normalizedPath();
        if (path.equals("/mcp")) {
            check(ctx);
        } else if (path.startsWith("/mcp/")) {
            ctx.response().setStatusCode(404).end();
        } else {
            ctx.next();
        }
    }

    private void check(RoutingContext ctx) {
        String user = user(ctx);
        if (user == null) { // unreachable while /mcp requires a token
            ctx.response().setStatusCode(401).end();
            return;
        }
        String session = ctx.request().getHeader(SESSION_HEADER);
        if (session == null) {
            // A new session's ID appears only in the response to initialize.
            ctx.addHeadersEndHandler(ignored -> {
                String created = ctx.response().headers().get(SESSION_HEADER);
                if (created != null) {
                    forgetIdle();
                    owners.put(created, new Owner(user, System.nanoTime()));
                }
            });
            ctx.next();
            return;
        }
        Owner owner = owners.get(session);
        if (owner == null || !owner.user().equals(user)) {
            ctx.response().setStatusCode(404).end();
            return;
        }
        owners.put(session, new Owner(user, System.nanoTime()));
        if (ctx.request().method() == HttpMethod.DELETE) {
            ctx.addEndHandler(ignored -> {
                if (ctx.response().getStatusCode() / 100 == 2) {
                    owners.remove(session);
                }
            });
        }
        ctx.next();
    }

    private void forgetIdle() {
        if (idleTimeout.isPositive()) {
            long now = System.nanoTime();
            owners.values().removeIf(owner -> now - owner.lastSeenNanos() > idleTimeout.toNanos());
        }
    }

    /** The token's issuer and subject, or the principal name for a token that is no JWT; {@code null} if anonymous. */
    private static String user(RoutingContext ctx) {
        SecurityIdentity identity = ctx.user() instanceof QuarkusHttpUser user ? user.getSecurityIdentity() : null;
        if (identity == null || identity.isAnonymous()) {
            return null;
        }
        return identity.getPrincipal() instanceof JsonWebToken jwt && jwt.getSubject() != null
                ? jwt.getIssuer() + "\n" + jwt.getSubject()
                : identity.getPrincipal().getName();
    }
}
