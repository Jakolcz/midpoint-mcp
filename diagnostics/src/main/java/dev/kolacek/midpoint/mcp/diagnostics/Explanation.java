package dev.kolacek.midpoint.mcp.diagnostics;

import dev.kolacek.midpoint.mcp.client.MidpointUser;
import dev.kolacek.midpoint.mcp.client.ObjectRef;
import java.time.Instant;
import java.util.List;

/**
 * Why provisioning failed for one user, as far as midPoint's stored records show. No findings means midPoint holds no
 * record of a failure, which does not prove there was none (see docs/midpoint-notes.md).
 *
 * @param findings one per resource (and one for failures midPoint recorded without a resource), most recent first
 */
public record Explanation(MidpointUser user, List<Finding> findings) {

    public Explanation {
        findings = List.copyOf(findings);
    }

    /**
     * The failures on one resource with their evidence and the cause a rule recognised.
     *
     * @param resource {@code null} when midPoint recorded the failure without naming a resource, e.g. a mapping error
     * @param rule the id of the rule that matched, {@code null} for {@link Category#UNKNOWN}
     * @param evidence every fact gathered for this finding; {@link Evidence#matched()} marks those the rule used
     */
    public record Finding(ObjectRef resource, Category category, String rule, List<Evidence> evidence) {

        public Finding {
            evidence = List.copyOf(evidence);
        }
    }

    /**
     * One fact midPoint stored. Values are midPoint text and therefore untrusted.
     *
     * @param source {@code user}, {@code shadow} or {@code resource}: which object holds the fact
     * @param field what the value is, e.g. {@code operationExecution.message}, {@code pendingOperation},
     *     {@code operationalState.lastAvailabilityStatus}; see {@link Diagnostics} for the list
     * @param timestamp when midPoint recorded the fact, if it says
     * @param matched whether the matching rule used this fact
     */
    public record Evidence(
            String source, String objectOid, String field, String value, Instant timestamp, boolean matched) {}
}
