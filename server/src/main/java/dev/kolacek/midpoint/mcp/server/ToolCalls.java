package dev.kolacek.midpoint.mcp.server;

import dev.kolacek.midpoint.mcp.client.MidpointClient;
import dev.kolacek.midpoint.mcp.client.MidpointException;
import io.quarkiverse.mcp.server.ToolCallException;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.Locale;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jboss.logging.Logger;

/**
 * Runs one midPoint tool call: turns failures into tool errors with server-written messages and writes the audit line
 * (security rule 6). In local mode the log goes to stderr, keeping stdout for MCP messages.
 */
@ApplicationScoped
class ToolCalls {

    static final String AUDIT_CATEGORY = "dev.kolacek.midpoint.mcp.audit";
    private static final Logger AUDIT = Logger.getLogger(AUDIT_CATEGORY);

    @Inject
    MidpointConnection midpoint;

    /**
     * @param tool the tool name, for the audit line
     * @param call the work; may throw {@link ToolCallException} for arguments it rejects
     * @param target the OID the call was about, for the audit line, or {@code -}
     */
    <T> T run(String tool, Function<MidpointClient, T> call, Function<T, String> target) {
        return audited(tool, audit -> {
            T result = call.apply(midpoint.client());
            audit.target = target.apply(result);
            return result;
        });
    }

    /**
     * Runs a call about one object: {@code target} checks and returns its OID (or throws {@link ToolCallException}),
     * and the audit line names it from then on, also when midPoint refuses the call.
     */
    <T> T runFor(String tool, Supplier<String> target, BiFunction<MidpointClient, String, T> call) {
        return audited(tool, audit -> {
            MidpointClient client = midpoint.client();
            String oid = target.get();
            audit.target = oid;
            return call.apply(client, oid);
        });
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
        } finally {
            AUDIT.infof(
                    "tool=%s user=%s target=%s outcome=%s durationMs=%d",
                    tool,
                    printable(midpoint.username()),
                    printable(audit.target),
                    outcome,
                    (System.nanoTime() - start) / 1_000_000);
        }
    }

    private String message(MidpointException e) {
        return switch (e.kind()) {
            case UNAUTHORIZED ->
                "midPoint rejected the credentials (HTTP 401). Check MIDPOINT_USERNAME and MIDPOINT_PASSWORD.";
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
