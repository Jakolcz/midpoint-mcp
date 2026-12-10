package dev.kolacek.midpoint.mcp.diagnostics;

import dev.kolacek.midpoint.mcp.client.MidpointClient;
import dev.kolacek.midpoint.mcp.client.MidpointException;
import dev.kolacek.midpoint.mcp.client.ObjectRef;
import dev.kolacek.midpoint.mcp.client.OperationRecord;
import dev.kolacek.midpoint.mcp.client.ResourceState;
import dev.kolacek.midpoint.mcp.client.Shadow;
import dev.kolacek.midpoint.mcp.client.UserDetail;
import dev.kolacek.midpoint.mcp.diagnostics.Explanation.Evidence;
import dev.kolacek.midpoint.mcp.diagnostics.Explanation.Finding;
import dev.kolacek.midpoint.mcp.diagnostics.FailurePage.FailedOperation;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Gathers what midPoint stored about a user's provisioning failures and classifies it with {@link Rules}. Reads only,
 * as the client's user, so midPoint's authorizations decide what is visible; shadows the user may not read are left
 * out, as is the state of a resource the user may not read.
 *
 * <p>Evidence fields: {@code operationExecution.status}, {@code .message}, {@code .task}, {@code .objectName} (from user
 * and shadow records); {@code name}, {@code exists}, {@code shadowLifecycleState}, {@code synchronizationSituation},
 * {@code pendingOperation.type}, {@code .executionStatus}, {@code .resultStatus}, {@code .attemptNumber} (shadow);
 * {@code operationalState.lastAvailabilityStatus}, {@code operationalState.message},
 * {@code administrativeAvailabilityStatus} (resource).
 */
public final class Diagnostics {

    /** Record statuses that mean a failure; {@code in_progress} is how midPoint records one it will retry. */
    private static final Set<String> FAILED = Set.of("fatal_error", "partial_error", "in_progress");

    private static final Comparator<Instant> LATEST_FIRST = Comparator.nullsLast(Comparator.reverseOrder());

    private final MidpointClient client;

    public Diagnostics(MidpointClient client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    /**
     * Explains a user's provisioning failures: one finding per resource, plus one for failures midPoint recorded
     * without a resource.
     *
     * @param resourceOid if not {@code null}, only findings for that resource and those without a resource
     */
    public Explanation explain(String userOid, String resourceOid) {
        UserDetail user = client.user(userOid);
        // Keyed by resource OID; "" collects failures midPoint recorded without a resource.
        Map<String, Problem> problems = new LinkedHashMap<>();
        for (OperationRecord record : failed(user.operations(), null)) {
            ObjectRef resource = resourceOf(record);
            problems.computeIfAbsent(key(resource), k -> new Problem(resource))
                    .addRecord("user", user.user().oid(), record);
        }
        for (Shadow shadow : readableShadows(user)) {
            List<OperationRecord> records = failed(shadow.operations(), null);
            List<Shadow.PendingOperation> pending = shadow.pendingOperations().stream()
                    .filter(p -> !"completed".equals(p.executionStatus()) || FAILED.contains(p.resultStatus()))
                    .toList();
            if (records.isEmpty() && pending.isEmpty()) {
                continue;
            }
            Problem problem = problems.computeIfAbsent(key(shadow.resource()), k -> new Problem(shadow.resource()));
            problem.addShadow(shadow, pending);
            records.forEach(record -> problem.addRecord("shadow", shadow.oid(), record));
        }
        List<Finding> findings = new ArrayList<>();
        for (Problem problem : problems.values()) {
            if (resourceOid != null && problem.resource != null && !resourceOid.equals(problem.resource.oid())) {
                continue;
            }
            if (problem.resource != null) {
                ResourceState state = readableResource(problem.resource.oid());
                if (state != null) {
                    problem.addResource(state);
                }
            }
            Rules.Result result = Rules.classify(problem.evidence);
            findings.add(new Finding(problem.resource, result.category(), result.rule(), result.evidence()));
        }
        findings.sort(Comparator.comparing(Diagnostics::latest, LATEST_FIRST));
        return new Explanation(user.user(), findings);
    }

    /**
     * Users with failed operation records newer than {@code since}, on themselves or their shadows, sorted by name.
     *
     * @throws IllegalArgumentException if {@code offset} is negative or {@code limit} is not positive
     */
    public FailurePage recentFailures(Instant since, int offset, int limit) {
        Objects.requireNonNull(since, "since");
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be positive");
        }
        List<UserDetail> users = client.findUsersWithFailures(since, offset, limit + 1);
        List<FailurePage.UserFailures> page = new ArrayList<>();
        for (UserDetail user : users.subList(0, Math.min(limit, users.size()))) {
            List<FailedOperation> failures = new ArrayList<>();
            for (OperationRecord record : failed(user.operations(), since)) {
                failures.add(failedOperation("user", user.user().oid(), resourceOf(record), record));
            }
            for (Shadow shadow : readableShadows(user)) {
                for (OperationRecord record : failed(shadow.operations(), since)) {
                    failures.add(failedOperation("shadow", shadow.oid(), shadow.resource(), record));
                }
            }
            failures.sort(Comparator.comparing(FailedOperation::timestamp, LATEST_FIRST));
            page.add(new FailurePage.UserFailures(user.user(), failures));
        }
        return new FailurePage(page, users.size() > limit);
    }

    private List<Shadow> readableShadows(UserDetail user) {
        List<Shadow> shadows = new ArrayList<>();
        for (ObjectRef link : user.links()) {
            try {
                shadows.add(client.shadow(link.oid()));
            } catch (MidpointException e) {
                // A shadow the user may not read, or one deleted since the user was read.
                if (e.kind() != MidpointException.Kind.FORBIDDEN && e.kind() != MidpointException.Kind.NOT_FOUND) {
                    throw e;
                }
            }
        }
        return shadows;
    }

    private ResourceState readableResource(String oid) {
        try {
            return client.resource(oid);
        } catch (MidpointException e) {
            if (e.kind() != MidpointException.Kind.FORBIDDEN && e.kind() != MidpointException.Kind.NOT_FOUND) {
                throw e;
            }
            return null;
        }
    }

    private static List<OperationRecord> failed(List<OperationRecord> records, Instant since) {
        return records.stream()
                .filter(r -> FAILED.contains(r.status()))
                .filter(r ->
                        since == null || (r.timestamp() != null && r.timestamp().isAfter(since)))
                .toList();
    }

    /** The resource of the record's first change that names one, preferring a failed change. */
    private static ObjectRef resourceOf(OperationRecord record) {
        return record.changes().stream()
                .filter(c -> c.resourceOid() != null)
                .min(Comparator.comparing(c -> !FAILED.contains(c.status())))
                .map(c -> new ObjectRef(c.resourceOid(), "ResourceType", null, c.resourceName()))
                .orElse(null);
    }

    private static FailedOperation failedOperation(
            String source, String objectOid, ObjectRef resource, OperationRecord record) {
        return new FailedOperation(
                source, objectOid, resource, record.timestamp(), record.status(), record.message(), record.taskOid());
    }

    private static String key(ObjectRef resource) {
        return resource == null ? "" : resource.oid();
    }

    private static Instant latest(Finding finding) {
        return finding.evidence().stream()
                .map(Evidence::timestamp)
                .filter(Objects::nonNull)
                .max(Comparator.naturalOrder())
                .orElse(null);
    }

    /** The evidence for one resource, in the order the tool shows it. */
    private static final class Problem {

        private ObjectRef resource;
        private final List<Evidence> evidence = new ArrayList<>();

        Problem(ObjectRef resource) {
            this.resource = resource;
        }

        void addRecord(String source, String oid, OperationRecord record) {
            Instant at = record.timestamp();
            add(source, oid, "operationExecution.status", record.status(), at);
            add(source, oid, "operationExecution.message", record.message(), at);
            add(source, oid, "operationExecution.task", record.taskOid(), at);
            record.changes().stream()
                    .filter(c -> c.resourceOid() != null)
                    .map(OperationRecord.Change::objectName)
                    .distinct()
                    .forEach(name -> add(source, oid, "operationExecution.objectName", name, at));
        }

        void addShadow(Shadow shadow, List<Shadow.PendingOperation> pending) {
            add("shadow", shadow.oid(), "name", shadow.name(), null);
            add("shadow", shadow.oid(), "exists", String.valueOf(shadow.exists()), null);
            add("shadow", shadow.oid(), "shadowLifecycleState", shadow.lifecycleState(), null);
            add("shadow", shadow.oid(), "synchronizationSituation", shadow.situation(), null);
            for (Shadow.PendingOperation p : pending) {
                Instant at = p.lastAttemptTimestamp() != null ? p.lastAttemptTimestamp() : p.requestTimestamp();
                add("shadow", shadow.oid(), "pendingOperation.type", p.type(), at);
                add("shadow", shadow.oid(), "pendingOperation.executionStatus", p.executionStatus(), at);
                add("shadow", shadow.oid(), "pendingOperation.resultStatus", p.resultStatus(), at);
                add(
                        "shadow",
                        shadow.oid(),
                        "pendingOperation.attemptNumber",
                        Objects.toString(p.attemptNumber(), null),
                        at);
            }
        }

        void addResource(ResourceState state) {
            if (resource.name() == null) {
                resource = new ObjectRef(resource.oid(), resource.type(), resource.relation(), state.name());
            }
            Instant at = state.availabilityTimestamp();
            add("resource", state.oid(), "operationalState.lastAvailabilityStatus", state.availabilityStatus(), at);
            add("resource", state.oid(), "operationalState.message", state.availabilityMessage(), at);
            add("resource", state.oid(), "administrativeAvailabilityStatus", state.administrativeStatus(), null);
        }

        private void add(String source, String oid, String field, String value, Instant at) {
            if (value != null) {
                evidence.add(new Evidence(source, oid, field, value, at, false));
            }
        }
    }
}
