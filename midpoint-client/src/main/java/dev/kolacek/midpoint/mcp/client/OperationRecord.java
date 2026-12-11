package dev.kolacek.midpoint.mcp.client;

import java.time.Instant;
import java.util.List;

/**
 * One {@code operationExecution} record midPoint keeps on an object, without its deltas and result trees (they can
 * hold secrets). Untrusted midPoint text; any value may be {@code null}. midPoint 4.8 also keeps {@code success}
 * records; filter by {@code status}.
 *
 * @param recordType {@code simple} (one change) or {@code complex} (a task's whole processing of the object)
 * @param status e.g. {@code success}, {@code fatal_error}, {@code partial_error}, {@code in_progress}
 * @param taskOid the task that ran the operation, if any
 */
public record OperationRecord(
        String recordType, Instant timestamp, String status, String message, String taskOid, List<Change> changes) {

    public OperationRecord {
        changes = List.copyOf(changes);
    }

    /**
     * One change within the record and its result status.
     *
     * @param objectName the changed object's name, e.g. an account's DN
     * @param kind for a shadow, e.g. {@code account}
     */
    public record Change(
            String objectOid,
            String objectName,
            String resourceOid,
            String resourceName,
            String kind,
            String intent,
            String status) {}
}
