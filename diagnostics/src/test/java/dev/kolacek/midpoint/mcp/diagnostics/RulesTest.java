package dev.kolacek.midpoint.mcp.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.kolacek.midpoint.mcp.diagnostics.Explanation.Evidence;
import java.util.List;
import org.junit.jupiter.api.Test;

class RulesTest {

    private static Evidence fact(String field, String value) {
        return new Evidence("shadow", "1", field, value, null, false);
    }

    @Test
    void aFragmentWithoutItsStructuralConditionIsUnknown() {
        // Wrong credentials, but recorded as a plain fatal error with the resource up: no rule expects that trace.
        var result = Rules.classify(List.of(
                fact("operationExecution.status", "fatal_error"),
                fact("operationExecution.message", "Unable to bind: invalidCredentials:  (49)"),
                fact("operationalState.lastAvailabilityStatus", "up")));

        assertEquals(Category.UNKNOWN, result.category());
        assertNull(result.rule());
    }

    @Test
    void anUnseenMessageIsUnknownAndMarksNothing() {
        var evidence = List.of(
                fact("operationExecution.status", "in_progress"),
                fact("operationExecution.message", "Something no fixture has shown"),
                fact("operationalState.lastAvailabilityStatus", "down"));

        var result = Rules.classify(evidence);

        assertEquals(Category.UNKNOWN, result.category());
        assertEquals(evidence, result.evidence());
    }

    @Test
    void theFirstMatchingRuleWinsAndMarksTheFactsItUsed() {
        var result = Rules.classify(List.of(
                fact("name", "uid=x"),
                fact("pendingOperation.type", "retry"),
                fact("operationExecution.message", "Connection refused"),
                fact("operationalState.message", "invalidCredentials:  (49)")));

        assertEquals(Category.CREDENTIALS_REJECTED, result.category());
        assertEquals("credentials-rejected", result.rule());
        assertEquals(
                List.of(false, true, false, true),
                result.evidence().stream().map(Evidence::matched).toList());
    }

    @Test
    void fragmentsAreMatchedOnlyInMessages() {
        var result = Rules.classify(List.of(
                fact("operationExecution.status", "fatal_error"),
                fact("operationExecution.objectName", "uid=entryAlreadyExists,ou=users")));

        assertEquals(Category.UNKNOWN, result.category());
    }
}
