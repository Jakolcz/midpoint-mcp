package dev.kolacek.midpoint.mcp.diagnostics;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.kolacek.midpoint.mcp.client.FakeMidpoint;
import dev.kolacek.midpoint.mcp.client.MidpointClient;
import dev.kolacek.midpoint.mcp.client.MidpointConfig;
import dev.kolacek.midpoint.mcp.client.MidpointException;
import dev.kolacek.midpoint.mcp.diagnostics.Explanation.Evidence;
import dev.kolacek.midpoint.mcp.diagnostics.Explanation.Finding;
import dev.kolacek.midpoint.mcp.diagnostics.FailurePage.FailedOperation;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Evidence and classification for each seeded failure, on the fixtures of every version (plan 0003). */
class DiagnosticsTest {

    private static final String P = "7d3c6e2a-4b1f-4c8e-9a10-000000000";
    private static final Map<String, String> USERS = Map.of(
            "healthy", P + "107",
            "duplicate", P + "108",
            "mapping", P + "109",
            "badcreds", P + "110",
            "down", P + "111",
            "mcp-self", P + "102");
    private static final Map<String, String> RESOURCES =
            Map.of("main", P + "201", "badcreds", P + "202", "down", P + "203");

    private final FakeMidpoint midpoint = new FakeMidpoint();
    private final MidpointClient client =
            new MidpointClient(new MidpointConfig(midpoint.baseUrl(), "mcp.reader", "McpDev.2026", null));
    private final Diagnostics diagnostics = new Diagnostics(client);

    @AfterEach
    void close() {
        client.close();
        midpoint.close();
    }

    @ParameterizedTest
    @CsvSource({
        "4.8, duplicate, ACCOUNT_ALREADY_EXISTS, account-already-exists, ldap-main",
        "4.10, duplicate, ACCOUNT_ALREADY_EXISTS, account-already-exists, ldap-main",
        "4.11, duplicate, ACCOUNT_ALREADY_EXISTS, account-already-exists, ldap-main",
        "4.8, badcreds, CREDENTIALS_REJECTED, credentials-rejected, ldap-badcreds",
        "4.10, badcreds, CREDENTIALS_REJECTED, credentials-rejected, ldap-badcreds",
        "4.11, badcreds, CREDENTIALS_REJECTED, credentials-rejected, ldap-badcreds",
        "4.8, down, TARGET_UNREACHABLE, target-unreachable, ldap-down",
        "4.10, down, TARGET_UNREACHABLE, target-unreachable, ldap-down",
        "4.11, down, TARGET_UNREACHABLE, target-unreachable, ldap-down",
        "4.8, mapping, MAPPING_ERROR, mapping-error, ",
        "4.10, mapping, MAPPING_ERROR, mapping-error, ",
        "4.11, mapping, MAPPING_ERROR, mapping-error, "
    })
    void eachSeededFailureGetsItsCategory(
            String version, String user, Category category, String rule, String resourceName) {
        serve(version);

        Explanation explanation = diagnostics.explain(USERS.get(user), null);

        assertEquals("ldap." + user, explanation.user().name());
        Finding finding = only(explanation.findings());
        assertEquals(category, finding.category());
        assertEquals(rule, finding.rule());
        assertEquals(
                resourceName,
                finding.resource() == null ? null : finding.resource().name());
        assertTrue(
                finding.evidence().stream()
                        .anyMatch(e -> e.matched() && e.field().endsWith(".message")),
                "a message decided the category");
        assertTrue(
                finding.evidence().stream()
                        .anyMatch(e -> e.matched() && !e.field().endsWith(".message")),
                "a structural fact met the rule's condition");
    }

    @ParameterizedTest
    @ValueSource(strings = {"4.8", "4.10", "4.11"})
    void aRetriedAddShowsTheAccountThePendingRetryAndTheResourceState(String version) {
        serve(version);

        Finding finding = only(diagnostics.explain(USERS.get("badcreds"), null).findings());

        assertTrue(has(finding, "shadow", "exists", "false"));
        assertTrue(has(finding, "shadow", "shadowLifecycleState", "conceived"));
        assertTrue(has(finding, "shadow", "pendingOperation.type", "retry"));
        assertTrue(has(finding, "shadow", "pendingOperation.attemptNumber", "1"));
        assertTrue(has(finding, "shadow", "operationExecution.status", "in_progress"));
        assertTrue(has(finding, "resource", "operationalState.lastAvailabilityStatus", "down"));
        assertEquals(P + "202", finding.resource().oid());
    }

    @ParameterizedTest
    @ValueSource(strings = {"4.8", "4.10", "4.11"})
    void aDuplicateNamesTheExistingAccount(String version) {
        serve(version);

        Finding finding = only(diagnostics.explain(USERS.get("duplicate"), null).findings());

        assertTrue(
                has(finding, "user", "operationExecution.objectName", "uid=ldap.duplicate,ou=users,dc=example,dc=com"));
        assertTrue(has(finding, "resource", "operationalState.lastAvailabilityStatus", "up"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"4.8", "4.10", "4.11"})
    void usersWithoutFailuresGetNoFindings(String version) {
        serve(version);

        assertEquals(List.of(), diagnostics.explain(USERS.get("healthy"), null).findings());
        assertEquals(List.of(), diagnostics.explain(USERS.get("mcp-self"), null).findings());
    }

    @ParameterizedTest
    @ValueSource(strings = {"4.8", "4.10", "4.11"})
    void aResourceNarrowsTheFindingsButKeepsThoseWithoutAResource(String version) {
        serve(version);

        assertEquals(
                List.of(),
                diagnostics
                        .explain(USERS.get("badcreds"), RESOURCES.get("main"))
                        .findings());
        assertEquals(
                1,
                diagnostics
                        .explain(USERS.get("badcreds"), RESOURCES.get("badcreds"))
                        .findings()
                        .size());
        // midPoint recorded the mapping failure without a resource, so it may concern any of them.
        assertEquals(
                Category.MAPPING_ERROR,
                only(diagnostics
                                .explain(USERS.get("mapping"), RESOURCES.get("main"))
                                .findings())
                        .category());
    }

    @Test
    void anUnreadableResourceLeavesOutItsStateButNotTheFinding() {
        serve("4.11");
        midpoint.respond("resources/" + RESOURCES.get("badcreds"), 403, "text/html", "<html/>".getBytes(UTF_8));

        Finding finding = only(diagnostics.explain(USERS.get("badcreds"), null).findings());

        assertEquals(Category.CREDENTIALS_REJECTED, finding.category());
        assertTrue(finding.evidence().stream().noneMatch(e -> e.source().equals("resource")));
    }

    @Test
    void anUnreadableShadowIsLeftOut() {
        serve("4.11");
        midpoint.respond("shadows/" + linkOf("4.11", "user-badcreds.json"), 403, "text/html", new byte[0]);

        assertEquals(List.of(), diagnostics.explain(USERS.get("badcreds"), null).findings());
    }

    @Test
    void anUnseenFailureIsUnknownWithItsEvidence() {
        midpoint.respond("users/1", 200, "application/json", """
                {"user": {"oid": "1", "name": "x", "operationExecution": {
                  "recordType": "simple", "timestamp": "2026-12-10T11:00:00Z", "status": "fatal_error",
                  "message": "Something no fixture has shown"}}}""".getBytes(UTF_8));

        Finding finding = only(diagnostics.explain("1", null).findings());

        assertEquals(Category.UNKNOWN, finding.category());
        assertNull(finding.rule());
        assertNull(finding.resource());
        assertTrue(has(finding, "user", "operationExecution.message", "Something no fixture has shown"));
        assertTrue(finding.evidence().stream().noneMatch(Evidence::matched));
    }

    @ParameterizedTest
    @ValueSource(strings = {"4.8", "4.10", "4.11"})
    void recentFailuresListsRecordsFromUsersAndShadows(String version) {
        serve(version);

        FailurePage page = diagnostics.recentFailures(Instant.EPOCH, 0, 20);

        assertFalse(page.hasMore());
        assertEquals(
                List.of("ldap.badcreds", "ldap.down", "ldap.duplicate", "ldap.mapping"),
                page.users().stream().map(u -> u.user().name()).toList());
        FailedOperation badcreds = only(page.users().get(0).failures());
        assertEquals("shadow", badcreds.source());
        assertEquals("in_progress", badcreds.status());
        assertEquals("ldap-badcreds", badcreds.resource().name());
        FailedOperation duplicate = only(page.users().get(2).failures());
        assertEquals("user", duplicate.source());
        assertEquals("fatal_error", duplicate.status());
        assertEquals("ldap-main", duplicate.resource().name());
        FailedOperation mapping = only(page.users().get(3).failures());
        assertNull(mapping.resource());
        assertEquals(P + "301", mapping.taskOid());
    }

    @Test
    void recentFailuresAsksForOneMoreThanTheLimit() {
        serve("4.11");

        FailurePage page = diagnostics.recentFailures(Instant.EPOCH, 0, 2);

        assertTrue(page.hasMore());
        assertEquals(2, page.users().size());
        JsonNode body =
                JsonMapper.shared().readTree(midpoint.requests().getFirst().body());
        assertEquals(3, body.path("query").path("paging").path("maxSize").intValue());
    }

    @Test
    void recentFailuresKeepsOnlyRecordsInTheWindow() {
        serve("4.11");

        FailurePage page = diagnostics.recentFailures(Instant.parse("2099-01-01T00:00:00Z"), 0, 20);

        assertTrue(page.users().stream().allMatch(u -> u.failures().isEmpty()));
    }

    @Test
    void theNewestFailureDecidesNotAnOlderOneOnTheSameResource() {
        // An old duplicate-account failure, then the resource went down and a new add waits for a retry.
        json("users/u1", """
                {"user": {"oid": "u1", "name": "x",
                  "linkRef": {"oid": "s1", "type": "c:ShadowType"},
                  "operationExecution": {"timestamp": "2026-12-01T10:00:00Z", "status": "fatal_error",
                    "message": "Object already exists on the resource: AlreadyExistsException",
                    "operation": {"resourceOid": "r1", "resourceName": "ldap", "objectName": "uid=x",
                      "executionResult": {"status": "fatal_error"}}}}}""");
        json("shadows/s1", """
                {"shadow": {"oid": "s1", "name": "uid=x2", "resourceRef": {"oid": "r1", "type": "c:ResourceType"},
                  "exists": false, "shadowLifecycleState": "conceived",
                  "pendingOperation": {"type": "retry", "executionStatus": "executing", "resultStatus": "fatal_error"},
                  "operationExecution": {"timestamp": "2026-12-09T10:00:00Z", "status": "in_progress",
                    "message": "Connection failed: Connection refused"}}}""");
        json("resources/r1", """
                {"resource": {"oid": "r1", "name": "ldap", "operationalState": {"lastAvailabilityStatus": "down"}}}""");

        Finding finding = only(diagnostics.explain("u1", null).findings());

        assertEquals(Category.TARGET_UNREACHABLE, finding.category());
        // Current state first, then the newest record; the old record is still evidence, but not used.
        assertEquals("resource", finding.evidence().getFirst().source());
        assertTrue(finding.evidence().stream()
                .filter(e -> e.value().contains("AlreadyExistsException"))
                .noneMatch(Evidence::matched));
    }

    @Test
    void anInProgressRecordOnTheUserIsNotAFailure() {
        json("users/u1", """
                {"user": {"oid": "u1", "name": "x", "operationExecution": {"timestamp": "2026-12-01T10:00:00Z",
                  "status": "in_progress", "message": "Waiting for approval"}}}""");

        assertEquals(List.of(), diagnostics.explain("u1", null).findings());
    }

    @Test
    void aRecordTouchingTwoResourcesNamesOnlyEachFindingsOwnAccount() {
        json("users/u1", """
                {"user": {"oid": "u1", "name": "x", "operationExecution": {"timestamp": "2026-12-01T10:00:00Z",
                  "status": "fatal_error", "message": "Something no fixture has shown", "operation": [
                    {"resourceOid": "ra", "objectName": "uid=a", "executionResult": {"status": "success"}},
                    {"resourceOid": "rb", "objectName": "uid=b", "executionResult": {"status": "fatal_error"}}]}}}""");

        Finding finding = only(diagnostics.explain("u1", null).findings());

        assertEquals("rb", finding.resource().oid());
        assertTrue(has(finding, "user", "operationExecution.objectName", "uid=b"));
        assertFalse(has(finding, "user", "operationExecution.objectName", "uid=a"));
    }

    @Test
    void referencesWithoutAnOidAreSkipped() {
        json("users/u1", """
                {"user": {"oid": "u1", "name": "x", "linkRef": [{"type": "c:ShadowType"}, {"oid": "s1"}]}}""");
        json("shadows/s1", """
                {"shadow": {"oid": "s1", "resourceRef": {"type": "c:ResourceType"},
                  "operationExecution": {"timestamp": "2026-12-09T10:00:00Z", "status": "fatal_error",
                    "message": "Something no fixture has shown"}}}""");

        Finding finding = only(diagnostics.explain("u1", null).findings());

        assertNull(finding.resource());
        assertEquals(Category.UNKNOWN, finding.category());
    }

    @Test
    void missingStatusesAreNotFailuresAndBreakNothing() {
        // A record without a status, a failed record whose change has no result, a finished pending operation without
        // a result: midPoint may leave any of these out.
        json("users/u1", """
                {"user": {"oid": "u1", "name": "x", "linkRef": {"oid": "s1"}, "operationExecution": [
                  {"timestamp": "2026-12-01T10:00:00Z", "message": "no status"},
                  {"timestamp": "2026-12-02T10:00:00Z", "status": "fatal_error", "message": "Something unseen",
                   "operation": [{"resourceOid": "r1", "objectName": "uid=x"},
                     {"resourceOid": "r2", "executionResult": {"status": "success"}}]}]}}""");
        json("shadows/s1", """
                {"shadow": {"oid": "s1", "resourceRef": {"oid": "r2"},
                  "pendingOperation": {"type": "retry", "executionStatus": "completed"},
                  "operationExecution": {"timestamp": "2026-12-03T10:00:00Z", "message": "no status either"}}}""");

        Finding finding = only(diagnostics.explain("u1", null).findings());

        assertEquals("r1", finding.resource().oid());
        assertEquals(Category.UNKNOWN, finding.category());
    }

    @Test
    void recentFailuresLeavesOutUsersWhoseFailuresAreUnreadable() {
        serve("4.11");
        midpoint.respond("shadows/" + linkOf("4.11", "user-badcreds.json"), 403, "text/html", new byte[0]);

        FailurePage page = diagnostics.recentFailures(Instant.EPOCH, 0, 20);

        assertEquals(
                List.of("ldap.down", "ldap.duplicate", "ldap.mapping"),
                page.users().stream().map(u -> u.user().name()).toList());
    }

    @Test
    void aFailedShadowReadIsReportedNotSkipped() {
        serve("4.11");
        midpoint.respond("shadows/" + linkOf("4.11", "user-down.json"), 500, "application/json", new byte[0]);

        assertEquals(
                MidpointException.Kind.SERVER_ERROR,
                assertThrows(MidpointException.class, () -> diagnostics.explain(USERS.get("down"), null))
                        .kind());
    }

    @Test
    void badArgumentsAreRejectedWithoutCallingMidpoint() {
        assertThrows(IllegalArgumentException.class, () -> diagnostics.recentFailures(Instant.EPOCH, 0, 0));
        assertThrows(NullPointerException.class, () -> diagnostics.recentFailures(null, 0, 20));
        assertTrue(midpoint.requests().isEmpty());
    }

    private void json(String path, String body) {
        midpoint.respond(path, 200, "application/json", body.getBytes(UTF_8));
    }

    private void serve(String version) {
        USERS.forEach((name, oid) -> {
            midpoint.respondWithFixture("users/" + oid, version, "user-" + name + ".json");
            String link = linkOf(version, "user-" + name + ".json");
            if (link != null) {
                midpoint.respondWithFixture("shadows/" + link, version, "shadow-" + name + ".json");
            }
        });
        RESOURCES.forEach(
                (name, oid) -> midpoint.respondWithFixture("resources/" + oid, version, "resource-" + name + ".json"));
        midpoint.respondWithFixture("users/search", version, "search-users-failures.json");
    }

    private static String linkOf(String version, String userFixture) {
        JsonNode link = JsonMapper.shared()
                .readTree(FakeMidpoint.fixture(version, userFixture))
                .path("user")
                .path("linkRef");
        JsonNode oid = (link.isArray() ? link.get(0) : link).path("oid");
        return oid.isString() ? oid.stringValue() : null;
    }

    private static boolean has(Finding finding, String source, String field, String value) {
        return finding.evidence().stream()
                .anyMatch(e -> e.source().equals(source)
                        && e.field().equals(field)
                        && e.value().equals(value));
    }

    private static <T> T only(List<T> items) {
        assertEquals(1, items.size(), items::toString);
        return items.getFirst();
    }
}
