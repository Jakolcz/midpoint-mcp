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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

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

    /** Record statuses that mean a failure. */
    private static final Set<String> FAILED = Set.of("fatal_error", "partial_error");

    /** On a shadow, {@code in_progress} is how midPoint records a failure it will retry; on a user it is not one. */
    private static final Set<String> SHADOW_FAILED = Set.of("fatal_error", "partial_error", "in_progress");

    /** At most this many shadow reads run at once, so a page of users doesn't wait on one read after another. */
    private static final int PARALLEL_READS = 8;

    private static final Comparator<Instant> LATEST_FIRST = Comparator.nullsLast(Comparator.reverseOrder());

    private final MidpointClient client;

    public Diagnostics(MidpointClient client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    /**
     * Explains a user's provisioning failures: one finding per resource, plus one for failures midPoint recorded
     * without a resource. The current state and the newest failure record decide the category; older records are
     * evidence only.
     *
     * @param resourceOid if not {@code null}, only findings for that resource and those without a resource
     */
    public Explanation explain(String userOid, String resourceOid) {
        UserDetail user = client.user(userOid);
        // Keyed by resource OID; "" collects failures midPoint recorded without a resource.
        Map<String, Problem> problems = new LinkedHashMap<>();
        for (OperationRecord record : failed(user.operations(), FAILED, null)) {
            ObjectRef resource = resourceOf(record);
            problems.computeIfAbsent(key(resource), k -> new Problem(resource))
                    .records
                    .add(new Sourced("user", user.user().oid(), record));
        }
        for (Shadow shadow : readableShadows(user.links()).values()) {
            List<OperationRecord> records = failed(shadow.operations(), SHADOW_FAILED, null);
            List<Shadow.PendingOperation> pending = shadow.pendingOperations().stream()
                    .filter(p -> !"completed".equals(p.executionStatus()) || in(FAILED, p.resultStatus()))
                    .toList();
            if (records.isEmpty() && pending.isEmpty()) {
                continue;
            }
            ObjectRef resource = known(shadow.resource());
            Problem problem = problems.computeIfAbsent(key(resource), k -> new Problem(resource));
            problem.shadows.put(shadow, pending);
            records.forEach(record -> problem.records.add(new Sourced("shadow", shadow.oid(), record)));
        }
        List<Finding> findings = new ArrayList<>();
        for (Problem problem : problems.values()) {
            if (resourceOid != null && problem.resource != null && !resourceOid.equals(problem.resource.oid())) {
                continue;
            }
            if (problem.resource != null) {
                problem.state = readableResource(problem.resource.oid());
            }
            findings.add(problem.finding());
        }
        findings.sort(Comparator.comparing(Diagnostics::latest, LATEST_FIRST));
        return new Explanation(user.user(), findings);
    }

    /**
     * Users with failed operation records newer than {@code since}, on themselves or their shadows, sorted by name.
     * Users whose failures the client's user may not read are left out.
     *
     * @throws IllegalArgumentException if {@code offset} is negative or {@code limit} is not positive
     */
    public FailurePage recentFailures(Instant since, int offset, int limit) {
        Objects.requireNonNull(since, "since");
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be positive");
        }
        List<UserDetail> users = client.findUsersWithFailures(since, offset, limit + 1);
        List<UserDetail> page = users.subList(0, Math.min(limit, users.size()));
        Map<String, Shadow> shadows =
                readableShadows(page.stream().flatMap(u -> u.links().stream()).toList());
        List<FailurePage.UserFailures> result = new ArrayList<>();
        for (UserDetail user : page) {
            List<FailedOperation> failures = new ArrayList<>();
            for (OperationRecord record : failed(user.operations(), FAILED, since)) {
                failures.add(failedOperation("user", user.user().oid(), resourceOf(record), record));
            }
            for (ObjectRef link : user.links()) {
                Shadow shadow = shadows.get(link.oid());
                if (shadow != null) {
                    for (OperationRecord record : failed(shadow.operations(), SHADOW_FAILED, since)) {
                        failures.add(failedOperation("shadow", shadow.oid(), known(shadow.resource()), record));
                    }
                }
            }
            // The search matched the user through a shadow the client's user may not read: nothing to show.
            if (!failures.isEmpty()) {
                failures.sort(Comparator.comparing(FailedOperation::timestamp, LATEST_FIRST));
                result.add(new FailurePage.UserFailures(user.user(), failures));
            }
        }
        return new FailurePage(result, users.size() > limit);
    }

    /** The readable shadows behind {@code links}, by link OID, in link order; read a few at a time. */
    private Map<String, Shadow> readableShadows(List<ObjectRef> links) {
        List<String> oids = links.stream()
                .map(ObjectRef::oid)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<String, Shadow> shadows = new LinkedHashMap<>();
        if (oids.isEmpty()) {
            return shadows;
        }
        var reads =
                Executors.newFixedThreadPool(PARALLEL_READS, Thread.ofVirtual().factory());
        try {
            List<Future<Shadow>> pending = oids.stream()
                    .map(oid -> reads.submit(() -> readableShadow(oid)))
                    .toList();
            for (int i = 0; i < oids.size(); i++) {
                Shadow shadow = join(pending.get(i));
                if (shadow != null) {
                    shadows.put(oids.get(i), shadow);
                }
            }
        } finally {
            // All reads are done unless one failed: then drop the queued ones rather than wait for them (close()
            // would).
            reads.shutdownNow();
        }
        return shadows;
    }

    private Shadow readableShadow(String oid) {
        try {
            return client.shadow(oid);
        } catch (MidpointException e) {
            // A shadow the user may not read, or one deleted since the user was read.
            if (e.kind() != MidpointException.Kind.FORBIDDEN && e.kind() != MidpointException.Kind.NOT_FOUND) {
                throw e;
            }
            return null;
        }
    }

    private static <T> T join(Future<T> future) {
        try {
            return future.get();
        } catch (ExecutionException e) {
            switch (e.getCause()) {
                case RuntimeException failure -> throw failure;
                case Error error -> throw error;
                default -> throw new IllegalStateException(e.getCause());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted reading shadows", e);
        }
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

    private static List<OperationRecord> failed(List<OperationRecord> records, Set<String> statuses, Instant since) {
        return records.stream()
                .filter(r -> in(statuses, r.status()))
                .filter(r ->
                        since == null || (r.timestamp() != null && r.timestamp().isAfter(since)))
                .toList();
    }

    /** The resource of the record's first change that names one, preferring a failed change. */
    private static ObjectRef resourceOf(OperationRecord record) {
        return record.changes().stream()
                .filter(c -> c.resourceOid() != null)
                .min(Comparator.comparing(c -> !in(SHADOW_FAILED, c.status())))
                .map(c -> new ObjectRef(c.resourceOid(), "ResourceType", null, c.resourceName()))
                .orElse(null);
    }

    /** midPoint may leave a status out; {@code Set.of(...).contains(null)} would throw. */
    static boolean in(Set<String> statuses, String status) {
        return status != null && statuses.contains(status);
    }

    /** {@code ref}, or {@code null} if it names no object. */
    private static ObjectRef known(ObjectRef ref) {
        return ref == null || ref.oid() == null ? null : ref;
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

    /** A failure record and the object that holds it. */
    private record Sourced(String source, String oid, OperationRecord record) {}

    /** What midPoint stored about one resource's failures. */
    private static final class Problem {

        private ObjectRef resource;
        private ResourceState state;
        private final Map<Shadow, List<Shadow.PendingOperation>> shadows = new LinkedHashMap<>();
        private final List<Sourced> records = new ArrayList<>();
        private final List<Evidence> evidence = new ArrayList<>();

        Problem(ObjectRef resource) {
            this.resource = resource;
        }

        /**
         * Current state first (resource, then accounts), then records newest first, so a cut keeps the current and the
         * newest facts. The newest record and the current state decide; an older failure can't override a newer one.
         */
        Finding finding() {
            if (state != null) {
                if (resource.name() == null) {
                    resource = new ObjectRef(resource.oid(), resource.type(), resource.relation(), state.name());
                }
                Instant at = state.availabilityTimestamp();
                add("resource", state.oid(), "operationalState.lastAvailabilityStatus", state.availabilityStatus(), at);
                add("resource", state.oid(), "operationalState.message", state.availabilityMessage(), at);
                add("resource", state.oid(), "administrativeAvailabilityStatus", state.administrativeStatus(), null);
            }
            shadows.forEach(this::addShadow);
            Set<Evidence> deciding = new HashSet<>(evidence);
            records.sort(Comparator.comparing(r -> r.record().timestamp(), LATEST_FIRST));
            for (int i = 0; i < records.size(); i++) {
                int before = evidence.size();
                addRecord(records.get(i));
                if (i == 0) {
                    deciding.addAll(evidence.subList(before, evidence.size()));
                }
            }
            Rules.Result result = Rules.classify(evidence, deciding::contains);
            return new Finding(resource, result.category(), result.rule(), result.evidence());
        }

        private void addRecord(Sourced sourced) {
            OperationRecord record = sourced.record();
            Instant at = record.timestamp();
            add(sourced.source(), sourced.oid(), "operationExecution.status", record.status(), at);
            add(sourced.source(), sourced.oid(), "operationExecution.message", record.message(), at);
            add(sourced.source(), sourced.oid(), "operationExecution.task", record.taskOid(), at);
            // Only this resource's account names: one record can touch several resources.
            record.changes().stream()
                    .filter(c -> c.resourceOid() != null
                            && (resource == null || resource.oid().equals(c.resourceOid())))
                    .map(OperationRecord.Change::objectName)
                    .distinct()
                    .forEach(name -> add(sourced.source(), sourced.oid(), "operationExecution.objectName", name, at));
        }

        private void addShadow(Shadow shadow, List<Shadow.PendingOperation> pending) {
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

        private void add(String source, String oid, String field, String value, Instant at) {
            if (value != null) {
                evidence.add(new Evidence(source, oid, field, value, at, false));
            }
        }
    }
}
