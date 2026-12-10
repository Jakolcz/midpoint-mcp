package dev.kolacek.midpoint.mcp.client;

import java.time.Instant;
import java.util.List;

/**
 * midPoint's stored view of one resource object (an account), read without contacting the resource. No attributes,
 * credentials or pending deltas. Untrusted midPoint text; strings may be {@code null}.
 *
 * @param exists {@code false} while the object is not known to exist on the resource, e.g. an add waiting for a retry
 * @param lifecycleState {@code shadowLifecycleState}, e.g. {@code live}, {@code conceived}, {@code tombstone}
 * @param situation {@code synchronizationSituation}, e.g. {@code linked}, {@code unmatched}
 */
public record Shadow(
        String oid,
        String name,
        ObjectRef resource,
        String kind,
        String intent,
        boolean exists,
        boolean dead,
        String lifecycleState,
        String situation,
        List<PendingOperation> pendingOperations,
        List<OperationRecord> operations) {

    public Shadow {
        pendingOperations = List.copyOf(pendingOperations);
        operations = List.copyOf(operations);
    }

    /**
     * An operation midPoint has not finished on the resource, without its delta.
     *
     * @param type {@code retry}, {@code manual} or {@code asynchronous}
     * @param executionStatus {@code requested}, {@code executionPending}, {@code executing} or {@code completed}
     * @param resultStatus the last attempt's result, e.g. {@code fatal_error}
     */
    public record PendingOperation(
            String type,
            String executionStatus,
            String resultStatus,
            Integer attemptNumber,
            Instant requestTimestamp,
            Instant lastAttemptTimestamp,
            Instant completionTimestamp) {}
}
