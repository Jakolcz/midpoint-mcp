package dev.kolacek.midpoint.mcp.diagnostics;

import dev.kolacek.midpoint.mcp.diagnostics.Explanation.Evidence;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The ordered rule table (plan 0003, D3). A rule matches when a structural fact meets its condition and a message
 * contains one of its fragments; the first match wins, no match is {@link Category#UNKNOWN}. Structure alone cannot
 * tell the causes apart: wrong credentials and an unreachable server leave the same trace (resource down, add kept for
 * retry), so the fragment decides.
 */
final class Rules {

    private Rules() {}

    private record Rule(String id, Category category, Predicate<Evidence> condition, List<String> fragments) {}

    record Result(Category category, String rule, List<Evidence> evidence) {}

    private static final Set<String> MESSAGE_FIELDS = Set.of("operationExecution.message", "operationalState.message");

    private static final Predicate<Evidence> FAILED = is("operationExecution.status", "fatal_error", "partial_error");

    // midPoint keeps an operation for a retry when it takes the failure for a communication problem.
    private static final Predicate<Evidence> RETRIED_OR_DOWN = is("operationExecution.status", "in_progress")
            .or(is("pendingOperation.type", "retry"))
            .or(is("operationalState.lastAvailabilityStatus", "down"));

    // Fragments exactly as observed on 4.8, 4.10 and 4.11 (docs/midpoint-notes.md). Add one only with a fixture that
    // shows it.
    private static final List<Rule> RULES = List.of(
            new Rule(
                    "account-already-exists",
                    Category.ACCOUNT_ALREADY_EXISTS,
                    FAILED,
                    List.of("AlreadyExistsException", "entryAlreadyExists")),
            new Rule(
                    "credentials-rejected",
                    Category.CREDENTIALS_REJECTED,
                    RETRIED_OR_DOWN,
                    List.of("invalidCredentials")),
            new Rule(
                    "target-unreachable",
                    Category.TARGET_UNREACHABLE,
                    RETRIED_OR_DOWN,
                    List.of("Connection refused", "ERR_04110_CANNOT_CONNECT_TO_SERVER")),
            new Rule("mapping-error", Category.MAPPING_ERROR, FAILED, List.of("expression in mapping")));

    static Result classify(List<Evidence> evidence) {
        return classify(evidence, e -> true);
    }

    /** Classifies by the facts {@code deciding} accepts; only those can be marked as used. */
    static Result classify(List<Evidence> evidence, Predicate<Evidence> deciding) {
        for (Rule rule : RULES) {
            Predicate<Evidence> message = e -> MESSAGE_FIELDS.contains(e.field())
                    && e.value() != null
                    && rule.fragments().stream().anyMatch(e.value()::contains);
            Predicate<Evidence> condition = deciding.and(rule.condition());
            if (evidence.stream().anyMatch(condition) && evidence.stream().anyMatch(deciding.and(message))) {
                Predicate<Evidence> used = condition.or(deciding.and(message));
                return new Result(
                        rule.category(),
                        rule.id(),
                        evidence.stream()
                                .map(e -> used.test(e)
                                        ? new Evidence(
                                                e.source(), e.objectOid(), e.field(), e.value(), e.timestamp(), true)
                                        : e)
                                .toList());
            }
        }
        return new Result(Category.UNKNOWN, null, evidence);
    }

    private static Predicate<Evidence> is(String field, String... values) {
        Set<String> accepted = Set.of(values);
        return e -> e.field().equals(field) && Diagnostics.in(accepted, e.value());
    }
}
