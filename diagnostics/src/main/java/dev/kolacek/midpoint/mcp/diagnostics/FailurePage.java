package dev.kolacek.midpoint.mcp.diagnostics;

import dev.kolacek.midpoint.mcp.client.MidpointUser;
import dev.kolacek.midpoint.mcp.client.ObjectRef;
import java.time.Instant;
import java.util.List;

/** A page of users with recent failed operations, sorted by user name. */
public record FailurePage(List<UserFailures> users, boolean hasMore) {

    public FailurePage {
        users = List.copyOf(users);
    }

    /** One user's failed operation records in the time window, most recent first. */
    public record UserFailures(MidpointUser user, List<FailedOperation> failures) {

        public UserFailures {
            failures = List.copyOf(failures);
        }
    }

    /**
     * One failed operation record. Values are midPoint text and therefore untrusted.
     *
     * @param source {@code user} or {@code shadow}: where midPoint kept the record
     * @param objectOid the user's or the shadow's OID
     * @param resource the resource concerned, if midPoint named one
     * @param status {@code fatal_error}, {@code partial_error} or {@code in_progress} (a failure midPoint will retry)
     */
    public record FailedOperation(
            String source,
            String objectOid,
            ObjectRef resource,
            Instant timestamp,
            String status,
            String message,
            String taskOid) {}
}
