package dev.kolacek.midpoint.mcp.client;

import java.util.List;

/**
 * A user with what decides and shows their access, reduced to the fields this project uses. Untrusted midPoint text.
 *
 * @param memberships {@code roleMembershipRef}: every role, org, service and archetype the user has, directly or
 *     indirectly
 * @param links {@code linkRef}: the user's shadows (accounts), named by midPoint
 * @param operations the user's own {@code operationExecution} records
 */
public record UserDetail(
        MidpointUser user,
        List<Assignment> assignments,
        List<ObjectRef> memberships,
        List<ObjectRef> links,
        List<OperationRecord> operations) {

    public UserDetail {
        assignments = List.copyOf(assignments);
        memberships = List.copyOf(memberships);
        links = List.copyOf(links);
        operations = List.copyOf(operations);
    }
}
