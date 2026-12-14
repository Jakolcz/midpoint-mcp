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

    record Owner(String user, long lastSeenNanos) {}

    final Map<String, Owner> owners = new ConcurrentHashMap<>();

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
        String user = owner(ctx.user() instanceof QuarkusHttpUser http ? http.getSecurityIdentity() : null);
        if (user == null) { // unreachable while /mcp requires a token with a subject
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
        // Refresh only a session that is still there: a plain put could bring back one a concurrent DELETE just
        // removed.
        long now = System.nanoTime();
        Owner owner = owners.computeIfPresent(
                session, (id, current) -> current.user().equals(user) ? new Owner(user, now) : current);
        if (owner == null || !owner.user().equals(user)) {
            ctx.response().setStatusCode(404).end();
            return;
        }
        // Forget the session before the client hears that it ended (DELETE) or that the extension no longer knows it.
        ctx.addHeadersEndHandler(ignored -> {
            int status = ctx.response().getStatusCode();
            if (status == 404 || (ctx.request().method() == HttpMethod.DELETE && status / 100 == 2)) {
                owners.remove(session);
            }
        });
        ctx.next();
    }

    private void forgetIdle() {
        if (idleTimeout.isPositive()) {
            long now = System.nanoTime();
            owners.values().removeIf(owner -> now - owner.lastSeenNanos() > idleTimeout.toNanos());
        }
    }

    /**
     * Who owns what this identity opens: a JWT's issuer and subject, or the principal name of a token that is no JWT.
     * {@code null}, so the request fails, when that is missing or blank: an empty key would be shared by everyone.
     */
    static String owner(SecurityIdentity identity) {
        if (identity == null || identity.isAnonymous()) {
            return null;
        }
        if (identity.getPrincipal() instanceof JsonWebToken jwt) {
            return blank(jwt.getIssuer()) || blank(jwt.getSubject()) ? null : jwt.getIssuer() + "\n" + jwt.getSubject();
        }
        String name = identity.getPrincipal().getName();
        return blank(name) ? null : name;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
