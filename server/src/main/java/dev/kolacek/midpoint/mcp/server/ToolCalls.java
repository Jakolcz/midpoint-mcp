package dev.kolacek.midpoint.mcp.server;

import dev.kolacek.midpoint.mcp.client.MidpointClient;
import dev.kolacek.midpoint.mcp.client.MidpointException;
import io.quarkiverse.mcp.server.ToolCallException;
import io.quarkus.oidc.AccessTokenCredential;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.Locale;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jboss.logging.Logger;

/**
 * Runs one midPoint tool call: turns failures into tool errors with server-written messages and writes the audit line
 * (security rule 6). In local mode the log goes to stderr, keeping stdout for MCP messages. In remote mode the call acts
 * as the logged-in user, through their token exchanged for a midPoint one.
 */
@ApplicationScoped
class ToolCalls {

    static final String AUDIT_CATEGORY = "dev.kolacek.midpoint.mcp.audit";
    private static final Logger AUDIT = Logger.getLogger(AUDIT_CATEGORY);

    @Inject
    MidpointConnection midpoint;

    @Inject
    TokenExchange exchange;

    @Inject
    SecurityIdentity identity;

    /**
     * @param tool the tool name, for the audit line
     * @param call the work; checks its arguments (throwing {@link ToolCallException} for those it rejects) before it
     *     takes the midPoint client from the supplier, because in remote mode that calls the identity provider
     * @param target the OID the call was about, for the audit line, or {@code -}
     */
    <T> T run(String tool, Function<Supplier<MidpointClient>, T> call, Function<T, String> target) {
        return audited(tool, audit -> {
            T result = call.apply(client());
            audit.target = target.apply(result);
            return result;
        });
    }

    /**
     * Runs a call about one object: {@code target} checks and returns its OID (or throws {@link ToolCallException}),
     * and the audit line names it from then on, also when midPoint or the identity provider refuses the call. Like
     * {@link #run}, {@code call} checks its other arguments before it takes the client.
     */
    <T> T runFor(String tool, Supplier<String> target, BiFunction<Supplier<MidpointClient>, String, T> call) {
        return audited(tool, audit -> {
            Supplier<MidpointClient> client = client();
            String oid = target.get();
            audit.target = oid;
            return call.apply(client, oid);
        });
    }

    /**
     * The local user's client, or in remote mode one that acts as the caller. Settings and the caller's token are
     * checked now; the token exchange waits for the first {@code get()}, and happens once per call.
     */
    private Supplier<MidpointClient> client() {
        MidpointClient client = midpoint.client();
        if (!MidpointConnection.remote()) {
            return () -> client;
        }
        // Unreachable while /mcp requires a token, but a call must never go out without one.
        AccessTokenCredential token =
                identity.isAnonymous() ? null : identity.getCredential(AccessTokenCredential.class);
        if (token == null) {
            throw new ToolCallException("Not logged in: remote mode needs an access token.");
        }
        String callerToken = token.getToken();
        return new Supplier<>() {
            private MidpointClient asCaller;

            @Override
            public synchronized MidpointClient get() {
                if (asCaller == null) {
                    String midpointToken = exchange.forMidpoint(callerToken);
                    try {
                        asCaller = client.withBearerToken(midpointToken);
                    } catch (IllegalArgumentException e) {
                        throw new TokenExchange.Failed(); // the provider answered with something that is no token
                    }
                }
                return asCaller;
            }
        };
    }

    /** Who the call is for, for the audit line: the local midPoint user, or the token's principal name in remote mode. */
    private String user() {
        if (!MidpointConnection.remote()) {
            return midpoint.username();
        }
        return identity.isAnonymous() ? "-" : identity.getPrincipal().getName();
    }

    private static final class Audit {
        String target = "-";
    }

    private <T> T audited(String tool, Function<Audit, T> work) {
        long start = System.nanoTime();
        String outcome = "error";
        Audit audit = new Audit();
        try {
            T result = work.apply(audit);
            outcome = "ok";
            return result;
        } catch (ToolCallException e) {
            outcome = "rejected";
            throw e;
        } catch (MidpointException e) {
            outcome = "midpoint-" + e.kind().name().toLowerCase(Locale.ROOT);
            throw new ToolCallException(message(e));
        } catch (TokenExchange.Failed e) {
            outcome = "exchange-failed";
            throw new ToolCallException("The identity provider did not exchange the user's token for a midPoint token,"
                    + " so midPoint was not called. Check the token exchange settings (OIDC_CLIENT_ID,"
                    + " OIDC_CLIENT_SECRET, MIDPOINT_TOKEN_AUDIENCE) and the identity provider's log.");
        } finally {
            AUDIT.infof(
                    "tool=%s user=%s target=%s outcome=%s durationMs=%d",
                    tool, printable(user()), printable(audit.target), outcome, (System.nanoTime() - start) / 1_000_000);
        }
    }

    private String message(MidpointException e) {
        return switch (e.kind()) {
            case UNAUTHORIZED ->
                MidpointConnection.remote()
                        ? "midPoint rejected the exchanged token (HTTP 401). midPoint's REST needs an OIDC module that"
                                + " trusts the identity provider, and the user needs a midPoint account whose name"
                                + " matches the token's username claim."
                        : "midPoint rejected the credentials (HTTP 401). Check MIDPOINT_USERNAME and MIDPOINT_PASSWORD.";
            case FORBIDDEN ->
                "midPoint refused the request (HTTP 403): the midPoint user lacks an authorization for it,"
                        + " for example for REST access.";
            case NOT_FOUND ->
                "midPoint answered HTTP 404: the object does not exist, or MIDPOINT_URL lacks midPoint's context"
                        + " path (for example https://idm.example.com/midpoint).";
            case SERVER_ERROR -> "midPoint reported an internal error. Its log has the details.";
            case UNEXPECTED_RESPONSE ->
                "midPoint's response was not what this server expects. Check that MIDPOINT_URL points to midPoint"
                        + " itself, not to a login page or a proxy.";
            case UNREACHABLE -> "Could not reach midPoint at " + midpoint.url() + ".";
            case TLS ->
                "The TLS connection to midPoint failed. If its certificate comes from an internal CA, set"
                        + " MIDPOINT_CA_FILE to a PEM file with that CA.";
        };
    }

    // One record per line and no forged key=value fields, whatever the value holds: controls, format characters,
    // Unicode separators and whitespace all become '?'.
    private static String printable(String value) {
        return value == null || value.isBlank() ? "-" : value.replaceAll("[\\p{Cc}\\p{Cf}\\p{Z}\\s]", "?");
    }
}
