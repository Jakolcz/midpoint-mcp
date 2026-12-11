package dev.kolacek.midpoint.mcp.client;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;

/**
 * Maps midPoint's JSON to this module's records. Copies only named fields, so deltas, credentials, attributes,
 * operation results and connector configuration never leave the module.
 */
final class Mapping {

    private Mapping() {}

    static UserDetail userDetail(JsonNode user) {
        object(user, "a user");
        return new UserDetail(
                MidpointClient.toUser(user),
                list(user.path("assignment"), Mapping::assignment),
                list(user.path("roleMembershipRef"), Mapping::ref),
                list(user.path("linkRef"), Mapping::ref),
                list(user.path("operationExecution"), Mapping::operationRecord));
    }

    static Shadow shadow(JsonNode shadow) {
        object(shadow, "a shadow");
        JsonNode exists = shadow.path("exists");
        return new Shadow(
                text(shadow.path("oid")),
                text(shadow.path("name")),
                ref(shadow.path("resourceRef")),
                text(shadow.path("kind")),
                text(shadow.path("intent")),
                // 4.8 leaves "exists" out on live shadows; midPoint's default is true.
                !exists.isBoolean() || exists.booleanValue(),
                shadow.path("dead").isBoolean() && shadow.path("dead").booleanValue(),
                text(shadow.path("shadowLifecycleState")),
                text(shadow.path("synchronizationSituation")),
                list(shadow.path("pendingOperation"), Mapping::pendingOperation),
                list(shadow.path("operationExecution"), Mapping::operationRecord));
    }

    static ResourceState resourceState(JsonNode resource) {
        object(resource, "a resource");
        JsonNode state = resource.path("operationalState");
        return new ResourceState(
                text(resource.path("oid")),
                text(resource.path("name")),
                text(state.path("lastAvailabilityStatus")),
                text(state.path("message")),
                instant(state.path("timestamp")),
                text(resource.path("administrativeOperationalState").path("administrativeAvailabilityStatus")));
    }

    private static Assignment assignment(JsonNode assignment) {
        JsonNode construction = assignment.path("construction");
        JsonNode activation = assignment.path("activation");
        return new Assignment(
                ref(assignment.path("targetRef")),
                ref(construction.path("resourceRef")),
                text(construction.path("kind")),
                text(construction.path("intent")),
                text(activation.path("effectiveStatus")),
                instant(activation.path("validFrom")),
                instant(activation.path("validTo")));
    }

    private static OperationRecord operationRecord(JsonNode record) {
        JsonNode task = record.path("taskRef");
        return new OperationRecord(
                text(record.path("recordType")),
                instant(record.path("timestamp")),
                text(record.path("status")),
                text(record.path("message")),
                task.isObject() ? text(refField(task, "oid")) : null,
                list(record.path("operation"), Mapping::change));
    }

    private static OperationRecord.Change change(JsonNode operation) {
        return new OperationRecord.Change(
                text(operation.path("objectOid")),
                text(operation.path("objectName")),
                text(operation.path("resourceOid")),
                text(operation.path("resourceName")),
                text(operation.path("shadowKind")),
                text(operation.path("shadowIntent")),
                text(operation.path("executionResult").path("status")));
    }

    private static Shadow.PendingOperation pendingOperation(JsonNode pending) {
        JsonNode attempt = pending.path("attemptNumber");
        return new Shadow.PendingOperation(
                text(pending.path("type")),
                text(pending.path("executionStatus")),
                text(pending.path("resultStatus")),
                attempt.isInt() ? attempt.intValue() : null,
                instant(pending.path("requestTimestamp")),
                instant(pending.path("lastAttemptTimestamp")),
                instant(pending.path("completionTimestamp")));
    }

    static ObjectRef ref(JsonNode ref) {
        if (ref.isMissingNode() || ref.isNull()) {
            return null;
        }
        object(ref, "a reference");
        return new ObjectRef(
                text(refField(ref, "oid")),
                localName(text(refField(ref, "type"))),
                localName(text(refField(ref, "relation"))),
                text(ref.path("targetName")));
    }

    // In search results 4.10 and 4.11 prefix a resolved reference's own keys ("t:oid"); a single GET does not.
    private static JsonNode refField(JsonNode ref, String name) {
        JsonNode value = ref.path(name);
        return value.isMissingNode() ? ref.path("t:" + name) : value;
    }

    /** midPoint sends one value as an object and several as an array. */
    private static <T> List<T> list(JsonNode node, Function<JsonNode, T> mapper) {
        if (node.isMissingNode() || node.isNull()) {
            return List.of();
        }
        List<JsonNode> values = node.isArray() ? List.copyOf(node.values()) : List.of(node);
        return values.stream()
                .map(value -> mapper.apply(object(value, "a list item")))
                .toList();
    }

    private static JsonNode object(JsonNode node, String what) {
        if (!node.isObject()) {
            throw MidpointClient.unexpected(what + " is not an object");
        }
        return node;
    }

    private static String text(JsonNode node) {
        return MidpointClient.text(node);
    }

    private static Instant instant(JsonNode node) {
        String value = text(node);
        if (value == null) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException e) {
            throw MidpointClient.unexpected("a timestamp is not ISO-8601");
        }
    }

    // "c:RoleType", "org:default" or "{namespace}RoleType" -> "RoleType", "default".
    private static String localName(String qname) {
        return qname == null ? null : qname.substring(Math.max(qname.lastIndexOf(':'), qname.lastIndexOf('}')) + 1);
    }
}
